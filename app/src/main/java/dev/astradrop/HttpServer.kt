package dev.astradrop

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Minimal HTTP/1.1 server with keep-alive. Every URL lives under /<token>/ so only
 * someone who received the link (by NFC tap or QR) can reach the files.
 *
 *   GET  /<token>/               page listing the shared files + upload form (in the chosen language)
 *   GET  /<token>/f/<id>/<name>  the file (Range supported; ?dl=1 forces download)
 *   GET  /<token>/t/<id>         WebP thumbnail (pre-made by ThumbStore)
 *   GET  /<token>/p/<id>         WebP screen-sized preview of a big photo (Previews)
 *   POST /<token>/u?n=&m=        raw upload body, saved to the phone's gallery/downloads
 */
class HttpServer(
    private val ctx: Context,
    /** When set, this server speaks HTTPS with it (see [TlsCert]). */
    private val tls: javax.net.ssl.SSLContext? = null,
    /** A new device opened the page and waits to be allowed (Settings → Ask before a device joins). */
    private val onAsk: (Devices.Device) -> Unit = {},
    /** The iPhone sent text or a link. */
    private val onText: (String, Devices.Device) -> Unit = { _, _ -> },
    private val onUpload: (ReceivedItem, Devices.Device) -> Unit,
) {
    private var server: ServerSocket? = null
    private val pool: ExecutorService = ThreadPoolExecutor(
        32,
        64,
        30L,
        TimeUnit.SECONDS,
        LinkedBlockingQueue(128),
        ThreadFactory { r -> Thread(r, "astradrop-http").apply { isDaemon = true } },
    ).apply { allowCoreThreadTimeOut(true) }

    /** Whether the current response may leave the connection open for the next request. */
    private val keepAlive = ThreadLocal<Boolean>()
    private val acceptGzip = ThreadLocal<Boolean>()
    private val clientIp = ThreadLocal<String?>()
    private val currentSocket = ThreadLocal<Socket?>()

    private class StagedUpload(
        val id: String,
        val file: File?,
        val mediaUri: Uri?,
        val name: String,
        val mime: String,
        val total: Long,
        val devSecret: String,
        val subFolder: String = "",
        @Volatile var lastAt: Long = System.currentTimeMillis(),
        @Volatile var len: Long = 0L,
        @Volatile var transfer: Visits.Transfer? = null,
    ) {
        fun exists() = mediaUri != null || file?.exists() == true
        fun discard(cr: android.content.ContentResolver?) {
            transfer?.let { Visits.end(it) }
            transfer = null
            runCatching { file?.delete() }
            val mu = mediaUri; if (mu != null) runCatching { cr?.delete(mu, null, null) }
        }
    }
    private val staged = ConcurrentHashMap<String, StagedUpload>()

    fun start(preferredPort: Int): Int {
        val s = bind(preferredPort) ?: bind(0) ?: throw IOException("Could not open a port")
        server = s
        Thread({ acceptLoop(s) }, "astradrop-accept").start()
        return s.localPort
    }

    fun stop() {
        try { server?.close() } catch (_: IOException) {}
        pool.shutdownNow()
        val cr0 = runCatching { ctx.contentResolver }.getOrNull(); staged.values.forEach { it.discard(cr0) }
        staged.clear()
    }

    private fun bind(port: Int): ServerSocket? = try {
        (tls?.serverSocketFactory?.createServerSocket() ?: ServerSocket()).apply { reuseAddress = true; bind(InetSocketAddress(port)) }
    } catch (_: IOException) {
        null
    }

    private fun acceptLoop(s: ServerSocket) {
        while (!s.isClosed) {
            val c = try { s.accept() } catch (_: IOException) { break }
            try { pool.execute { handle(c) } } catch (_: Exception) { c.close() }
        }
    }

    // ---------------------------------------------------------------- connection handling

    private fun handle(sock: Socket) {
        sock.use {
            currentSocket.set(sock)
            try {
                sock.tcpNoDelay = true
                sock.soTimeout = 20_000
                clientIp.set(sock.inetAddress?.hostAddress)
                val input = BufferedInputStream(sock.getInputStream(), 64 * 1024)
                val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
                var served = 0
                while (served < MAX_REQUESTS_PER_CONNECTION) {
                    val requestLine = try { readLine(input) } catch (_: SocketTimeoutException) { null } ?: break
                    if (requestLine.isEmpty()) continue
                    val headers = HashMap<String, String>()
                    while (true) {
                        val line = readLine(input) ?: return
                        if (line.isEmpty()) break
                        val i = line.indexOf(':')
                        if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
                    }
                    val parts = requestLine.split(' ')
                    if (parts.size < 2) return
                    served++
                    val clientClose = headers["connection"]?.contains("close", ignoreCase = true) == true ||
                        parts.getOrNull(2) == "HTTP/1.0"
                    keepAlive.set(!clientClose && served < MAX_REQUESTS_PER_CONNECTION)
                    acceptGzip.set(headers["accept-encoding"]?.contains("gzip", ignoreCase = true) == true)

                    val method = parts[0].uppercase()
                    val target = parts[1]
                    route(method, target.substringBefore('?'), parseQuery(target.substringAfter('?', "")), headers, input, out)
                    out.flush()
                    if (keepAlive.get() != true) break
                }
            } catch (_: Exception) {
                // client went away mid-transfer; nothing to do
            } finally {
                currentSocket.remove()
            }
        }
    }

    private fun route(
        method: String, path: String, query: Map<String, String>, headers: Map<String, String>,
        input: InputStream, out: OutputStream,
    ) {
        val segs = path.split('/').filter { it.isNotEmpty() }.map { decode(it) }
        ShareState.lastHitMs = android.os.SystemClock.elapsedRealtime()
        reqLang.set(I18n.webLang(headers["accept-language"]))
        val isHead = method == "HEAD"
        // the app icon for the page header: not secret, so no link code needed (the expired page shows it too)
        if (segs.size == 1 && segs[0] == "icon.png" && method == "GET") { serveIcon(out); return }
        if (segs.size == 1 && segs[0] == "pin" && method == "POST") {
            if (PinPref.gateOn(ctx)) {
                handlePin(headers, input, out)
            } else {
                keepAlive.set(false)
                sendText(out, 403, "application/json", jsonObj("ok" to false, "err" to w("Wrong PIN")))
            }
            return
        }
        // the Home Screen web app finished pairing: its one-time code is the key, not the link
        if (segs.size == 1 && segs[0] == "pp" && method == "GET") {
            val peer = PushPeers.accept(ctx, query["c"].orEmpty(), query["e"].orEmpty(), query["p"].orEmpty(),
                query["a"].orEmpty(), pageLang(), query["d"] == "1", query["m"] == "1")
            sendText(out, if (peer != null) 200 else 403, "text/html; charset=utf-8", pairedPage(peer, headers["host"]))
            return
        }
        // a paired iPhone's web app renewing a subscription iOS dropped: its own secret is the key
        if (segs.size == 1 && segs[0] == "pr" && method == "GET") {
            val peer = PushPeers.reconnect(ctx, query["i"].orEmpty(), query["s"].orEmpty(), query["e"].orEmpty(),
                query["p"].orEmpty(), query["a"].orEmpty())
            sendText(out, if (peer != null) 200 else 403, "text/html; charset=utf-8", pairedPage(peer, headers["host"]))
            return
        }
        // a paired iPhone opening this phone's page by itself ("Send files" in its web app)
        if (segs.size == 1 && segs[0] == "ps" && method == "GET" && !isHead && !isPreviewBot(headers["user-agent"])) {
            val peer = PushPeers.bySecret(ctx, query["i"].orEmpty(), query["s"].orEmpty())
            if (peer == null || !ShareState.running) { sendText(out, 403, "text/html; charset=utf-8", expiredPage()); return }
            head(out, 302, listOf("Location" to "/${ShareState.token}/?k=${Devices.ticketForPeer(peer.id, peer.devId)}", "Content-Length" to "0", "Cache-Control" to "no-store"))
            return
        }
        // a paired iPhone's worker: it showed the notification (so it's still paired and on this network)
        if (segs.size == 1 && segs[0] == "ack") {
            PushPeers.ack(query["n"])
            head(out, 204, listOf("Content-Length" to "0", "Cache-Control" to "no-store"))
            return
        }
        // the web app removed this phone: forget that device here too
        if (segs.size == 1 && segs[0] == "pu" && method == "GET" && !isHead) {
            PushPeers.unpair(ctx, query["i"].orEmpty(), query["s"].orEmpty())
            head(out, 204, listOf("Content-Length" to "0", "Cache-Control" to "no-store"))
            return
        }
        // the web app checking that this phone can be reached before it opens anything
        if (segs.size == 1 && segs[0] == "ping") {
            head(out, 204, listOf("Access-Control-Allow-Origin" to WebPush.SITE.substringBefore("/AstraDrop").trimEnd('/'), "Content-Length" to "0", "Cache-Control" to "no-store"))
            return
        }
        if (PinPref.gateOn(ctx) && segs.isEmpty() && (method == "GET" || isHead)) {
            val existing = Devices.bySecret(cookie(headers["cookie"], COOKIE))
            if (existing != null) {
                head(out, 302, listOf("Location" to "/${ShareState.token}/", "Content-Length" to "0", "Cache-Control" to "no-store"))
            } else {
                sendText(out, 200, "text/html; charset=utf-8", pinPage(), isHead)
            }
            return
        }
        val tokenOk = segs.isNotEmpty() && LinkCode.matches(segs[0], ShareState.token)
        val dev = if (tokenOk) Devices.bySecret(cookie(headers["cookie"], COOKIE)) else null
        val readsBody = method == "POST" && tokenOk && dev?.approved == true && (
            (segs.size == 2 && (segs[1] == "u" || segs[1] == "x")) ||
                (segs.size == 3 && segs[1] == "up" && segs[2] == "chunk")
            )
        val hasBody = (headers["content-length"]?.toLongOrNull() ?: 0L) > 0L || headers.containsKey("transfer-encoding")
        if (hasBody && !readsBody) keepAlive.set(false) // body won't be read, so this connection can't be reused
        if (!tokenOk) {
            sendText(out, 404, "text/html; charset=utf-8", expiredPage())
            return
        }
        val page = "/${ShareState.token}/"
        // a tap or QR code: swap its one-time ticket for this browser's cookie, then drop it from the address
        val ticket = query["k"]
        if (segs.size == 1 && ticket != null && (method == "GET" || isHead)) {
            // Never consume a one-time ticket on HEAD probes or messaging app link-preview bots
            if (isHead || isPreviewBot(headers["user-agent"])) {
                sendText(out, 200, "text/html; charset=utf-8", "<!doctype html><title>AstraDrop</title>", isHead)
                return
            }
            val joined = Devices.join(ticket, headers["user-agent"], dev, Ask.on(ctx))
            if (joined == null && dev == null) {
                sendText(out, 403, "text/html; charset=utf-8", expiredPage())
                return
            }
            if (joined != null) Devices.takePeerJoin(joined)?.let { PushPeers.rebind(ctx, it, joined.id) }
            val h = mutableListOf("Location" to page, "Content-Length" to "0", "Cache-Control" to "no-store")
            if (joined != null && joined !== dev) {
                val maxAge = if (TrustPref.on(ctx)) 2_592_000 else 86_400
                h += "Set-Cookie" to "$COOKIE=${joined.secret}; Path=/; Max-Age=$maxAge; HttpOnly; SameSite=Lax" + if (tls != null) "; Secure" else ""
                if (joined.approved && TrustPref.on(ctx)) Devices.saveTrusted(ctx)
                if (!joined.approved) onAsk(joined)
            }
            head(out, 302, h)
            return
        }
        if (segs.size == 1 && !path.endsWith("/")) {
            head(out, 302, listOf("Location" to page, "Content-Length" to "0"))
            return
        }
        if (dev == null) {
            if (segs.size == 1) sendText(out, 403, "text/html; charset=utf-8", expiredPage(), isHead)
            else sendText(out, 403, "text/plain; charset=utf-8", "gone")
            return
        }
        // GET /<token>/hi?w=&h=&r=&t=&m=: the page's screen size (and Android model) to name the device
        if (segs.size == 2 && segs[1] == "hi" && method == "GET") {
            Devices.hello(ctx, dev, headers["user-agent"], query["m"]?.take(60),
                query["w"]?.toIntOrNull() ?: 0, query["h"]?.toIntOrNull() ?: 0,
                query["r"]?.toFloatOrNull() ?: 0f, query["t"] == "1")
            sendText(out, 200, "application/json", "{}")
            return
        }
        if (!dev.approved) {
            when {
                segs.size == 2 && segs[1] == "ids" -> sendText(out, 200, "text/plain", "wait")
                segs.size == 1 -> sendText(out, 200, "text/html; charset=utf-8", waitPage(dev), isHead)
                else -> sendText(out, 403, "text/plain; charset=utf-8", "wait")
            }
            return
        }
        Visits.seen(ctx, dev, clientIp.get())
        when {
            segs.size == 1 && (method == "GET" || isHead) -> sendText(out, 200, "text/html; charset=utf-8", indexPage(headers["host"], dev), isHead)
            segs.size >= 3 && segs[1] == "f" && (method == "GET" || isHead) -> serveFile(segs[2], query, headers, out, isHead, dev)
            segs.size == 3 && segs[1] == "t" && method == "GET" -> serveThumb(segs[2], out)
            segs.size == 3 && segs[1] == "p" && method == "GET" -> servePreview(segs[2], out)
            segs.size == 2 && segs[1] == "u" && method == "POST" -> receiveUpload(query, headers, input, out, dev)
            segs.size == 3 && segs[1] == "up" && segs[2] == "init" && method == "POST" -> uploadInit(query, out, dev)
            segs.size == 3 && segs[1] == "up" && segs[2] == "chunk" && method == "POST" -> uploadChunk(query, headers, input, out, dev)
            segs.size == 3 && segs[1] == "up" && segs[2] == "done" && method == "POST" -> uploadDone(query, out, dev)
            segs.size == 3 && segs[1] == "up" && segs[2] == "cancel" && method == "POST" -> uploadCancel(query, out, dev)
            segs.size == 2 && segs[1] == "x" && method == "POST" -> receiveText(headers, input, out, dev)
            segs.size == 3 && segs[1] == "xd" && method == "POST" -> deleteWebText(segs[2], out, dev)
            segs.size == 2 && segs[1] == "z" && (method == "GET" || isHead) -> serveZip(query, headers, out, isHead, dev)
            segs.size == 3 && segs[1] == "c" && method == "POST" -> compress(segs[2], out, dev)
            segs.size == 3 && segs[1] == "cp" && method == "GET" -> compressProgress(segs[2], out)
            segs.size == 3 && segs[1] == "r" && method == "POST" -> revert(segs[2], out, dev)
            // which files are shared, so an open page can notice files added or removed on the phone
            segs.size == 2 && segs[1] == "ids" && method == "GET" -> sendText(out, 200, "text/plain", listSignature(dev))
            segs.size == 2 && segs[1] == "state" && method == "GET" -> sendText(out, 200, "application/json", stateJson(dev))
            else -> sendText(out, 404, "text/plain; charset=utf-8", w("Not found"))
        }
    }

    // ---------------------------------------------------------------- files

    private fun serveFile(id: String, query: Map<String, String>, headers: Map<String, String>, out: OutputStream, isHead: Boolean, dev: Devices.Device) {
        RawConverter.await(id) // a DNG still being turned into JPEG
        // what THIS device picked (Compress/Original), not what another device picked
        val item = ShareState.items.find { it.id == id }?.let { Compressor.view(dev, it) }
        if (item == null) {
            sendText(out, 404, "text/plain; charset=utf-8", w("This file isn't available anymore."))
            return
        }
        val total = item.size
        val etag = if (total >= 0) "\"" + Integer.toHexString((item.id + ":" + item.uri + ":" + total).hashCode()) + "\"" else null
        var start = 0L
        var end = total - 1
        var partial = false
        val range = headers["range"]
        val ifRange = headers["if-range"]
        if (range != null && total > 0 && range.startsWith("bytes=") && (ifRange == null || etag == null || ifRange == etag)) {
            val spec = range.removePrefix("bytes=").substringBefore(',').trim()
            val a = spec.substringBefore('-').trim()
            val b = spec.substringAfter('-', "").trim()
            try {
                if (a.isEmpty()) {
                    start = maxOf(0L, total - b.toLong())
                } else {
                    start = a.toLong()
                    if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1)
                }
            } catch (_: NumberFormatException) {
                start = 0; end = total - 1
            }
            if (start > end || start >= total) {
                head(out, 416, listOf("Content-Range" to "bytes */$total", "Content-Length" to "0"))
                return
            }
            partial = true
        }
        val length = if (total >= 0) end - start + 1 else -1L
        if (length < 0) keepAlive.set(false) // unknown size: the end of the body is marked by closing
        val disposition = if (query["dl"] == "1") "attachment" else "inline"
        val h = mutableListOf(
            "Content-Type" to item.mime,
            "Accept-Ranges" to if (total >= 0) "bytes" else "none",
            "Content-Disposition" to "$disposition; filename*=UTF-8''${encode(item.name)}",
            "Cache-Control" to "no-store",
        )
        if (etag != null) h += "ETag" to etag
        if (length >= 0) h += "Content-Length" to length.toString()
        if (partial) h += "Content-Range" to "bytes $start-$end/$total"
        head(out, if (partial) 206 else 200, h)
        if (isHead) return
        // whole-file reads are what the iPhone saves; range reads (video scrubbing) aren't shown
        val tr = if (!partial || start == 0L) Visits.begin(false, item.name, length, dev, currentSocket.get()) else null
        val sent = try { openAt(item.uri, start).use { copy(it, out, length, tr) } } finally { tr?.let { Visits.end(it) } }
        if (length >= 0 && sent != length) keepAlive.set(false)
        // the whole file reached the iPhone (it can save it from here): count it as had
        else if (start == 0L && (total < 0 || end == total - 1)) gotIt(dev, listOf(item.id))
    }

    private fun openAt(uri: Uri, start: Long): InputStream {
        if (start > 0) {
            var fis: ParcelFileDescriptor.AutoCloseInputStream? = null
            try {
                val pfd = ctx.contentResolver.openFileDescriptor(uri, "r")
                if (pfd != null) {
                    fis = ParcelFileDescriptor.AutoCloseInputStream(pfd)
                    fis.channel.position(start)
                    return fis
                }
            } catch (_: Exception) {
                try { fis?.close() } catch (_: IOException) {}
            }
        }
        val ins = ctx.contentResolver.openInputStream(uri) ?: throw FileNotFoundException(uri.toString())
        var skip = start
        while (skip > 0) {
            val n = ins.skip(skip)
            if (n <= 0) break
            skip -= n
        }
        return ins
    }

    /**
     * All shared files (or just ?ids=1,4,7) as one ZIP, streamed without compression
     * (photos and videos are already compressed). On the iPhone it lands in Files as a
     * single download; tapping it unpacks a folder whose contents can all be saved to
     * Photos in one go.
     */
    private fun serveZip(query: Map<String, String>, headers: Map<String, String>, out: OutputStream, isHead: Boolean, dev: Devices.Device) {
        val ids = query["ids"]?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }?.toSet()
        ShareState.items.filter { ids == null || it.id in ids }.forEach { RawConverter.await(it.id) }
        val chosen = Compressor.viewAll(dev).filter { ids == null || it.id in ids }
        if (chosen.isEmpty()) {
            sendText(out, 404, "text/plain; charset=utf-8", w("No files to download."))
            return
        }
        val fileName = if (ids == null) "AstraDrop.zip" else "AstraDrop-liked.zip"
        val used = HashSet<String>()
        val entryNames = chosen.map { item ->
            val base = if (item.relPath.isNotBlank()) item.relPath else item.name
            var entry = base
            var n = 1
            while (!used.add(entry.lowercase())) {
                val slash = base.lastIndexOf('/')
                val dir = if (slash >= 0) base.substring(0, slash + 1) else ""
                val fn = if (slash >= 0) base.substring(slash + 1) else base
                val dot = fn.lastIndexOf('.')
                entry = dir + if (dot > 0) "${fn.substring(0, dot)} ($n)${fn.substring(dot)}" else "$fn ($n)"
                n++
            }
            entry
        }
        if (!StoredZip.fits(entryNames, chosen.map { it.size })) {
            streamZip(chosen, entryNames, fileName, out, isHead, dev)
            return
        }
        val zip = StoredZip(chosen.mapIndexed { i, item ->
            StoredZip.Entry(item.uri.toString(), entryNames[i], item.size) { ctx.contentResolver.openInputStream(item.uri) }
        }, ShareState.startedAt)
        val total = zip.total
        // same files, same bytes: a resumed download may carry on from where it stopped
        val etag = "\"" + Integer.toHexString((ShareState.token + chosen.joinToString { it.id + ":" + it.uri + ":" + it.size }).hashCode()) + "\""
        var start = 0L
        var end = total - 1
        val range = headers["range"]
        val ifRange = headers["if-range"]
        val partial = range != null && range.startsWith("bytes=") && (ifRange == null || ifRange == etag)
        if (partial) {
            val spec = range!!.removePrefix("bytes=").substringBefore(',').trim()
            val a = spec.substringBefore('-').trim()
            val b = spec.substringAfter('-', "").trim()
            try {
                if (a.isEmpty()) start = maxOf(0L, total - b.toLong())
                else { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), total - 1) }
            } catch (_: NumberFormatException) { start = 0; end = total - 1 }
            if (start > end || start >= total) {
                head(out, 416, listOf("Content-Range" to "bytes */$total", "Content-Length" to "0"))
                return
            }
        }
        val length = end - start + 1
        val h = mutableListOf(
            "Content-Type" to "application/zip",
            "Content-Disposition" to "attachment; filename=\"$fileName\"",
            "Cache-Control" to "no-store",
            "Accept-Ranges" to "bytes",
            "ETag" to etag,
            "Content-Length" to length.toString(),
        )
        if (partial) h += "Content-Range" to "bytes $start-$end/$total"
        head(out, if (partial) 206 else 200, h)
        if (isHead) return
        val tr = Visits.begin(false, fileName, total, dev, currentSocket.get())
        tr.done = start
        val sent = try {
            zip.write(out, start, end) { n ->
                if (tr.cancelled) throw IOException("cancelled")
                Visits.progress(tr, start + n)
            }
        } catch (e: Exception) {
            keepAlive.set(false); -1L
        } finally {
            Visits.end(tr)
        }
        if (sent != length) keepAlive.set(false)
        else if (end == total - 1) gotIt(dev, chosen.map { it.id })
    }

    /** Archives too big for [StoredZip]: streamed as ZIP64, so no size up front and no resuming. */
    private fun streamZip(chosen: List<SharedItem>, names: List<String>, fileName: String, out: OutputStream, isHead: Boolean, dev: Devices.Device) {
        keepAlive.set(false) // size isn't known up front, so the end is marked by closing
        head(out, 200, listOf(
            "Content-Type" to "application/zip",
            "Content-Disposition" to "attachment; filename=\"$fileName\"",
            "Cache-Control" to "no-store",
        ))
        if (isHead) return
        val tr = Visits.begin(false, fileName, chosen.sumOf { maxOf(0L, it.size) }, dev, currentSocket.get())
        var done = 0L
        try {
            val zos = ZipOutputStream(out)
            zos.setLevel(Deflater.NO_COMPRESSION)
            chosen.forEachIndexed { i, item ->
                zos.putNextEntry(ZipEntry(names[i]))
                ctx.contentResolver.openInputStream(item.uri)?.use { ins ->
                    val base = done
                    done += copy(ins, zos, -1, null) { n ->
                        if (tr.cancelled) throw IOException("cancelled")
                        Visits.progress(tr, base + n)
                    }
                }
                zos.closeEntry()
            }
            zos.finish()
            gotIt(dev, chosen.map { it.id })
        } finally {
            Visits.end(tr)
        }
    }

    /** [dev] has these shared files in full now. */
    private fun gotIt(dev: Devices.Device, ids: List<String>) {
        if (dev.got.addAll(ids)) ShareState.notifyChanged()
    }

    /** POST /<token>/c/<id>: compress one photo or video (see [Compressor]) and report its new size. */
    private fun compress(id: String, out: OutputStream, dev: Devices.Device) {
        val done = Compressor.compressFor(ctx, dev, id)
        val body = if (done == null) jsonObj("ok" to false)
        else jsonObj("ok" to true, "s" to fmtSize(done.size), "n" to done.name, "b" to done.size)
        sendText(out, 200, "application/json", body)
    }

    /** GET /<token>/p/<id>: screen-sized JPEG of a big photo for the viewer (see [Previews]). */
    /** POST /<token>/r/<id>: undo a compression and report the original's size. */
    private fun revert(id: String, out: OutputStream, dev: Devices.Device) {
        val prev = Compressor.revertFor(dev, id)
        val body = if (prev == null) jsonObj("ok" to false)
        else jsonObj("ok" to true, "s" to fmtSize(prev.size), "n" to prev.name, "b" to prev.size)
        sendText(out, 200, "application/json", body)
    }

    /**
     * GET /<token>/cp/<id>: how far a running compression is. `p` is 0..1 (-1 when
     * nothing is running), `eta` the seconds left, measured from the speed so far.
     */
    private fun compressProgress(id: String, out: OutputStream) {
        val pr = Compressor.progressAny(id)
        val body = when {
            pr == null -> "{\"p\":-1}"
            pr.startMs == 0L -> "{\"p\":0,\"wait\":true}"
            else -> {
                val p = pr.done
                val secs = (android.os.SystemClock.elapsedRealtime() - pr.startMs) / 1000.0
                val eta = if (p >= 0.02f) ", \"eta\":${Math.round(secs * (1 - p) / p)}" else ""
                String.format(Locale.US, "{\"p\":%.4f%s}", p, eta)
            }
        }
        sendText(out, 200, "application/json", body)
    }

    private fun serveRawImageFallback(item: SharedItem, out: OutputStream, cache: String): Boolean {
        val ins = runCatching { ctx.contentResolver?.openInputStream(item.uri) }.getOrNull() ?: return false
        ins.use { src ->
            val h = mutableListOf("Content-Type" to item.mime, "Cache-Control" to cache)
            if (item.size > 0) h += "Content-Length" to item.size.toString()
            else keepAlive.set(false)
            head(out, 200, h)
            val sent = copy(src, out, -1L)
            if (item.size > 0 && sent != item.size) keepAlive.set(false)
        }
        return true
    }

    private fun servePreview(id: String, out: OutputStream) {
        RawConverter.await(id)
        val item = ShareState.items.find { it.id == id }
        val bytes = item?.let { Previews.get(ctx, it.uri) }
        if (bytes == null) {
            if (item != null && item.mime.startsWith("image/") && !item.mime.contains("dng", true) &&
                serveRawImageFallback(item, out, "private, max-age=3600")
            ) return
            sendText(out, 404, "text/plain", "")
            return
        }
        head(out, 200, listOf("Content-Type" to Previews.MIME, "Content-Length" to bytes.size.toString(), "Cache-Control" to "private, max-age=3600"))
        out.write(bytes)
    }

    private fun serveThumb(id: String, out: OutputStream) {
        val item = ShareState.items.find { it.id == id }
        // a DNG's own thumbnail can come out sideways, so converted RAWs use their JPEG
        val thumb = item?.let {
            val fromOrig = it.orig != null && it.origMime?.contains("dng", ignoreCase = true) != true
            if (fromOrig) ThumbStore.get(ctx, it.orig!!, it.origMime ?: it.mime)
            else ThumbStore.get(ctx, it.uri, it.mime)
        }
        val cache = if (RawConverter.isConverting(id)) "no-store" else "private, max-age=3600"
        if (thumb == null || thumb.bytes.isEmpty()) {
            if (item != null && item.mime.startsWith("image/") && !item.mime.contains("dng", true) &&
                (item.size in 1..(12L * 1024 * 1024) || item.size < 0) &&
                serveRawImageFallback(item, out, cache)
            ) return
            sendText(out, 404, "text/plain", "")
            return
        }
        head(out, 200, listOf("Content-Type" to thumb.mime, "Content-Length" to thumb.bytes.size.toString(), "Cache-Control" to cache))
        out.write(thumb.bytes)
    }

    // ---------------------------------------------------------------- uploads (iPhone -> this phone)

    private fun cleanName(rawName: String?): String =
        (rawName?.takeIf { it.isNotBlank() } ?: "upload-${System.currentTimeMillis()}")
            .replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1f]"), "_").take(150)

    private fun mimeFor(name: String, queryMime: String?): String {
        val ext = name.substringAfterLast('.', "").lowercase()
        return queryMime?.takeIf { it.isNotBlank() }
            ?: runCatching { MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }.getOrNull()
            ?: "application/octet-stream"
    }

    private fun insertMedia(name: String, mime: String, subFolder: String = ""): Uri? {
        val dir = SaveFolderPref.folder(ctx)
        val cleanSub = cleanFolder(subFolder)
        val relDir = if (cleanSub.isNotEmpty()) "$dir/$cleanSub" else dir
        val (collection, relPath) = when {
            mime.startsWith("image/") -> MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Pictures/$relDir"
            mime.startsWith("video/") -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Movies/$relDir"
            else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY) to "Download/$relDir"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return ctx.contentResolver.insert(collection, values) ?: run {
            val dot = name.lastIndexOf('.')
            val unique = if (dot > 0) "${name.substring(0, dot)} (${(System.nanoTime() % 10000).toInt()})${name.substring(dot)}"
            else "$name (${(System.nanoTime() % 10000).toInt()})"
            values.put(MediaStore.MediaColumns.DISPLAY_NAME, unique)
            ctx.contentResolver.insert(collection, values)
        }
    }

    private fun hasSpace(needed: Long): Boolean {
        val avail = runCatching {
            val dir = android.os.Environment.getExternalStorageDirectory() ?: return@runCatching null
            val st = android.os.StatFs(dir.path)
            if (st.totalBytes > 0L) st.availableBytes else null
        }.getOrNull()
        return avail == null || needed <= avail - 64L * 1024 * 1024
    }

    private fun receiveUpload(query: Map<String, String>, headers: Map<String, String>, input: InputStream, out: OutputStream, dev: Devices.Device) {
        val length = headers["content-length"]?.toLongOrNull()
        if (length == null) {
            keepAlive.set(false)
            sendText(out, 411, "text/plain", "Content-Length required")
            return
        }
        if (length < 0) {
            keepAlive.set(false)
            sendText(out, 400, "text/plain", "Invalid Content-Length")
            return
        }
        if (!hasSpace(length)) {
            keepAlive.set(false)
            sendText(out, 507, "text/plain", "Not enough storage space")
            return
        }
        if (headers["expect"]?.equals("100-continue", ignoreCase = true) == true) {
            out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray()); out.flush()
        }
        val name = cleanName(query["n"])
        val mime = mimeFor(name, query["m"])
        val subFolder = cleanFolder(query["p"])
        val cr = ctx.contentResolver
        val dest = insertMedia(name, mime, subFolder)
        if (dest == null) {
            keepAlive.set(false)
            sendText(out, 500, "text/plain", "Could not create file on phone")
            return
        }
        val copied = try {
            val tr = Visits.begin(true, name, length, dev, currentSocket.get())
            try { cr.openOutputStream(dest)?.use { copy(input, it, length, tr) } ?: -1L } finally { Visits.end(tr) }
        } catch (_: Exception) {
            -1L
        }
        if (copied != length) {
            cr.delete(dest, null, null)
            keepAlive.set(false)
            sendText(out, 500, "text/plain", "Upload interrupted")
            return
        }
        cr.update(dest, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        onUpload(ReceivedItem(name, dest, mime), dev)
        sendText(out, 200, "application/json", "{\"ok\":true}")
    }

    private fun uploadDir(): File = File(ctx.cacheDir, "uploads").apply { mkdirs() }

    private fun uploadInit(query: Map<String, String>, out: OutputStream, dev: Devices.Device) {
        val existingId = query["id"]?.takeIf { it.isNotBlank() }
        if (existingId != null) {
            val s = staged[existingId]
            if (s != null && s.devSecret == dev.secret && s.exists()) {
                s.lastAt = System.currentTimeMillis()
                sendText(out, 200, "application/json", jsonObj("id" to s.id, "offset" to s.len))
                return
            }
        }
        val total = query["s"]?.toLongOrNull() ?: 0L
        if (total < 0) {
            sendText(out, 400, "text/plain", "Invalid size")
            return
        }
        val now = System.currentTimeMillis()
        staged.entries.removeIf { (_, u) ->
            val stale = now - u.lastAt > 3_600_000L
            if (stale) u.discard(runCatching { ctx.contentResolver }.getOrNull())
            stale
        }
        val name = cleanName(query["n"])
        val mime = mimeFor(name, query["m"])
        val subFolder = cleanFolder(query["p"])
        val uid = LinkCode.new()
        // write straight into MediaStore (needs only 1x the size); fall back to a cache staging file
        var direct: Uri? = null
        if (hasSpace(total)) {
            direct = runCatching {
                val u = insertMedia(name, mime, subFolder)
                if (u != null) {
                    val ok = ctx.contentResolver.openFileDescriptor(u, "rw")?.use { true } ?: false
                    if (!ok) { runCatching { ctx.contentResolver.delete(u, null, null) }; null } else u
                } else null
            }.getOrNull()
        }
        if (direct != null) {
            staged[uid] = StagedUpload(uid, null, direct, name, mime, total, dev.secret, subFolder, now)
        } else {
            if (!hasSpace(total * 2)) {
                sendText(out, 507, "text/plain", "Not enough storage space")
                return
            }
            val file = File(uploadDir(), "$uid.part")
            runCatching { file.createNewFile() }
            staged[uid] = StagedUpload(uid, file, null, name, mime, total, dev.secret, subFolder, now)
        }
        sendText(out, 200, "application/json", jsonObj("id" to uid, "offset" to 0L))
    }

    private fun uploadChunk(query: Map<String, String>, headers: Map<String, String>, input: InputStream, out: OutputStream, dev: Devices.Device) {
        val uid = query["id"].orEmpty()
        val s = staged[uid]
        if (s == null || s.devSecret != dev.secret) {
            keepAlive.set(false)
            sendText(out, 404, "text/plain", "Upload session missing")
            return
        }
        val length = headers["content-length"]?.toLongOrNull()
        if (length == null || length < 0) {
            keepAlive.set(false)
            sendText(out, 400, "text/plain", "Invalid Content-Length")
            return
        }
        val off = query["off"]?.toLongOrNull() ?: 0L
        val curLen = s.len
        if (off < 0 || off > curLen) {
            keepAlive.set(false)
            sendText(out, 409, "text/plain", "Invalid offset")
            return
        }
        val tr = s.transfer?.also {
            it.socket = currentSocket.get()
        } ?: Visits.begin(true, s.name, s.total.coerceAtLeast(off + length), dev, currentSocket.get(), initialDone = off).also {
            s.transfer = it
        }
        var ok = false
        try {
            val buf = ByteArray(256 * 1024)
            fun pump(write: (ByteArray, Int) -> Unit) {
                var left = length
                var written = 0L
                while (left > 0) {
                    if (tr.cancelled) throw IOException("cancelled")
                    val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                    if (n < 0) break
                    write(buf, n)
                    left -= n
                    written += n
                    Visits.progress(tr, off + written)
                }
                ok = written == length
            }
            if (s.mediaUri != null) {
                ctx.contentResolver.openFileDescriptor(s.mediaUri, "rw")?.use { pfd ->
                    java.io.FileOutputStream(pfd.fileDescriptor).use { fos ->
                        val ch = fos.channel
                        ch.position(off)
                        pump { b, n -> val bb = java.nio.ByteBuffer.wrap(b, 0, n); while (bb.hasRemaining()) ch.write(bb) }
                        if (ok) ch.truncate(off + length)
                    }
                } ?: throw IOException("no fd")
            } else {
                RandomAccessFile(s.file!!, "rw").use { raf ->
                    raf.seek(off)
                    raf.setLength(off)
                    pump { b, n -> raf.write(b, 0, n) }
                }
            }
        } catch (_: Exception) {
            ok = false
        }
        s.lastAt = System.currentTimeMillis()
        if (!ok) {
            s.transfer = null
            Visits.end(tr)
            keepAlive.set(false)
            sendText(out, 500, "text/plain", "Chunk interrupted")
            return
        }
        s.len = off + length
        sendText(out, 200, "application/json", jsonObj("offset" to s.len))
    }

    private fun uploadDone(query: Map<String, String>, out: OutputStream, dev: Devices.Device) {
        val uid = query["id"].orEmpty()
        val s = staged[uid]
        if (s == null || s.devSecret != dev.secret || !s.exists()) {
            sendText(out, 404, "text/plain", "Upload session missing")
            return
        }
        staged.remove(uid)
        s.transfer?.let { Visits.end(it) }
        s.transfer = null
        val cr = ctx.contentResolver
        if (s.mediaUri != null) {
            cr.update(s.mediaUri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
            onUpload(ReceivedItem(s.name, s.mediaUri, s.mime), dev)
            sendText(out, 200, "application/json", "{\"ok\":true}")
            return
        }
        val file = s.file!!
        val subFolder = s.subFolder.ifEmpty { cleanFolder(query["p"]) }
        val dest = insertMedia(s.name, s.mime, subFolder)
        if (dest == null) {
            file.delete()
            sendText(out, 500, "text/plain", "Could not create file on phone")
            return
        }
        val ok = try {
            file.inputStream().use { ins ->
                cr.openOutputStream(dest)?.use { os -> copy(ins, os, -1L) } != null
            }
        } catch (_: Exception) {
            false
        } finally {
            file.delete()
        }
        if (!ok) {
            cr.delete(dest, null, null)
            sendText(out, 500, "text/plain", "Could not save file")
            return
        }
        cr.update(dest, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
        onUpload(ReceivedItem(s.name, dest, s.mime), dev)
        sendText(out, 200, "application/json", "{\"ok\":true}")
    }

    private fun uploadCancel(query: Map<String, String>, out: OutputStream, dev: Devices.Device) {
        val uid = query["id"].orEmpty()
        val s = staged[uid]
        if (s != null && s.devSecret == dev.secret) {
            staged.remove(uid)
            s.discard(runCatching { ctx.contentResolver }.getOrNull())
        }
        sendText(out, 200, "application/json", "{\"ok\":true}")
    }

    /** POST /<token>/x: text or a link typed on the iPhone (UTF-8 body). */
    private fun receiveText(headers: Map<String, String>, input: InputStream, out: OutputStream, dev: Devices.Device) {
        val length = headers["content-length"]?.toLongOrNull()
        if (length == null || length > ShareState.MAX_TEXT * 4L) {
            keepAlive.set(false)
            sendText(out, 413, "text/plain", "Too long")
            return
        }
        val buf = ByteArray(length.toInt())
        var got = 0
        while (got < buf.size) {
            val n = input.read(buf, got, buf.size - got)
            if (n < 0) break
            got += n
        }
        if (got != buf.size) {
            keepAlive.set(false)
            sendText(out, 400, "text/plain", "Interrupted")
            return
        }
        val text = String(buf, Charsets.UTF_8).trim().take(ShareState.MAX_TEXT)
        val added = if (text.isNotEmpty()) {
            onText(text, dev)
            dev.addWebText(text)
        } else null
        val resp = if (added != null) jsonObj("ok" to true, "id" to added.id, "text" to added.text) else jsonObj("ok" to true)
        sendText(out, 200, "application/json", resp)
    }

    private fun deleteWebText(id: String, out: OutputStream, dev: Devices.Device) {
        dev.webTexts.removeAll { it.id == id }
        sendText(out, 200, "application/json", "{\"ok\":true}")
    }

    private fun handlePin(headers: Map<String, String>, input: InputStream, out: OutputStream) {
        val length = headers["content-length"]?.toLongOrNull() ?: 0L
        if (length <= 0 || length > 256) {
            keepAlive.set(false)
            sendText(out, 400, "application/json", "{\"ok\":false}")
            return
        }
        val buf = ByteArray(length.toInt())
        var got = 0
        while (got < buf.size) {
            val n = input.read(buf, got, buf.size - got)
            if (n < 0) break
            got += n
        }
        val pin = String(buf, 0, got, Charsets.UTF_8).trim()
        val res = Devices.joinByPin(ctx, clientIp.get(), pin, headers["user-agent"], Ask.on(ctx))
        when (res.status) {
            Devices.PinStatus.LOCKED -> sendText(out, 429, "application/json", jsonObj("ok" to false, "err" to w("Too many tries. Wait a moment.")))
            Devices.PinStatus.WRONG -> sendText(out, 403, "application/json", jsonObj("ok" to false, "err" to w("Wrong PIN")))
            Devices.PinStatus.OK -> {
                val dev = res.dev!!
                if (!dev.approved) onAsk(dev)
                val maxAge = if (TrustPref.on(ctx)) 2_592_000 else 86_400
                val cookieHeader = "$COOKIE=${dev.secret}; Path=/; Max-Age=$maxAge; HttpOnly; SameSite=Lax" + if (tls != null) "; Secure" else ""
                val body = jsonObj("ok" to true, "url" to "/${ShareState.token}/").toByteArray(Charsets.UTF_8)
                head(out, 200, listOf(
                    "Content-Type" to "application/json",
                    "Content-Length" to body.size.toString(),
                    "Cache-Control" to "no-store",
                    "Set-Cookie" to cookieHeader,
                ))
                out.write(body)
            }
        }
    }

    private fun pinPage(): String = """
<!doctype html><html lang="${pageLang()}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark"><title>AstraDrop</title><style>$CSS</style></head>
<body><div class="wrap">${top(false)}<div class="up glass"><h2 class="msg">${if (PinPref.enabled(ctx)) w("Enter PIN") else w("Enter the code")}</h2><p class="sub">${if (PinPref.enabled(ctx)) w("Enter the PIN shown on the Android phone to open the shared files.") else w("Enter the code shown on the Android phone under Computer.")}</p>
<div class="txrow" style="margin-top:16px;align-items:center"><input id="pin" type="${if (PinPref.enabled(ctx)) "password" else "text"}" inputmode="numeric" autocomplete="one-time-code" autofocus maxlength="8" placeholder="${if (PinPref.enabled(ctx)) w("PIN") else w("Code")}" onkeydown="if(event.key==='Enter')go()" style="flex:1;min-width:0;display:block;border:0;background:none;outline:none;padding:9px 0;font:18px -apple-system,system-ui;letter-spacing:.2em;color:var(--fg)">
<button class="btn" id="pb" type="button" onclick="go()" style="margin:0;padding:8px 18px">${w("Unlock")}</button></div><div id="pe" class="sub" style="color:var(--sel);margin-top:10px"></div></div></div>
<script>function go(){var el=document.getElementById('pin'),p=(el&&el.value||'').trim(),e=document.getElementById('pe'),b=document.getElementById('pb');if(!p){if(el)el.focus();return;}b.disabled=true;e.textContent='';
fetch('/pin',{method:'POST',body:p}).then(function(r){return r.text().then(function(t){var j={};try{j=JSON.parse(t)}catch(x){}if(!r.ok||!j.ok)throw j.err||'Error';location.replace(j.url)})})
.catch(function(m){e.textContent=m;b.disabled=false})}</script></body></html>
""".trimIndent()

    // ---------------------------------------------------------------- pages

    /** The launcher art scaled down once (96 px, PNG) and kept. */
    private fun serveIcon(out: OutputStream) {
        val png = iconBytes(ctx)
        if (png == null) { sendText(out, 404, "text/plain", ""); return }
        head(out, 200, listOf("Content-Type" to "image/png", "Content-Length" to png.size.toString(), "Cache-Control" to "public, max-age=86400"))
        out.write(png)
    }

    /** The app's mark (gold cube in open rings, like its icon), the name, and "Connected" with a live dot. */
    private fun top(connected: Boolean) = "<header class=\"top\">$MARK<h1>AstraDrop</h1>" +
        (if (connected) "<span class=\"chip\"><i></i>${w("Connected")}</span>" else "") + "</header>"

    /** Texts sent to the iPhone, each with Copy (and links tappable). */
    private fun textsHtml(): String {
        val texts = ShareState.texts.toList()
        if (texts.isEmpty()) return ""
        val sb = StringBuilder("<div class=\"row\"><h2>${w("Text")}</h2></div><div class=\"txts\">")
        for (t in texts) {
            val shown = esc(t.text).replace(Regex("https?://[^\\s<]+")) { m -> "<a href=\"${m.value}\" target=\"_blank\" rel=\"noopener\">${m.value}</a>" }
            sb.append("<div class=\"tx glass\"><div class=\"tv\">$shown</div><textarea hidden>${esc(t.text)}</textarea>")
                .append("<button class=\"btn soft\" onclick=\"cp(this)\">${w("Copy")}</button></div>")
        }
        return sb.append("</div>").toString()
    }

    /** Shown to a new device until it's allowed on the Android phone. */
    private fun waitPage(dev: Devices.Device): String = """
<!doctype html><html lang="${pageLang()}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark"><title>AstraDrop</title><style>$CSS</style></head>
<body><div class="wrap">${top(false)}<div class="up glass"><h2 class="msg">${w("Waiting for the Android phone")}</h2><p class="sub">${w("Tap Allow on the Android phone to open the files.")}</p></div></div>
<script>(function(){try{var q='w='+screen.width+'&h='+screen.height+'&r='+(window.devicePixelRatio||1)+'&t='+(navigator.maxTouchPoints>1?1:0);function go(m){fetch('hi?'+q+(m?'&m='+encodeURIComponent(m):''),{cache:'no-store'}).catch(function(){})}var u=navigator.userAgentData;if(u&&u.getHighEntropyValues)u.getHighEntropyValues(['model']).then(function(v){go(v.model)},function(){go()});else go()}catch(e){}})();setInterval(function(){fetch('ids',{cache:'no-store'}).then(function(r){if(r.status==403){location.reload();return}return r.text().then(function(t){if(t!='wait')location.reload()})}).catch(function(){})},1500)</script></body></html>

""".trimIndent()

    private fun indexPage(host: String?, dev: Devices.Device): String {
        val lang = pageLang()
        val items = Compressor.viewAll(dev)
        // the HTTPS twin of this page (see TlsCert), for the IP the iPhone reached us on; a
        // separate site, so it gets its own one-time ticket for this device
        val ip = host?.substringBefore(':')?.takeIf { it.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) }
        val tlsBase = if (ip != null && ShareState.tlsPort > 0 && tls == null) "https://${TlsCert.hostFor(ip)}:${ShareState.tlsPort}/${ShareState.token}/" else ""
        val tlsUrl = if (tlsBase.isNotEmpty()) tlsBase + "?k=" + Devices.handoff(dev) else ""
        val cards = StringBuilder()
        var mediaIdx = 0
        for (it in items) {
            // a DNG still being converted is already listed under its JPEG name
            val converting = RawConverter.isConverting(it.id)
            val n = esc(if (converting) it.name.replace(Regex("\\.dng$", RegexOption.IGNORE_CASE), "") + ".jpg" else it.name)
            val href = "f/${it.id}/${encode(it.name)}"
            val isVideo = it.mime.startsWith("video/")
            val isMedia = isVideo || it.mime.startsWith("image/")
            val kind = when { isVideo -> "v"; isMedia -> "p"; else -> "f" }
            // too big for a phone browser to show: the viewer gets a screen-sized copy
            val px = if (kind == "p" && !converting) Previews.pixels(ctx, it.uri).coerceAtLeast(0) else 0L
            val big = kind == "p" && (converting || px > Previews.MAX_FULL_PIXELS)
            val tv = if (converting) "?v=0" else "?v=1"
            val loadAttr = if (mediaIdx < 6) "fetchpriority=\"high\"" else "loading=\"lazy\""
            val thumb = if (isMedia) "<img src=\"t/${it.id}$tv\" alt=\"\" $loadAttr decoding=\"async\" onload=\"this.classList.add('ok')\" onerror=\"if(window.tErr)tErr(this)\">" else ""
            // photos and videos open the swipe viewer; other files download to Files
            val open = if (isMedia) "onclick=\"return of(${mediaIdx})\"" else ""
            // tapping a photo/video thumbnail opens the viewer, so only other files get a button
            val act = if (isMedia) ""
            else "<div class=\"act\"><a class=\"btn soft\" href=\"$href?dl=1\" download=\"$n\">${w("Save")}</a></div>"
            val vTag = if (isVideo) ThumbStore.videoTag(it.uri) else ""
            val durMs = if (isVideo) ThumbStore.durationMs(it.uri) else -1L
            val durTxt = if (durMs >= 0) " " + fmtDur(durMs) else ""
            val badge = if (isVideo) "<span class=\"badge\">▶$durTxt${if (vTag.isNotEmpty()) " $vTag" else ""}</span>" else ""
            cards.append(
                """
                <div class="card glass" data-id="${it.id}" data-kind="$kind" data-src="$href" data-n="$n" data-s="${if (converting) "" else fmtSize(it.size)}" data-b="${it.size}" data-c="${if (it.compressed) 1 else 0}" data-cc="${if (Compressor.canCompressAny(it) || it.compressed) 1 else 0}" data-big="${if (big) 1 else 0}" data-px="$px" data-vt="$vTag" data-dur="$durMs">
                  <a class="thumb" href="$href" $open>$thumb<span class="ph">${if (isVideo) "▶" else ext(it.name)}</span>$badge<span class="lk">$HEART</span></a>
                  <div class="meta"><div class="name">$n</div><div class="sub">${if (converting) "RAW → JPEG" else fmtSize(it.size)}</div></div>
                  $act
                </div>
                """.trimIndent()
            )
            if (isMedia) mediaIdx++
        }
        val count = items.size
        val hint = if (mediaIdx > 0) "<p class=\"hint\">${w("Tap a photo to open it and mark it ♥")}</p>" else ""
        val list = if (items.isEmpty() && ShareState.texts.isEmpty())
            "<p class=\"empty\">${w("Nothing is being sent from the Android phone right now. You can still send files to it below.")}</p>"
        else if (items.isEmpty()) ""
        else
            """
            <div class="row"><h2 id="cnt">${esc(countLabel(lang, items))}</h2><span class="rowb"><button id="flk" class="lnk" onclick="togLiked()" aria-label="${w("Filter liked")}">♡</button><button id="sall" class="lnk" onclick="selAll()" hidden>${w("All")}</button><button id="selb" class="lnk" onclick="selMode()">${w("Select")}</button></span></div>
            <div id="flt" class="flt"><button class="chip on" data-f="all" onclick="setFlt('all')">${w("All")}</button><button class="chip" data-f="p" onclick="setFlt('p')">${w("Photos")}</button><button class="chip" data-f="v" onclick="setFlt('v')">${w("Videos")}</button><button class="chip" data-f="f" onclick="setFlt('f')">${w("Files")}</button><button class="chip" data-f="l" onclick="setFlt('l')">♥ ${w("Liked")}</button><span id="sty" class="sty" hidden><button id="sphot" class="chip" onclick="selType('p')">${w("Photos")}</button><button id="svid" class="chip" onclick="selType('v')">${w("Videos")}</button></span></div>
            <div class="bulk"><button class="btn insec p-ios" onclick="zipAll()">${w("All to Files")}</button><button id="lb" class="btn soft insec p-ios" onclick="zipLiked()" disabled>${w("All ♥ to Files")}</button><button class="btn sec p-ios" onclick="toPhotos(C.filter(isMedia))">${w("All to Photos")}</button><button id="lp" class="btn soft sec p-ios" onclick="toPhotos(C.filter(function(c){return L[c.dataset.id]&&isMedia(c)}))" disabled>${w("All ♥ to Photos")}</button><button class="btn p-and" onclick="dlEach(C)">${w("Save all")}</button><button id="la" class="btn soft p-and" onclick="dlEach(C.filter(function(c){return L[c.dataset.id]}))" disabled>${w("Save ♥")}</button><button class="btn p-pc" onclick="zipAll()">${w("Download all (ZIP)")}</button><button id="lz" class="btn soft p-pc" onclick="zipLiked()" disabled>${w("Download ♥")}</button></div>
            $hint
            <div class="grid">$cards</div>
            <details class="tip"><summary>${w("How to save")}</summary><p>${w("<b>Photos and videos:</b> tap one and swipe up or down. ♥ marks it, so you can save just the marked ones.")}<br>
            ${w("<b>Big photos:</b> in the viewer, Compress makes a smaller copy (same size in pixels) before you save it; Original brings the full file back.")}<br>
            <span class="sec p-ios">${w("<b>To Photos:</b> “All to Photos”, or Select → “To Photos”, then Save → <i>Save Images</i>. One photo: touch and hold it → <i>Save to Photos</i>.")}</span>
            <span class="p-and">${w("<b>Saving:</b> “Save all” puts every file in this phone's Downloads, and photos and videos also show up in the gallery. Chrome may ask once to allow several downloads.")}</span>
            <span class="p-pc">${w("<b>Saving:</b> “Download all” gets everything as one ZIP file. To send files to the phone, drop them into the Send to Android box below.")}</span>
            <span class="insec p-ios">${w("<b>To Photos:</b> touch and hold a photo → <i>Save to Photos</i>.")}<br>
            ${w("<b>Everything to Photos at once:</b> “All to Files” downloads one archive. Open it in Files, then in the folder Select → Select All → Share → <i>Save</i>.")}</span></p></details>
            """.trimIndent()
        val feed = if (items.isEmpty()) "" else feedHtml()
        val wTexts = dev.webTexts.toList()
        val wtxHtml = buildString {
            append("<div id=\"wtxts\" class=\"wtxts\"").append(if (wTexts.isEmpty()) " hidden" else "").append(">")
            append("<div class=\"wtxh\">").append(w("Sent from this device")).append("</div>")
            for (wt in wTexts) {
                append("<div class=\"wtx\" data-wid=\"${wt.id}\"><span>").append(esc(wt.text)).append("</span>")
                    .append("<button class=\"lnk\" onclick=\"delWt(this,'${wt.id}')\" aria-label=\"${w("Delete")}\">✕</button></div>")
            }
            append("</div>")
        }
        return """
<!doctype html><html lang="$lang"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover">
<meta name="color-scheme" content="light dark">
<meta name="theme-color" content="#F0E2C8" media="(prefers-color-scheme: light)"><meta name="theme-color" content="#1A120A" media="(prefers-color-scheme: dark)">
<title>AstraDrop</title>
<style>$CSS</style><style>body:not(.and) .p-and,body:not(.pc) .p-pc,body:not(.and):not(.pc) .p-dev,body.and .p-ios,body.pc .p-ios{display:none!important}</style></head><body>
<script>(function(){try{var u=navigator.userAgent||'',t=navigator.maxTouchPoints||0,p='';if(/Android/i.test(u))p='and';else if(!/iPhone|iPad|iPod/.test(u)&&!(/Macintosh/.test(u)&&t>1)&&!/Mobile/.test(u))p='pc';if(p)document.body.classList.add(p)}catch(e){}})()</script>
<script>try{if(window.isSecureContext&&navigator.canShare&&navigator.canShare({files:[new File(['x'],'a.jpg',{type:'image/jpeg'})]}))document.body.classList.add('secure')}catch(e){}</script>
<div class="wrap">
${top(true)}
${textsHtml()}
$list
<div id="upbox" class="up glass"><h2>${w("Send to Android")}</h2>
<label class="drop" for="f"><span class="plus">$PLUS</span><span><b>${w("Choose files")}</b><span class="sub">${w("Drop files or folders here, or choose from your device.")}</span></span></label>
<input id="f" type="file" multiple onchange="up(this.files)">
<div class="bar" id="bar"><div id="fill"></div></div><div class="uprow"><span id="ustat"></span><button id="ucan" class="lnk" onclick="upCancel()" hidden>${w("Cancel")}</button><button id="uret" class="lnk" onclick="upRetry()" hidden>${w("Retry failed")}</button></div>
<div class="txrow"><textarea id="tx" rows="1" placeholder="${w("Text or a link")}" oninput="this.style.height='auto';this.style.height=Math.min(this.scrollHeight,160)+'px'"></textarea>
<button class="send" id="txb" onclick="sendTx()" aria-label="${w("Send text")}">$ARROW</button></div><span id="txs"></span>
$wtxHtml
</div>
${pairBanner(host, dev)}
</div>
<script>${jsDict(lang)}</script>
$feed
<script>
(function(){try{var q='w='+screen.width+'&h='+screen.height+'&r='+(window.devicePixelRatio||1)+'&t='+(navigator.maxTouchPoints>1?1:0);function go(m){fetch('hi?'+q+(m?'&m='+encodeURIComponent(m):''),{cache:'no-store'}).catch(function(){})}var u=navigator.userAgentData;if(u&&u.getHighEntropyValues)u.getHighEntropyValues(['model']).then(function(v){go(v.model)},function(){go()});else go()}catch(e){}})();
var IDS='${listSignature(dev)}',stale=false,TLS='$tlsUrl',TLSB='$tlsBase';
// Preserve ♥ likes across HTTP->HTTPS redirect and New link
(function(){var m=location.hash.match(/likes=([^&]+)/);if(m){try{var k='ad-likes',cur=JSON.parse(localStorage.getItem(k)||'{}');
decodeURIComponent(m[1]).split(',').forEach(function(id){if(id)cur[id]=1});localStorage.setItem(k,JSON.stringify(cur));
if(typeof L!='undefined'){L=cur;if(typeof paint=='function')paint()}
history.replaceState(null,'',location.pathname+location.search)}catch(e){}}})();
// Over HTTPS, Safari can save many photos to Photos at once. The HTTPS address needs
// internet to look up its name, so switch only when it actually answers.
if(TLS&&location.protocol=='http:'){var ac=new AbortController();setTimeout(function(){ac.abort()},3000);
fetch(TLSB+'ids',{mode:'no-cors',cache:'no-store',signal:ac.signal}).then(function(){
var lk=Object.keys(typeof L!='undefined'?L:{}).filter(function(k){return L[k]});
location.replace(TLS+(lk.length?'#likes='+encodeURIComponent(lk.join(',')):''))}).catch(function(){})}
function typing(){var t=document.getElementById('tx');return !!t&&(!!t.value||document.activeElement==t)}
function dur(s){return s<60?tf('%1 s',s):tf('%1 min %2 s',Math.floor(s/60),s%60)}
function canReload(){var v=document.getElementById('fv');return !window.BUSY&&!window.UP_BUSY&&!window.SV&&!window.SEL&&(!v||v.hidden)&&!typing()}
function fresh(){if(!canReload()){stale=true;return}syncState()}
function syncGrid(d){var g=document.querySelector('.grid'),ng=d.querySelector('.grid');if(!g||!ng||typeof C=='undefined')return false;
g.innerHTML=ng.innerHTML;var nc=d.getElementById('cnt');if(nc){CNT=nc.textContent;E('cnt').textContent=CNT}
C=[].slice.call(document.querySelectorAll('.card[data-id]'));
M=C.filter(function(c){return c.dataset.kind!='f'}).map(function(c){return {id:c.dataset.id,k:c.dataset.kind,src:c.dataset.src,n:c.dataset.n,s:c.dataset.s,c:c.dataset.c=='1',cc:c.dataset.cc=='1',big:c.dataset.big=='1',vt:c.dataset.vt||''}});
built=false;paint();return true}
function syncState(){fetch('state',{cache:'no-store'}).then(function(r){if(r.status==403){location.reload();return null}return r.ok?r.json():null}).then(function(j){
if(!j)return;if(j.sig==IDS){stale=false;return}
var hadItems=!!document.querySelector('.grid'),tx=(j.texts||[]).length!=document.querySelectorAll('.txts .tx').length;
if(!hadItems||j.count==0||tx){location.reload();return}
fetch(location.pathname,{cache:'no-store'}).then(function(r){return r.text()}).then(function(h){var d=new DOMParser().parseFromString(h,'text/html');
if(syncGrid(d)){IDS=j.sig;stale=false}else location.reload()}).catch(function(){})}).catch(function(){})}
// a device removed on the Android phone (or a new link) gets 403: reload shows "tap again"
setInterval(function(){if(document.hidden)return;if(stale){if(canReload())syncState();return}
fetch('ids',{cache:'no-store'}).then(function(r){if(r.status==403){location.reload();return null}return r.ok?r.text():null})
.then(function(t){if(t!=null&&t!=IDS)fresh()}).catch(function(){})},2500);
function sendTx(){var t=document.getElementById('tx'),s=document.getElementById('txs'),b=document.getElementById('txb'),v=t.value.trim();if(!v)return;b.disabled=true;
fetch('x',{method:'POST',body:v,headers:{'Content-Type':'text/plain;charset=utf-8'}}).then(function(r){if(!r.ok)throw 0;return r.json()}).then(function(j){
t.value='';t.style.height='auto';t.blur();s.textContent=tf('Sent ✓');if(j&&j.id){addWt(j.id,j.text)}})
.catch(function(){s.textContent=tf('Couldn\'t send. Try again.')}).then(function(){b.disabled=false;setTimeout(function(){s.textContent=''},2500)})}
function addWt(id,txt){var w=document.getElementById('wtxts');if(!w)return;w.hidden=false;var d=document.createElement('div');d.className='wtx';d.dataset.wid=id;
var sp=document.createElement('span');sp.textContent=txt;var bt=document.createElement('button');bt.className='lnk';bt.textContent='✕';
bt.onclick=function(){delWt(bt,id)};d.appendChild(sp);d.appendChild(bt);w.insertBefore(d,w.children[1]||null)}
function delWt(b,id){fetch('xd/'+encodeURIComponent(id),{method:'POST'}).then(function(){var r=b.parentNode,w=r.parentNode;r.remove();
if(w&&w.querySelectorAll('.wtx').length==0)w.hidden=true}).catch(function(){})}
function cp(b){var t=b.parentNode.querySelector('textarea').value;function ok(){b.textContent=tf('Copied ✓');setTimeout(function(){b.textContent=tf('Copy')},1800)}
function fb(){var a=document.createElement('textarea');a.value=t;a.setAttribute('readonly','');a.style.position='fixed';a.style.opacity='0';document.body.appendChild(a);
a.select();a.setSelectionRange(0,t.length);try{if(document.execCommand('copy'))ok()}catch(e){}a.remove()}
if(navigator.clipboard&&window.isSecureContext)navigator.clipboard.writeText(t).then(ok,fb);else fb()}
var UP_STOP=false,UP_XHR=null,UP_SID=null,UP_FAIL=[],UP_IDS={};
function upCancel(){UP_STOP=true;if(UP_XHR)try{UP_XHR.abort()}catch(e){}if(UP_SID){fetch('up/cancel?id='+encodeURIComponent(UP_SID),{method:'POST'}).catch(function(){});for(var q in UP_IDS)if(UP_IDS[q]==UP_SID)delete UP_IDS[q]}}
function upRetry(){if(UP_FAIL.length)up(UP_FAIL.slice())}
/* a file's upload session is kept, so a retry or a locked iPhone carries on where it stopped */
function relSub(f){if(f&&f._rel)return f._rel;var w=(f&&f.webkitRelativePath)||'',i=w.lastIndexOf('/');return i>0?w.slice(0,i):''}
function upKey(f){var s=relSub(f);return (s?s+'/':'')+f.name+'|'+f.size+'|'+(f.lastModified||0)}
async function upInit(f,k){var s=relSub(f),q='up/init?n='+encodeURIComponent(f.name)+'&m='+encodeURIComponent(f.type||'')+'&s='+f.size+(s?'&p='+encodeURIComponent(s):'')+(UP_IDS[k]?'&id='+encodeURIComponent(UP_IDS[k]):'');
var r=await fetch(q,{method:'POST'});if(!r.ok)throw 0;var j=await r.json();UP_SID=j.id;UP_IDS[k]=j.id;return j.offset||0}
/* page hidden (screen locked, Safari in the background): wait until it's back; else a short pause */
function upWaitBack(){return new Promise(function(r){if(!document.hidden){setTimeout(r,3000);return}
var h=function(){if(!document.hidden){document.removeEventListener('visibilitychange',h);setTimeout(r,800)}};document.addEventListener('visibilitychange',h)})}
async function sendChunked(f,onProg){var CHUNK=4*1024*1024,k=upKey(f),s=relSub(f),off=await upInit(f,k),fails=0,pauses=0;
while(off<f.size){if(UP_STOP)throw 'cancel';var end=Math.min(f.size,off+CHUNK),blob=f.slice(off,end);
try{var res=await new Promise(function(res,rej){var x=new XMLHttpRequest();UP_XHR=x;x.open('POST','up/chunk?id='+encodeURIComponent(UP_SID)+'&off='+off);
x.upload.onprogress=function(e){if(e.lengthComputable&&f.size>0)onProg((off+e.loaded)/f.size)};
x.onload=function(){UP_XHR=null;x.status==200?res(JSON.parse(x.responseText)):rej(x.status)};x.onerror=function(){UP_XHR=null;rej(0)};x.onabort=function(){UP_XHR=null;rej('cancel')};
x.send(blob)});off=res.offset;fails=0}
catch(err){if(err=='cancel'||UP_STOP)throw 'cancel';
if(++fails<3){await new Promise(function(r){setTimeout(r,800)});continue}
if(++pauses>40)throw err;
await upWaitBack();if(UP_STOP)throw 'cancel';
try{off=await upInit(f,k);fails=0}catch(e){}}}
await fetch('up/done?id='+encodeURIComponent(UP_SID)+(s?'&p='+encodeURIComponent(s):''),{method:'POST'}).then(function(r){if(!r.ok)throw 0});delete UP_IDS[k];UP_SID=null}
async function up(files){if(!files||!files.length||window.UP_BUSY)return;window.UP_BUSY=true;UP_STOP=false;UP_FAIL=[];
var bar=document.getElementById('bar'),fill=document.getElementById('fill'),st=document.getElementById('ustat'),can=document.getElementById('ucan'),ret=document.getElementById('uret');
bar.style.display='block';can.hidden=false;ret.hidden=true;
var ok=0,totalB=0,doneB=0,t0=Date.now();
for(var j=0;j<files.length;j++)totalB+=(files[j].size||0);
for(var i=0;i<files.length;i++){if(UP_STOP){UP_FAIL.push(files[i]);continue}var f=files[i],sub=relSub(f),disp=(sub?sub+'/':'')+f.name;
st.textContent=tf('Sending %1 of %2: %3',i+1,files.length,disp);fill.style.width=(totalB>0?(100*Math.min(1,doneB/totalB)):0)+'%';
try{await sendChunked(f,function(p){var cur=doneB+p*(f.size||0),frac=totalB>0?Math.min(1,cur/totalB):p,pct=Math.floor(frac*100),secs=(Date.now()-t0)/1000;
var eta=(secs>=0.8&&frac>=0.02&&frac<1&&totalB>0)?' · '+tf('about %1 left',dur(Math.round(secs*(1-frac)/frac))):'';
fill.style.width=(frac*100)+'%';st.textContent=tf('Sending %1 of %2: %3',i+1,files.length,disp)+' · '+pct+'%'+eta});ok++;doneB+=(f.size||0)}catch(e){UP_FAIL.push(f)}}
can.hidden=true;window.UP_BUSY=false;fill.style.width=UP_STOP?'0%':'100%';
if(UP_STOP){st.textContent=tf('Cancelled');ret.hidden=UP_FAIL.length==0}
else if(ok==files.length){st.textContent=pn(ok,'Sent %d file|Sent %d files')+' ✓';ret.hidden=true}
else{st.textContent=tf('Sent %1 of %2. Some failed: try again.',ok,files.length);ret.hidden=false}
document.getElementById('f').value=''}
(function(){var box=document.getElementById('upbox'),dragN=0;if(!box)return;
function hasF(e){return e.dataTransfer&&e.dataTransfer.types&&[].indexOf.call(e.dataTransfer.types,'Files')>=0}
function walkEnt(ent,pre,out){if(!ent)return Promise.resolve();
if(ent.isFile)return new Promise(function(r){ent.file(function(f){try{f._rel=pre}catch(e){}out.push(f);r()},function(){r()})});
if(ent.isDirectory){var sub=pre?pre+'/'+ent.name:ent.name,rd=ent.createReader();return new Promise(function(r){function step(){rd.readEntries(function(es){if(!es||!es.length){r();return}Promise.all([].map.call(es,function(c){return walkEnt(c,sub,out)})).then(step,step)},function(){r()})}step()})}
return Promise.resolve()}
document.addEventListener('dragover',function(e){if(!box.contains(e.target)&&hasF(e)){e.preventDefault();e.dataTransfer.dropEffect='none'}});
document.addEventListener('drop',function(e){if(!box.contains(e.target)&&hasF(e)){e.preventDefault();dragN=0;box.classList.remove('drag')}});
box.addEventListener('dragenter',function(e){if(hasF(e)){dragN++;box.classList.add('drag')}});
box.addEventListener('dragleave',function(e){if(!box.contains(e.relatedTarget)){dragN=0;box.classList.remove('drag')}else{dragN=Math.max(0,dragN-1);if(!dragN)box.classList.remove('drag')}});
box.addEventListener('dragover',function(e){if(hasF(e)){e.preventDefault();e.dataTransfer.dropEffect='copy'}});
box.addEventListener('drop',function(e){dragN=0;box.classList.remove('drag');var dt=e.dataTransfer;if(!dt)return;
var ents=dt.items?[].map.call(dt.items,function(it){return it.webkitGetAsEntry?it.webkitGetAsEntry():null}).filter(Boolean):[];
var fb=[].slice.call(dt.files||[]);
if(!ents.length&&!fb.length)return;
e.preventDefault();e.stopPropagation();
if(ents.length){var out=[],hadDir=ents.some(function(x){return x.isDirectory});
Promise.all(ents.map(function(en){return walkEnt(en,'',out)})).then(function(){
if(out.length)up(out);else if(hadDir){var st=document.getElementById('ustat');if(st)st.textContent=tf('No files found in folder')}})}
else{up(fb)}});
document.addEventListener('paste',function(e){if(!e.clipboardData)return;var fl=e.clipboardData.files;if(fl&&fl.length){e.preventDefault();up(fl);return}
if(!typing()){var t=e.clipboardData.getData('text');if(t){var b=document.getElementById('tx');if(b){b.value=t;b.dispatchEvent(new Event('input'));b.focus()}}}})})();
</script></body></html>
""".trimIndent()
    }

    /**
     * What an open page compares to notice it's out of date: the shared ids, with
     * "~" on DNGs still being converted (so the page refreshes when one finishes).
     * Compressing doesn't change it; the page updates itself for that.
     */
    private fun listSignature(dev: Devices.Device) =
        Compressor.viewAll(dev).joinToString(",") {
            it.id + ":" + it.size + (if (it.compressed) "c" else "") +
                (if (it.mime.startsWith("video/") && ThumbStore.durationMs(it.uri) >= 0) "d" else "") +
                if (RawConverter.isConverting(it.id)) "~" else ""
        } +
            ShareState.texts.joinToString("") { "," + it.id }

    private fun fmtDur(ms: Long): String {
        val s = (ms + 500) / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun countLabel(lang: String, items: List<SharedItem>): String =
        I18n.pluralIn(lang, items.size, "%d file", "%d files") + " · " + fmtSize(items.sumOf { it.size })

    /** GET /state: everything an open page needs to refresh itself without reloading. */
    private fun stateJson(dev: Devices.Device): String {
        val lang = pageLang()
        val items = Compressor.viewAll(dev)
        val sb = StringBuilder("{")
        sb.append("\"sig\":").append(jsonStr(listSignature(dev)))
        sb.append(",\"count\":").append(items.size)
        sb.append(",\"totalBytes\":").append(items.sumOf { it.size })
        sb.append(",\"countLabel\":").append(jsonStr(countLabel(lang, items)))
        sb.append(",\"items\":[")
        items.forEachIndexed { i, it ->
            if (i > 0) sb.append(',')
            val conv = RawConverter.isConverting(it.id)
            val isVideo = it.mime.startsWith("video/")
            val kind = when { isVideo -> "v"; it.mime.startsWith("image/") -> "p"; else -> "f" }
            sb.append(jsonObj(
                "id" to it.id, "kind" to kind, "href" to "f/${it.id}/${encode(it.name)}", "n" to it.name,
                "s" to (if (conv) "" else fmtSize(it.size)), "b" to it.size, "c" to (if (it.compressed) 1 else 0),
                "cc" to (if (Compressor.canCompressAny(it) || it.compressed) 1 else 0),
                "vt" to (if (isVideo) ThumbStore.videoTag(it.uri) else ""),
                "dur" to (if (isVideo) ThumbStore.durationMs(it.uri) else -1L),
                "conv" to (if (conv) 1 else 0), "ext" to ext(it.name),
            ))
        }
        sb.append("],\"texts\":[")
        ShareState.texts.toList().forEachIndexed { i, t ->
            if (i > 0) sb.append(',')
            sb.append(jsonObj("id" to t.id, "text" to t.text))
        }
        return sb.append("]}").toString()
    }

    /**
     * On an iPhone (iOS 16.4+, where Home Screen web apps get push) that isn't paired yet: offer
     * "send without a tap" (see [PushPeers]). The version check is on the page, it knows best.
     */
    /** Devices whose browser can take Web Push from here: an iPhone's Home Screen app, or a computer's browser. */
    private val PAIRABLE = setOf("iPhone", "iPad", "Mac", "Windows PC", "Linux PC", "Chromebook")

    private fun pairBanner(host: String?, dev: Devices.Device): String = runCatching { pairBannerHtml(host, dev) }.getOrDefault("")

    private fun pairBannerHtml(host: String?, dev: Devices.Device): String {
        if (dev.kind !in PAIRABLE || host.isNullOrBlank() || PushPeers.isPaired(ctx, dev.id)) return ""
        val broken = PushPeers.isBroken(ctx, dev.id)
        val link = PushPeers.pairLink(ctx, dev, (if (tls != null) "https://" else "http://") + host, pageLang())
        val line = if (broken) w("Notifications from this phone stopped") else w("Get files without a tap next time")
        val act = if (broken) w("Reconnect") else w("Set up")
        // one quiet line under everything: it's an extra, not what the page is for
        return """<p id="pairb" class="pairl" hidden>${esc(line)} · <a href="${esc(link)}" target="_blank" rel="noopener">${esc(act)}</a></p>
<style>.pairl{margin:18px 8px 4px;text-align:center;font-size:13px;line-height:1.5;color:var(--sub)}.pairl a{color:var(--link);font-weight:600;text-decoration:none}</style>
<script>(function(){try{if(navigator.standalone)return;var m=/iPhone OS (\d+)_(\d+)/.exec(navigator.userAgent);var ok=m?(+m[1]>16||(+m[1]==16&&+m[2]>=4)):(!/Android/.test(navigator.userAgent)&&'PushManager' in window&&'serviceWorker' in navigator);if(ok)document.getElementById('pairb').hidden=false}catch(e){}})()</script>"""
    }

    /** Where the Home Screen web app lands after pairing ([name] = the iPhone, null = code expired). */
    private fun pairedPage(peer: PushPeers.Peer?, host: String?): String {
        val name = peer?.name
        // the way back to the web app carries what it needs to reconnect or open this page by itself,
        // in the #fragment (never sent to GitHub): this iPhone's id here, its secret, this phone's HTTPS address
        val ip = host?.substringBefore(':')?.takeIf { it.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")) }
        val base = when {
            tls != null && host != null -> "https://$host"
            ip != null && ShareState.tlsPort > 0 -> "https://${TlsCert.hostFor(ip)}:${ShareState.tlsPort}"
            else -> ""
        }
        val back = if (peer != null) "#i=${peer.id}&s=${peer.secret}" + (if (base.isNotEmpty()) "&b=" + java.net.URLEncoder.encode(base, "UTF-8") else "") else ""
        val (head, sub) = if (name != null) w("All set") to esc(w("%s will get a notification when this phone sends it files.").replace("%s", name))
        else w("This setup link has expired") to w("Open the AstraDrop page from the Android phone again and tap Set up.")
        return """
<!doctype html><html lang="${pageLang()}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark"><title>AstraDrop</title><style>$CSS</style></head>
<body><div class="wrap">${top(false)}<div class="up glass"><h2 class="msg">$head</h2><p class="sub">$sub</p>
<p><a class="btn" href="${WebPush.SITE}?paired=${if (name != null) 1 else 0}&l=${pageLang()}${esc(back)}">${w("Done")}</a></p></div></div></body></html>
""".trimIndent()
    }

    private fun expiredPage(): String = """
<!doctype html><html lang="${pageLang()}"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark"><title>AstraDrop</title><style>$CSS</style></head>
<body><div class="wrap">${top(false)}<div class="up glass"><h2 class="msg">${w("This link has expired")}</h2><p class="sub">${w("Tap the phone again (or scan its code) to get the new link.")}</p></div></div></body></html>
""".trimIndent()

    // ---------------------------------------------------------------- page language

    /** The language of the page being answered (set per request from the setting and the browser). */
    private val reqLang = ThreadLocal<String>()
    private fun pageLang(): String = reqLang.get() ?: I18n.webLang(null)
    private fun w(en: String) = I18n.tr(pageLang(), en)

    /**
     * Every text the page's scripts show, in the page's language, plus tf() (fills %1, %2...) and
     * pn() (plural forms "one|other", or "one|few|many" for Russian and Polish).
     */
    private fun jsDict(lang: String): String {
        val o = LinkedHashMap<String, Any?>(JS_KEYS.size)
        for (k in JS_KEYS) o[k] = I18n.tr(lang, k)
        val rule = when (lang) {
            "ru" -> "var m=n%10,h=n%100;i=m==1&&h!=11?0:(m>=2&&m<=4&&(h<12||h>14)?1:2)"
            "pl" -> "var m=n%10,h=n%100;i=n==1?0:(m>=2&&m<=4&&(h<12||h>14)?1:2)"
            "zh" -> "i=0"
            "fr", "pt" -> "i=n<2?0:1"
            else -> "i=n==1?0:1"
        }
        return "var T=${jsonObj(o)};function tf(k){var s=T[k]||k;for(var i=1;i<arguments.length;i++)s=s.split('%'+i).join(arguments[i]);return s}" +
            "function pn(n,k){var f=(T[k]||k).split('|'),i=0;$rule;return f[Math.min(i,f.length-1)].split('%d').join(n)}"
    }

    /**
     * Full-screen, TikTok-style viewer: swipe up/down between photos and videos
     * (CSS scroll-snap, so it moves with the finger natively), with a heart
     * above the Compress bar on the left. Hearts are kept in localStorage
     * per link and shown on the grid thumbnails.
     */
    private fun feedHtml() = """
<div id="fv" class="feed" hidden>
<div id="fs" class="fs"></div>
<button class="fx" onclick="cf()" aria-label="${w("Close")}">✕</button>
<div class="fc" id="fc"></div>
<div class="side">
<button id="bl" class="sb" onclick="tl()" aria-label="${w("Like")}">$HEART</button>
</div>
<div id="fp" class="fp" hidden></div>
<div class="fb"><span id="fsz"></span><button id="bc" class="cb" onclick="cmp()">${w("Compress")}</button><button id="br" class="cb rv" onclick="rev()" hidden>${w("Original")}</button><button class="cb p-dev" onclick="dlCur()">${w("Save")}</button></div>
<div id="ft" class="toast" hidden></div>
</div>
<div id="selbar" class="pill" hidden><button id="sl" class="cb lkb" onclick="selLike()">♥ ${w("Like")}</button><button id="sc" class="cb" onclick="selCompress()">${w("Compress")}</button><button id="sp" class="cb sec p-ios" onclick="selPhotos()">${w("To Photos")}</button><button id="sd" class="cb p-dev" onclick="selDl()">${w("Save")}</button></div>
<div id="svp" class="pill" hidden><span id="svt" class="pt"></span><button id="svb" class="cb" onclick="svGo()" disabled>${w("Save")}</button><button class="cb x" onclick="svStop()" aria-label="${w("Cancel")}">✕</button><div class="svprog"><div id="svfill"></div></div></div>
<div id="bp" class="pill txt" hidden></div>
<script>
var C=[].slice.call(document.querySelectorAll('.card[data-id]'));
var M=C.filter(function(c){return c.dataset.kind!='f'}).map(function(c){return {id:c.dataset.id,k:c.dataset.kind,src:c.dataset.src,n:c.dataset.n,s:c.dataset.s,c:c.dataset.c=='1',cc:c.dataset.cc=='1',big:c.dataset.big=='1',vt:c.dataset.vt||''}});
function vsrc(m){return m.big?'p/'+m.id:m.src}var bigHinted=false,vtHinted=false;
var TK='ad-likes',L={},cur=0,built=false,hinted=false,tt=0,raf=0,likedOnly=false;
try{L=JSON.parse(localStorage.getItem(TK)||'{}')}catch(e){L={}}
function E(id){return document.getElementById(id)}
function tErr(im){var n=(+im.dataset.rt||0)+1;if(n>3){im.remove();return}im.dataset.rt=n;
setTimeout(function(){if(!im.isConnected)return;var s=im.getAttribute('src')||'';s=s.replace(/[&?]r=\d+/,'');
im.src=s+(s.indexOf('?')>=0?'&':'?')+'r='+n},n==1?600:n==2?1500:3000)}
function tOk(){[].forEach.call(document.querySelectorAll('.thumb img'),function(im){if(im.complete){if(im.naturalWidth>0)im.classList.add('ok');else tErr(im)}})}
function saveL(){try{localStorage.setItem(TK,JSON.stringify(L))}catch(e){}}
function togLiked(){likedOnly=!likedOnly;document.body.classList.toggle('likedonly',likedOnly);var b=E('flk');if(b)b.textContent=likedOnly?'♥':'♡'}
var FLT='all';
function fltOk(c){return FLT=='all'||(FLT=='l'?!!L[c.dataset.id]:c.dataset.kind==FLT)}
function applyFlt(){var np=0,nv=0,nf=0,nl=0;C.forEach(function(c){var k=c.dataset.kind;if(k=='p')np++;else if(k=='v')nv++;else nf++;if(L[c.dataset.id])nl++});
if((FLT=='p'&&!np)||(FLT=='v'&&!nv)||(FLT=='f'&&!nf)||(FLT=='l'&&!nl))FLT='all';
C.forEach(function(c){c.classList.toggle('fhide',!fltOk(c))});
var m={p:np,v:nv,f:nf,l:nl},hasFlt=((np>0?1:0)+(nv>0?1:0)+(nf>0?1:0))>1||nl>0;
[].forEach.call(document.querySelectorAll('#flt .chip[data-f]'),function(b){var f=b.dataset.f;if(f!='all')b.hidden=!m[f];b.classList.toggle('on',f==FLT)});
var f=E('flt');if(f&&!SEL)f.hidden=!hasFlt}
function setFlt(k){FLT=k;applyFlt()}
function fmtBytes(b){return b<1024?b+' B':b<1048576?(b/1024).toFixed(0)+' KB':b<1073741824?(b/1048576).toFixed(b<1.05e7?1:0)+' MB':(b/1073741824).toFixed(2)+' GB'}
function paint(){tOk();applyFlt();var n=0;C.forEach(function(c){var on=!!L[c.dataset.id];c.classList.toggle('liked',on);if(on)n++});
var flk=E('flk');if(flk)flk.hidden=n==0&&!likedOnly;if(n==0&&likedOnly)togLiked();
var b=E('lb');if(b){b.disabled=n==0;b.textContent=tf('All ♥ to Files')+(n?' ('+n+')':'')}
var lm=C.filter(function(c){return L[c.dataset.id]&&c.dataset.kind!='f'}).length;
b=E('lp');if(b){b.disabled=lm==0;b.textContent=tf('All ♥ to Photos')+(lm?' ('+lm+')':'')}
b=E('la');if(b){b.disabled=n==0;b.textContent=tf('Save ♥')+(n?' ('+n+')':'')}
b=E('lz');if(b){b.disabled=n==0;b.textContent=tf('Download ♥')+(n?' ('+n+')':'')}}
var zS=1,zX=0,zY=0;
function resetZoom(){zS=1;zX=0;zY=0;var fs=E('fs');if(!fs)return;fs.style.overflowY='scroll';
[].forEach.call(fs.querySelectorAll('.sl img'),function(im){im.style.transform=''})}
function applyZoom(im){if(!im)return;im.style.transform=zS>1?('translate('+zX+'px,'+zY+'px) scale('+zS+')'):'';
E('fs').style.overflowY=zS>1?'hidden':'scroll'}
function bindZoom(fs){var d0=0,s0=1,px=0,py=0,x0=0,y0=0,lastTap=0,pan=false;
function dist(t){return Math.hypot(t[0].clientX-t[1].clientX,t[0].clientY-t[1].clientY)}
fs.addEventListener('touchstart',function(e){var sl=E('fs').children[cur],im=sl&&sl.firstChild;if(!im||im.tagName!='IMG')return;
if(e.touches.length==2){d0=dist(e.touches);s0=zS;pan=false;e.preventDefault()}
else if(e.touches.length==1){var now=Date.now();if(now-lastTap<280){lastTap=0;if(zS>1)resetZoom();else{zS=2.5;zX=0;zY=0;applyZoom(im)}e.preventDefault();return}
lastTap=now;if(zS>1){pan=true;px=e.touches[0].clientX;py=e.touches[0].clientY;x0=zX;y0=zY}}},{passive:false});
fs.addEventListener('touchmove',function(e){var sl=E('fs').children[cur],im=sl&&sl.firstChild;if(!im||im.tagName!='IMG')return;
if(e.touches.length==2&&d0>0){e.preventDefault();zS=Math.min(4,Math.max(1,s0*(dist(e.touches)/d0)));if(zS<=1.02){resetZoom();return}applyZoom(im)}
else if(e.touches.length==1&&pan&&zS>1){e.preventDefault();zX=x0+(e.touches[0].clientX-px);zY=y0+(e.touches[0].clientY-py);applyZoom(im)}},{passive:false});
fs.addEventListener('touchend',function(e){if(e.touches.length<2)d0=0;if(e.touches.length==0)pan=false;if(zS<=1.02)resetZoom()})}
function build(){E('fs').innerHTML=M.map(function(m,i){return '<div class="sl" data-i="'+i+'">'+(m.k=='v'
?'<video playsinline controls preload="none" data-src="'+m.src+'"></video>':'<img alt="" data-src="'+vsrc(m)+'">')+'</div>'}).join('');
E('fs').addEventListener('scroll',function(){if(raf)return;raf=requestAnimationFrame(function(){raf=0;
var fs=E('fs'),i=Math.round(fs.scrollTop/Math.max(1,fs.clientHeight));if(i!=cur)setCur(i)})},{passive:true});bindZoom(E('fs'));built=true}
function load(i){var ch=E('fs').children;for(var j=0;j<ch.length;j++){var el=ch[j].firstChild;if(!el)continue;
if(Math.abs(j-i)<=1){if(!el.getAttribute('src')&&el.dataset.src)el.src=el.dataset.src}
else if(el.getAttribute('src')&&!M[j].busy){el.removeAttribute('src');if(el.tagName=='VIDEO')el.load()}}}
function setCur(i){if(i<0||i>=M.length)return;if(i!=cur)resetZoom();cur=i;load(i);E('fc').textContent=(i+1)+' / '+M.length;var m=M[i];E('fsz').textContent=m.s||'—';
if(m.big&&!bigHinted&&E('ft').hidden){bigHinted=true;toast(tf('Big photo: you see a smaller copy here. Saving it from the list keeps the original.'))}
if(m.vt&&!vtHinted&&E('ft').hidden){vtHinted=true;toast(tf('HDR/AV1 video: if it does not play smoothly, download it to Files.'))}
E('fp').hidden=!m.busy;if(m.busy)E('fp').textContent=m.pt||tf('Preparing');
var bc=E('bc');bc.hidden=!m.cc;bc.disabled=m.c||!!m.busy;bc.textContent=m.busy?(m.rv?tf('Restoring'):tf('Compressing')):(m.c?tf('Compressed ✓'):tf('Compress'));
var br=E('br');br.hidden=!m.c||!!m.busy;
E('bl').classList.toggle('on',!!L[M[i].id]);
[].forEach.call(E('fs').querySelectorAll('video'),function(v){if(+v.parentNode.dataset.i!=i)v.pause()})}
function of(i){if(!M.length)return false;if(!built)build();E('fv').hidden=false;document.documentElement.classList.add('lock');
if(!hinted){hinted=true;toast(tf('Swipe up or down. To save a photo to Photos, touch and hold it.'))}
var fs=E('fs');fs.scrollTop=i*fs.clientHeight;setCur(i);return false}
function cf(){resetZoom();E('fv').hidden=true;document.documentElement.classList.remove('lock');if(typeof stale!='undefined'&&stale&&canReload())syncState();
[].forEach.call(E('fs').querySelectorAll('video'),function(v){v.pause()});paint()}
document.addEventListener('keydown',function(e){var fv=E('fv');if(!fv||fv.hidden)return;
if(e.key=='Escape')cf();
else if(e.key=='ArrowDown'||e.key=='ArrowRight'||e.key=='j'){e.preventDefault();E('fs').scrollBy({top:E('fs').clientHeight,behavior:'smooth'})}
else if(e.key=='ArrowUp'||e.key=='ArrowLeft'||e.key=='k'){e.preventDefault();E('fs').scrollBy({top:-E('fs').clientHeight,behavior:'smooth'})}
else if(e.key=='l'||e.key=='L')tl()});
function tl(){var id=M[cur].id;if(L[id])delete L[id];else L[id]=1;saveL();var b=E('bl');b.classList.toggle('on',!!L[id]);
b.classList.remove('pop');void b.offsetWidth;b.classList.add('pop');paint()}
function toast(t){var f=E('ft');f.textContent=t;f.hidden=false;clearTimeout(tt);tt=setTimeout(function(){f.hidden=true},3800)}
function cmp(){var i=cur,m=M[i];if(m.c||m.busy)return;m.busy=true;m.pt='';var sl=E('fs').children[i];sl.classList.add('blur');setCur(i);
var pt=setInterval(function(){fetch('cp/'+m.id).then(function(r){return r.json()}).then(function(j){if(!m.busy)return;
m.pt=j.wait?tf('Waiting'):(j.p<=0?'':Math.floor(j.p*100)+'%'+(j.eta!=null?' · '+tf('about %1 left',dur(j.eta)):''));
if(cur==i){E('fp').hidden=false;E('fp').textContent=m.pt||tf('Preparing')}}).catch(function(){})},700);
var old=m.s;function end(){clearInterval(pt);m.busy=false;m.pt='';sl.classList.remove('blur');if(cur==i)setCur(i)}
fetch('c/'+m.id,{method:'POST'}).then(function(r){return r.json()}).then(function(j){if(!j.ok)throw 0;
m.s=j.s;m.c=true;if(j.n)m.n=j.n;var card=C.filter(function(c){return c.dataset.id==m.id})[0];
if(card){card.dataset.s=j.s;if(j.b!=null)card.dataset.b=j.b;card.dataset.c='1';var sb=card.querySelector('.sub');if(sb)sb.textContent=j.s;var nm=card.querySelector('.name');if(nm&&j.n)nm.textContent=j.n}
var el=sl.firstChild;if(!el){end();return}if(m.k=='v'){el.src=m.src+'?v='+Date.now();el.load();if(old&&old!=j.s)toast(old+' → '+j.s);end();return}if(m.k!='p'){end();return}var im=new Image();im.onload=im.onerror=function(){el.src=im.src;end()};
im.src=vsrc(m)+'?v='+Date.now();if(old&&old!=j.s)toast(old+' → '+j.s)}).catch(function(){end();toast(tf('Couldn\'t compress.'))})}
function rev(){var i=cur,m=M[i];if(!m.c||m.busy)return;m.busy=true;m.rv=true;m.pt=tf('Bringing back the original');var sl=E('fs').children[i];sl.classList.add('blur');setCur(i);
function end(){m.busy=false;m.rv=false;m.pt='';sl.classList.remove('blur');if(cur==i)setCur(i)}
fetch('r/'+m.id,{method:'POST'}).then(function(r){return r.json()}).then(function(j){if(!j.ok)throw 0;
m.s=j.s;m.c=false;if(j.n)m.n=j.n;var card=C.filter(function(c){return c.dataset.id==m.id})[0];
if(card){card.dataset.s=j.s;if(j.b!=null)card.dataset.b=j.b;card.dataset.c='0';var sb=card.querySelector('.sub');if(sb)sb.textContent=j.s;var nm=card.querySelector('.name');if(nm&&j.n)nm.textContent=j.n}
toast(tf('Original: %1',j.s));var el=sl.firstChild;if(!el){end();return}if(m.k=='v'){el.src=m.src+'?v='+Date.now();el.load();end();return}if(m.k!='p'){end();return}var im=new Image();im.onload=im.onerror=function(){el.src=im.src;end()};
im.src=vsrc(m)+'?v='+Date.now()}).catch(function(){end();toast(tf('Couldn\'t bring back the original.'))})}
// ---- select mode: tap thumbnails to pick them, then like or compress them all
var SEL=null,CNT=E('cnt').textContent;
function picked(){return C.filter(function(c){return SEL&&SEL[c.dataset.id]})}
function canSq(c){return c.dataset.cc=='1'&&c.dataset.c!='1'&&!c.classList.contains('busy')}
function selMode(){if(window.BUSY)return;SEL=SEL?null:{};dOn=false;dArm=false;dA=-1;dBase=null;document.body.classList.toggle('selecting',!!SEL);selPaint();if(!SEL&&typeof stale!='undefined'&&stale&&canReload())syncState()}
function vis(){return C.filter(function(c){return !c.classList.contains('fhide')})}
function selAll(){var v=vis(),all=v.every(function(c){return SEL[c.dataset.id]});v.forEach(function(c){if(all)delete SEL[c.dataset.id];else SEL[c.dataset.id]=1});selPaint()}
function selType(k){var v=C.filter(function(c){return c.dataset.kind==k}),all=v.length>0&&v.every(function(c){return SEL[c.dataset.id]});v.forEach(function(c){if(all)delete SEL[c.dataset.id];else SEL[c.dataset.id]=1});selPaint()}
function selPaint(){var p=picked(),n=p.length;C.forEach(function(c){c.classList.toggle('picked',!!(SEL&&SEL[c.dataset.id]))});
E('selb').textContent=SEL?tf('Cancel'):tf('Select');E('sall').hidden=!SEL;E('sall').textContent=(vis().length>0&&vis().every(function(c){return SEL&&SEL[c.dataset.id]}))?tf('Select none'):tf('All');
var ps=C.filter(function(c){return c.dataset.kind=='p'}),vs=C.filter(function(c){return c.dataset.kind=='v'});
var sp=E('sphot'),sv=E('svid');
if(sp){sp.hidden=!ps.length||ps.length==C.length;sp.classList.toggle('on',!!SEL&&ps.length>0&&ps.every(function(c){return SEL[c.dataset.id]}))}
if(sv){sv.hidden=!vs.length||vs.length==C.length;sv.classList.toggle('on',!!SEL&&vs.length>0&&vs.every(function(c){return SEL[c.dataset.id]}))}
var sty=E('sty'),showSty=!!SEL&&((sp&&!sp.hidden)||(sv&&!sv.hidden));if(sty)sty.hidden=!showSty;
var f=E('flt');if(f){if(SEL)f.hidden=!showSty;else applyFlt()}
E('selbar').hidden=!SEL;document.body.classList.toggle('haspill',!!SEL||!!window.BUSY);
E('cnt').textContent=SEL?(n?tf('Selected: %1',n):tf('Choose files')):CNT;
var allL=n>0&&p.every(function(c){return L[c.dataset.id]});E('sl').disabled=!n;E('sl').textContent=allL?'♥ '+tf('Unlike'):'♥ '+tf('Like');
E('sc').disabled=!p.some(canSq);E('sp').disabled=!p.some(isMedia);var sd=E('sd');if(sd)sd.disabled=!n}
var dA=-1,dBase=null,dTarget=true,dOn=false,dArm=false,dTimer=0,dSX=0,dSY=0,dLX=0,dLY=0,dLast=-1,dScroll=0,dJust=false,dCorner=false,dMouse=false;
function cardAt(x,y){var el=document.elementFromPoint(x,y),c=el&&el.closest?el.closest('.card[data-id]'):null;
if(c&&!c.classList.contains('fhide'))return c;
var vc=vis(),best=null,bestD=1e9;
for(var i=0;i<vc.length;i++){var r=vc[i].getBoundingClientRect(),dx=x<r.left?r.left-x:(x>r.right?x-r.right:0),dy=y<r.top?r.top-y:(y>r.bottom?y-r.bottom:0),d=dx*dx+dy*dy;
if(dx<=14&&dy<=14&&d<bestD){bestD=d;best=vc[i]}}
return best}
function applyRange(curIdx){if(curIdx<0||dA<0||curIdx===dLast)return;dLast=curIdx;
var vc=vis(),lo=Math.min(dA,curIdx),hi=Math.max(dA,curIdx),next={};
if(dBase)for(var k in dBase)if(dBase[k])next[k]=1;
for(var i=lo;i<=hi;i++){var id=vc[i].dataset.id;if(dTarget)next[id]=1;else delete next[id]}
SEL=next;selPaint()}
function tickScroll(){dScroll=0;if(!dOn)return;
var topZ=76,botZ=window.innerHeight-96,spd=0;
if(dLY<topZ)spd=-Math.ceil((topZ-dLY)/8);else if(dLY>botZ)spd=Math.ceil((dLY-botZ)/8);
if(spd){window.scrollBy(0,Math.max(-14,Math.min(14,spd)));var c=cardAt(dLX,dLY);if(c){var idx=vis().indexOf(c);if(idx>=0)applyRange(idx)}}
if(dOn)dScroll=requestAnimationFrame(tickScroll)}
(function(){var g=document.querySelector('.grid');if(!g)return;
var lpT=0,lpX=0,lpY=0;
g.addEventListener('touchstart',function(e){if(SEL||window.BUSY||e.touches.length!=1)return;var t=e.touches[0],c=cardAt(t.clientX,t.clientY);if(!c)return;
lpX=t.clientX;lpY=t.clientY;clearTimeout(lpT);lpT=setTimeout(function(){lpT=0;selMode();if(!SEL)return;SEL[c.dataset.id]=1;selPaint();
dJust=true;setTimeout(function(){dJust=false},700)},450)},{passive:true});
g.addEventListener('touchmove',function(e){if(lpT&&Math.hypot(e.touches[0].clientX-lpX,e.touches[0].clientY-lpY)>8){clearTimeout(lpT);lpT=0}},{passive:true});
['touchend','touchcancel'].forEach(function(n){g.addEventListener(n,function(){if(lpT){clearTimeout(lpT);lpT=0}},{passive:true})});
g.addEventListener('contextmenu',function(e){if(e.target.closest('.thumb'))e.preventDefault()});
g.addEventListener('click',function(e){if(!SEL)return;var c=e.target.closest('.card');if(!c)return;
e.preventDefault();e.stopPropagation();if(dJust){dJust=false;return}
var id=c.dataset.id;if(SEL[id])delete SEL[id];else SEL[id]=1;selPaint()},true);
g.addEventListener('touchstart',function(e){if(!SEL||e.touches.length!=1)return;
var t=e.touches[0],c=cardAt(t.clientX,t.clientY);if(!c)return;
var vc=vis(),idx=vc.indexOf(c);if(idx<0)return;
var r=c.getBoundingClientRect();dCorner=(t.clientX-r.left<=42&&t.clientY-r.top<=42);
dA=idx;dSX=dLX=t.clientX;dSY=dLY=t.clientY;dOn=false;dArm=false;dLast=-1;
dBase=Object.assign({},SEL);dTarget=!SEL[c.dataset.id];
clearTimeout(dTimer);dTimer=setTimeout(function(){dArm=true},150)},{passive:true});
g.addEventListener('touchmove',function(e){if(!SEL||dA<0||e.touches.length!=1)return;
var t=e.touches[0];dLX=t.clientX;dLY=t.clientY;var dx=t.clientX-dSX,dy=t.clientY-dSY,dist=Math.hypot(dx,dy);
if(!dOn){
if((dCorner&&dist>6)||(dArm&&dist>5)||(Math.abs(dx)>10&&Math.abs(dx)>Math.abs(dy)*0.65)){
dOn=true;clearTimeout(dTimer);applyRange(dA);if(!dScroll)dScroll=requestAnimationFrame(tickScroll)}
else if(Math.abs(dy)>12){clearTimeout(dTimer);dA=-1;return}}
if(dOn){e.preventDefault();var c=cardAt(t.clientX,t.clientY);if(c){var idx=vis().indexOf(c);if(idx>=0)applyRange(idx)}}},{passive:false});
function endTouch(){clearTimeout(dTimer);if(dScroll){cancelAnimationFrame(dScroll);dScroll=0}
if(dOn){dJust=true;setTimeout(function(){dJust=false},80)}
dOn=false;dArm=false;dA=-1;dBase=null}
g.addEventListener('touchend',endTouch,{passive:true});g.addEventListener('touchcancel',endTouch,{passive:true});
g.addEventListener('mousedown',function(e){if(!SEL||e.button!==0)return;var c=cardAt(e.clientX,e.clientY);if(!c)return;
var vc=vis(),idx=vc.indexOf(c);if(idx<0)return;
dMouse=true;dA=idx;dSX=dLX=e.clientX;dSY=dLY=e.clientY;dOn=false;dLast=-1;
dBase=Object.assign({},SEL);dTarget=!SEL[c.dataset.id]});
window.addEventListener('mousemove',function(e){if(!dMouse||!SEL)return;dLX=e.clientX;dLY=e.clientY;
if(!dOn&&Math.hypot(e.clientX-dSX,e.clientY-dSY)>6){dOn=true;applyRange(dA);if(!dScroll)dScroll=requestAnimationFrame(tickScroll)}
if(dOn){var c=cardAt(e.clientX,e.clientY);if(c){var idx=vis().indexOf(c);if(idx>=0)applyRange(idx)}}});
window.addEventListener('mouseup',function(){if(!dMouse)return;dMouse=false;if(dScroll){cancelAnimationFrame(dScroll);dScroll=0}
if(dOn){dJust=true;setTimeout(function(){dJust=false},80)}dOn=false;dA=-1;dBase=null})})();
function selLike(){var p=picked();if(!p.length)return;var allL=p.every(function(c){return L[c.dataset.id]});
p.forEach(function(c){if(allL)delete L[c.dataset.id];else L[c.dataset.id]=1});saveL();paint();selMode()}
function selCompress(){var p=picked().filter(canSq);if(!p.length)return;selMode();batch(p)}
function cardDone(id,j){var m=M.filter(function(x){return x.id==id})[0];if(m){m.s=j.s;m.c=true;if(j.n)m.n=j.n}
var c=C.filter(function(x){return x.dataset.id==id})[0];if(!c)return;c.dataset.s=j.s;if(j.b!=null)c.dataset.b=j.b;c.dataset.c='1';
var sb=c.querySelector('.sub');if(sb)sb.textContent=j.s;var nm=c.querySelector('.name');if(nm&&j.n)nm.textContent=j.n}
// Compresses the cards one by one. Overall progress weighs each photo by its pixel count and uses the
// phone's live progress for the current one, so the percentage and time left are measured, not guessed.
async function batch(cards){window.BUSY=true;document.body.classList.add('haspill');
var w=cards.map(function(c){return +c.dataset.px||+c.dataset.b||1e7}),total=w.reduce(function(a,b){return a+b},0),done=0,t0=Date.now(),ok=0,bp=E('bp');
cards.forEach(function(c){c.classList.add('busy');var t=c.querySelector('.thumb');if(!t.querySelector('.tb')){var b=document.createElement('span');b.className='tb';b.innerHTML='<i></i>';t.appendChild(b)}});
function show(i,cur){var f=Math.min(1,(done+w[i]*Math.max(0,cur))/total),s=(Date.now()-t0)/1000;
bp.hidden=false;bp.textContent=tf('Compressing %1 of %2',i+1,cards.length)+' · '+Math.floor(f*100)+'%'+(f>=0.02?' · '+tf('about %1 left',dur(Math.round(s*(1-f)/f))):'')}
for(var i=0;i<cards.length;i++){var c=cards[i],id=c.dataset.id,bar=c.querySelector('.tb i');show(i,0);
var poll=setInterval((function(i,id,bar){return function(){fetch('cp/'+id).then(function(r){return r.json()}).then(function(j){
if(j.p>0){bar.style.width=(j.p*100)+'%';show(i,j.p)}}).catch(function(){})}})(i,id,bar),600);
try{var r=await fetch('c/'+id,{method:'POST'}),j=await r.json();if(j.ok){cardDone(id,j);ok++}}catch(e){}
clearInterval(poll);done+=w[i];c.classList.remove('busy');var tb=c.querySelector('.tb');if(tb)tb.remove()}
bp.textContent=ok==cards.length?pn(ok,'Done: %d item compressed|Done: %d items compressed'):tf('Compressed %1 of %2. The others couldn\'t be compressed.',ok,cards.length);
window.BUSY=false;setTimeout(function(){bp.hidden=true;document.body.classList.toggle('haspill',!!SEL);if(stale&&E('fv').hidden)syncState()},2600)}
// ---- straight to Photos (HTTPS only). Sharing needs the whole file in the page, so the download is
// folded into Blobs every 16 MB as it arrives (WebKit keeps Blob data outside the page process, so
// the page holds about one copy, not two). Files over the cap go to Files instead. Sharing itself
// copies the file again inside Safari (a 500 MB photo loaded fine and crashed on Save), so the cap
// starts at 300 MB and learns per iPhone: big batches that go through raise it toward 700 MB; a batch
// in progress is noted in sessionStorage, and if Safari's page process dies (out of memory) the
// reloaded page still finds the note and lowers the cap below it.
var SV=null,CAP_KEY='adCap',CAP_TOP=700*1024*1024,MAX_SHARE=300*1024*1024;
try{var cp=+localStorage.getItem(CAP_KEY);if(cp>0)MAX_SHARE=cp;
var tried=+sessionStorage.getItem('adTry');if(tried>0){sessionStorage.removeItem('adTry');
MAX_SHARE=Math.max(80*1024*1024,Math.min(MAX_SHARE,Math.floor(tried*0.7)));localStorage.setItem(CAP_KEY,MAX_SHARE);
setTimeout(function(){if(window.toast)toast(tf('Safari ran out of memory. Bigger files now go to Files.'))},800)}}catch(e){}
function svTry(n){try{if(n>0)sessionStorage.setItem('adTry',n);else sessionStorage.removeItem('adTry')}catch(e){}}
if(window.isSecureContext&&navigator.canShare&&navigator.canShare({files:[new File(['x'],'a.jpg',{type:'image/jpeg'})]}))document.body.classList.add('secure');
function isMedia(c){return c.dataset.kind!='f'}
function selPhotos(){var p=picked().filter(isMedia);if(!p.length)return;selMode();toPhotos(p)}
function dlBig(arr){if(arr.length==1)location.href=arr[0].dataset.src+'?dl=1';else location.href='z?ids='+arr.map(function(c){return c.dataset.id}).join(',')}
function toPhotos(cards){if(SV||window.BUSY||!cards.length)return;
var small=cards.filter(function(c){return (+c.dataset.b||0)<=MAX_SHARE}),big=cards.filter(function(c){return (+c.dataset.b||0)>MAX_SHARE});
if(!small.length){document.body.classList.add('haspill');E('svp').hidden=false;E('svb').hidden=true;E('svfill').style.width='0%';
E('svt').textContent=tf('Too big to save to Photos here: saving to Files instead.');dlBig(big);
setTimeout(function(){if(!SV){E('svp').hidden=true;document.body.classList.toggle('haspill',!!SEL||!!window.BUSY);if(typeof stale!='undefined'&&stale&&canReload())syncState()}},4500);return}
SV={cards:small,big:big,i:0,files:[],from:0,stop:false,phase:'share',ac:null};
document.body.classList.add('haspill');E('svp').hidden=false;E('svb').hidden=false;svLoad()}
async function svLoad(){var s=SV,n=s.cards.length,bytes=0,batchTotal=0,batchLoaded=0,t0=Date.now(),lastT=0;
for(var j=s.i,bt=0;j<n;j++){var bsz=+s.cards[j].dataset.b||0;if(j>s.i&&bt+bsz>MAX_SHARE)break;bt+=bsz;batchTotal=bt}
s.files=[];s.from=s.i;svTry(batchTotal);E('svb').hidden=true;E('svb').disabled=true;E('svb').textContent=tf('Save');E('svfill').style.width='0%';
function showLoad(idx,force){var now=Date.now();if(!force&&now-lastT<160)return;lastT=now;
var frac=batchTotal>0?Math.min(1,batchLoaded/batchTotal):0,pct=Math.floor(frac*100),secs=(now-t0)/1000;
var eta=(batchTotal>0&&secs>=0.8&&frac>=0.02&&frac<1)?' · '+dur(Math.round(secs*(1-frac)/frac)):'';
if(batchTotal>0)E('svfill').style.width=(frac*100)+'%';
E('svt').textContent=(idx+1)+'/'+n+(batchTotal>0?' · '+pct+'%'+eta:'')}
while(s.i<n&&!s.stop){var c=s.cards[s.i],sz=+c.dataset.b||0;if(s.files.length&&bytes+sz>MAX_SHARE)break;
showLoad(s.i,true);
try{s.ac=new AbortController();var resp=await fetch(c.dataset.src,{cache:'no-store',signal:s.ac.signal});
var b;
if(resp.body&&resp.body.getReader){var rdr=resp.body.getReader(),chunks=[],parts=[],pend=0;
while(true){var rd=await rdr.read();if(rd.done)break;chunks.push(rd.value);pend+=rd.value.byteLength;batchLoaded+=rd.value.byteLength;
if(pend>=16777216){parts.push(new Blob(chunks));chunks=[];pend=0}showLoad(s.i,false)}
if(chunks.length)parts.push(new Blob(chunks));chunks=null;
b=new Blob(parts,{type:resp.headers.get('content-type')||''});parts=null}
else{b=await resp.blob();batchLoaded+=b.size}
s.ac=null;
if(b.size>MAX_SHARE){s.big.push(c);s.i++;continue}
if(s.files.length&&bytes+b.size>MAX_SHARE)break;
s.files.push(new File([b],c.dataset.n,{type:b.type}));bytes+=b.size}catch(e){s.ac=null;b=null;if(s.stop)break;s.big.push(c)}
s.i++}
if(s.stop||SV!==s)return;E('svfill').style.width='0%';var k=s.files.length;
if(!k&&s.big.length){svTry(0);svBig(s);return}
E('svt').textContent=n>k?tf('%1–%2 of %3',s.from+1,s.i,n):'';
E('svb').textContent=tf('Save %1 to Photos',k);E('svb').hidden=false;E('svb').disabled=!k}
async function svGo(){var s=SV;if(!s)return;
if(s.phase=='big'){dlBig(s.big);svStop();return}
if(!s.files.length)return;
try{await navigator.share({files:s.files})}catch(e){svTry(0);if(e.name!='AbortError')E('svt').textContent=tf('Error: %1',e.message);return}
s.files=[];svTry(0);svGrow(bytesShared(s));
if(s.i<s.cards.length)svLoad();else if(s.big.length)svBig(s);
else{E('svt').textContent=tf('Done ✓');E('svb').hidden=true;setTimeout(function(){if(SV===s)svStop()},2200)}}
function svBig(s){s.phase='big';E('svfill').style.width='0%';
E('svt').textContent=tf('Too big to save to Photos here: saving to Files instead.');
E('svb').textContent=tf('Download large files (%1)',s.big.length);E('svb').hidden=false;E('svb').disabled=false;
setTimeout(function(){if(SV===s&&s.phase=='big')dlBig(s.big)},600)}
function bytesShared(s){var t=0;for(var j=s.from;j<s.i;j++)t+=+s.cards[j].dataset.b||0;return t}
// the cap learned after a crash creeps back up after big batches that went through fine
// (memory depends on the iPhone, open tabs and apps, so it shouldn't stay low forever)
function svGrow(n){try{if(MAX_SHARE<CAP_TOP&&n>=MAX_SHARE*0.6){MAX_SHARE=Math.min(CAP_TOP,Math.floor(MAX_SHARE*1.15));
localStorage.setItem(CAP_KEY,MAX_SHARE)}}catch(e){}}
function svStop(){svTry(0);if(SV){SV.stop=true;if(SV.ac)try{SV.ac.abort()}catch(e){}}SV=null;E('svfill').style.width='0%';E('svp').hidden=true;document.body.classList.toggle('haspill',!!SEL||!!window.BUSY);if(typeof stale!='undefined'&&stale&&canReload())syncState()}
function zipAll(){location.href='z'}
/* Android and computers: plain downloads (Android: one file each, so they land in Downloads and the gallery) */
function dl1(src){var a=document.createElement('a');a.href=src+'?dl=1';a.download='';document.body.appendChild(a);a.click();a.remove()}
async function dlEach(cards){for(var i=0;i<cards.length;i++){dl1(cards[i].dataset.src);if(i<cards.length-1)await new Promise(function(r){setTimeout(r,700)})}}
function selDl(){var p=picked();if(!p.length)return;selMode();if(document.body.classList.contains('pc')&&p.length>1)location.href='z?ids='+p.map(function(c){return c.dataset.id}).join(',');else dlEach(p)}
function dlCur(){var m=M[cur];if(m)dl1(m.src)}
function zipLiked(){var ids=C.filter(function(c){return L[c.dataset.id]}).map(function(c){return c.dataset.id});if(!ids.length)return;
if(ids.length==1){var c=C.filter(function(x){return x.dataset.id==ids[0]})[0];location.href=c.dataset.src+'?dl=1';return}
location.href='z?ids='+ids.join(',')}
paint();
</script>
""".trimIndent()

    // ---------------------------------------------------------------- helpers

    private fun jsonStr(s: String): String = buildString(s.length + 2) {
        append('"')
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            '<' -> append("\\u003c")
            else -> if (c.code < 0x20) append("\\u%04x".format(c.code)) else append(c)
        }
        append('"')
    }

    private fun jsonObj(vararg pairs: Pair<String, Any?>): String = jsonObj(pairs.toMap())

    private fun jsonObj(map: Map<String, Any?>): String = buildString {
        append('{')
        var first = true
        for ((k, v) in map) {
            if (v == null) continue
            if (!first) append(',')
            first = false
            append(jsonStr(k)).append(':')
            when (v) {
                is Boolean, is Number -> append(v.toString())
                else -> append(jsonStr(v.toString()))
            }
        }
        append('}')
    }

    private fun head(out: OutputStream, code: Int, headers: List<Pair<String, String>>) {
        val sb = StringBuilder("HTTP/1.1 $code ${reason(code)}\r\n")
        for ((k, v) in headers) sb.append(k).append(": ").append(v).append("\r\n")
        if (keepAlive.get() == true) {
            sb.append("Connection: keep-alive\r\nKeep-Alive: timeout=20\r\n\r\n")
        } else {
            sb.append("Connection: close\r\n\r\n")
        }
        out.write(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun sendText(out: OutputStream, code: Int, type: String, body: String, headOnly: Boolean = false) {
        val raw = body.toByteArray(Charsets.UTF_8)
        val gz = acceptGzip.get() == true && raw.size >= 512
        val bytes = if (gz) gzip(raw) else raw
        val h = mutableListOf("Content-Type" to type, "Content-Length" to bytes.size.toString(), "Cache-Control" to "no-store")
        if (gz) {
            h += "Content-Encoding" to "gzip"
            h += "Vary" to "Accept-Encoding"
        }
        head(out, code, h)
        if (!headOnly) out.write(bytes)
    }

    private fun gzip(raw: ByteArray): ByteArray {
        val bos = ByteArrayOutputStream(raw.size / 3)
        GZIPOutputStream(bos).use { it.write(raw) }
        return bos.toByteArray()
    }

    /** Copies [limit] bytes (or everything when limit < 0). Returns bytes copied. */
    private fun copy(input: InputStream, out: OutputStream, limit: Long, tr: Visits.Transfer? = null, onBytes: ((Long) -> Unit)? = null): Long {
        val buf = ByteArray(256 * 1024)
        var left = limit
        var total = 0L
        while (left != 0L) {
            if (tr?.cancelled == true) throw IOException("cancelled")
            val want = if (left < 0) buf.size else minOf(buf.size.toLong(), left).toInt()
            val n = input.read(buf, 0, want)
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
            tr?.let { Visits.progress(it, total) }
            onBytes?.invoke(total)
            if (left > 0) left -= n
        }
        return total
    }

    private fun readLine(input: InputStream): String? {
        val bos = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b < 0) return if (bos.size() == 0) null else bos.toString("ISO-8859-1")
            if (b == '\n'.code) break
            if (b != '\r'.code) bos.write(b)
            if (bos.size() > 16 * 1024) return null
        }
        return bos.toString("ISO-8859-1")
    }

    private fun isPreviewBot(ua: String?): Boolean {
        val u = ua?.lowercase() ?: return false
        return listOf("whatsapp", "telegrambot", "facebookexternalhit", "twitterbot", "discordbot", "slackbot", "linkedinbot", "skypeuripreview").any { it in u }
    }

    /** The value of cookie [name] in a Cookie header. */
    private fun cookie(header: String?, name: String): String? =
        header?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("$name=") }?.substringAfter('=')

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.isNotEmpty() }.associate {
            decode(it.substringBefore('=')) to decode(it.substringAfter('=', ""))
        }

    private fun decode(s: String): String = try { URLDecoder.decode(s, "UTF-8") } catch (_: Exception) { s }
    private fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun ext(name: String) = esc(name.substringAfterLast('.', "file").take(5))

    private fun fmtSize(b: Long): String = when {
        b < 0 -> ""
        b < 1000 -> "$b " + w("B")
        b < 1_000_000 -> String.format(loc(), "%.0f ", b / 1000.0) + w("KB")
        b < 1_000_000_000L -> String.format(loc(), "%.1f ", b / 1e6) + w("MB")
        else -> String.format(loc(), "%.2f ", b / 1e9) + w("GB")
    }

    private fun loc(): Locale = Locale.forLanguageTag(pageLang())

    private fun reason(code: Int) = when (code) {
        100 -> "Continue"; 200 -> "OK"; 206 -> "Partial Content"; 302 -> "Found"; 304 -> "Not Modified"
        400 -> "Bad Request"; 403 -> "Forbidden"; 404 -> "Not Found"; 409 -> "Conflict"; 411 -> "Length Required"
        413 -> "Payload Too Large"; 416 -> "Range Not Satisfiable"; 429 -> "Too Many Requests"
        500 -> "Internal Server Error"; 507 -> "Insufficient Storage"
        else -> "Error"
    }

    companion object {
        private const val MAX_REQUESTS_PER_CONNECTION = 200
        /** Holds this browser's device secret (see [Devices]). */
        private const val COOKIE = "ad"

        fun ruPlural(n: Int, one: String, few: String, many: String): String {
            val m = n % 10
            val h = n % 100
            return when {
                m == 1 && h != 11 -> one
                m in 2..4 && h !in 12..14 -> few
                else -> many
            }
        }

        /** The heart used both in the viewer and on liked thumbnails. */
        private const val HEART = """<svg viewBox="0 0 24 24"><path d="M12 20.5s-7.4-4.5-9.4-9C1.2 8.4 3.1 4.8 6.7 4.8c2.1 0 3.5 1.1 5.3 3.1 1.8-2 3.2-3.1 5.3-3.1 3.6 0 5.5 3.6 4.1 6.7-2 4.5-9.4 9-9.4 9z" fill="none" stroke="currentColor" stroke-width="2" stroke-linejoin="round"/></svg>"""

        /** The app icon, drawn small: a gold cube glowing inside two open rings on obsidian. */
        /** The app icon, served small by [serveIcon]. */
        private const val MARK = """<img class="mark" src="/icon.png?v=2" alt="">"""
        @Volatile private var iconPng: ByteArray? = null

        /** The page's mark: the app icon's middle (cube and rings), 120 px. */
        fun iconBytes(ctx: Context): ByteArray? = iconPng ?: try {
            val src = BitmapFactory.decodeResource(ctx.resources, R.drawable.ic_launcher_art)
            // the art has a wide black margin: keep the middle (cube and rings) so it reads at this size
            val m = (src.width * 0.17f).toInt()
            val mid = Bitmap.createBitmap(src, m, m, src.width - 2 * m, src.height - 2 * m)
            val small = Bitmap.createScaledBitmap(mid, 120, 120, true)
            ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray().also { iconPng = it }
        } catch (_: Exception) { null }

        /** A one-card page in the sharing page's look (header with the mark, glass card). */
        fun simplePage(lang: String, inner: String, css: String = "", script: String = "") = """<!doctype html><html lang="$lang"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="color-scheme" content="light dark"><title>AstraDrop</title><style>$CSS$css</style></head>
<body><div class="wrap"><header class="top">$MARK<h1>AstraDrop</h1></header><div class="up glass">$inner</div></div>$script</body></html>"""
        private const val PLUS = """<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 5v14M5 12h14" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round"/></svg>"""
        private const val ARROW = """<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 19V6M6 11.5L12 5.5l6 6" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"/></svg>"""

        /** Every text the page's scripts show (see jsDict); the page sends their translations along. */
        private val JS_KEYS = listOf(
            "All ♥ to Files", "All ♥ to Photos", "Save ♥", "Download ♥", "Big photo: you see a smaller copy here. Saving it from the list keeps the original.",
            "Preparing", "Restoring", "Compressing", "Compressed ✓", "Compress",
            "Swipe up or down. To save a photo to Photos, touch and hold it.", 
            "%1 s", "%1 min %2 s", "Waiting", "about %1 left",
            "Couldn't compress.", "Bringing back the original", "Original: %1", "Couldn't bring back the original.",
            "Cancel", "Select", "Select none", "All", "Selected: %1", "Choose files", "Unlike", "Like",
            "Compressing %1 of %2", "Done: %d item compressed|Done: %d items compressed", "Photos", "Videos", "Files", "Liked",
            "Compressed %1 of %2. The others couldn't be compressed.", "Save", "%1–%2 of %3",
            "Save %1 to Photos", "Error: %1", "Done ✓", "Sending %1 of %2: %3", "Sent %d file|Sent %d files",
            "Sent %1 of %2. Some failed: try again.",
            "Sent ✓", "Couldn't send. Try again.", "Copied ✓", "Copy",
            "Cancelled", "No files found in folder", "HDR/AV1 video: if it does not play smoothly, download it to Files.",
            "Too big to save to Photos here: saving to Files instead.", "Download large files (%1)",
            "Safari ran out of memory. Bigger files now go to Files.",
        )

        /** Normalizes a relative subfolder path sent from the web uploader, stripping traversal segments. */
        internal fun cleanFolder(rawPath: String?): String {
            if (rawPath.isNullOrBlank()) return ""
            return rawPath.replace('\\', '/')
                .split('/')
                .asSequence()
                .map { it.replace(Regex("[\\x00-\\x1f:*?\"<>|]"), "_").trim() }
                .filter { it.isNotEmpty() && it != "." && it != ".." }
                .take(8)
                .joinToString("/")
                .take(180)
        }

        /**
         * Same AstraDrop look as the app: dark obsidian + champagne gold / light porcelain + ink,
         * over soft gold glows (no wallpaper: it looked blurry). Cards and panes are frosted glass.
         */
        private val CSS = """
:root{--base:#F6F2EC;--g1:#F0D3A2;--g2:#E9DCC8;--g3:#F3D6AA;
--glass:rgba(255,255,255,.46);--sheen:rgba(255,255,255,.64);--edge:rgba(255,255,255,.84);
--rim-hi:rgba(255,255,255,.92);--rim-lo:rgba(255,255,255,.45);--shadow:rgba(40,30,20,.07);--tile:rgba(255,255,255,.5);
--fg:#18171C;--sub:#5F5A55;--link:#A86210;
--pbg:linear-gradient(180deg,#2C2620,#14110D);--pfg:#FFE2A8;--pedge:rgba(255,255,255,.16);
--pshadow:inset 0 1px 0 rgba(255,255,255,.22),0 4px 14px rgba(30,24,18,.22);
--sbg:linear-gradient(180deg,rgba(255,255,255,.7),rgba(255,255,255,.48));--sfg:#A86210;--sedge:rgba(255,255,255,.88);
--pglass:linear-gradient(180deg,rgba(255,255,255,.82),rgba(246,242,236,.68));--pglass-edge:rgba(255,255,255,.88);--pglass-fg:#18171C;
--bar:linear-gradient(90deg,#A86210,#D98A2B);--sel:#A86210}
@media (prefers-color-scheme:dark){:root{--base:#040302;--g1:#3A230C;--g2:#1C140B;--g3:#2E1B08;
--glass:rgba(21,22,28,.48);--sheen:rgba(255,255,255,.09);--edge:rgba(255,255,255,.14);
--rim-hi:rgba(255,255,255,.22);--rim-lo:rgba(255,255,255,.07);--shadow:rgba(0,0,0,.34);--tile:rgba(255,255,255,.06);
--fg:#F5F1EA;--sub:#BCB3A6;--link:#FFB645;
--pbg:linear-gradient(180deg,#FFDF9E,#E08C24);--pfg:#1E1002;--pedge:rgba(255,228,154,.82);
--pshadow:0 0 18px rgba(255,158,26,.36),inset 0 1px 0 rgba(255,255,255,.55);
--sbg:linear-gradient(180deg,rgba(255,255,255,.12),rgba(21,22,28,.54));--sfg:#FFB645;--sedge:rgba(255,255,255,.18);
--pglass:linear-gradient(180deg,rgba(32,30,28,.72),rgba(16,16,20,.64));--pglass-edge:rgba(255,255,255,.20);--pglass-fg:#F5F1EA;
--bar:linear-gradient(90deg,#E08C24,#FFDF9E);--sel:#E08C24}}
*{box-sizing:border-box}
html{background:var(--base)}
body{margin:0;color:var(--fg);font:16px -apple-system,"SF Pro Display","SF Pro Text",system-ui,sans-serif;-webkit-font-smoothing:antialiased;
padding:max(20px,env(safe-area-inset-top)) 16px max(40px,env(safe-area-inset-bottom));min-height:100vh}
body::before{content:"";position:fixed;inset:0;z-index:-1;background:
radial-gradient(circle 85vw at 10% 6%,var(--g1) 0%,transparent 100%),
radial-gradient(circle 80vw at 100% 34%,var(--g2) 0%,transparent 100%),
radial-gradient(circle 90vw at 10% 78%,var(--g3) 0%,transparent 100%),var(--base)}
.wrap{max-width:720px;margin:0 auto}
h1{font-size:36px;font-weight:700;letter-spacing:-.025em;margin:4px 4px 16px}h2{font-size:17px;font-weight:600;margin:0}
.glass{background:linear-gradient(var(--sheen),transparent 52%),var(--glass);border:1px solid var(--edge);border-radius:22px;
box-shadow:inset 0 1px 0 var(--rim-hi),inset 0 -1px 0 var(--rim-lo),0 4px 18px var(--shadow)}
.up{-webkit-backdrop-filter:blur(24px) saturate(160%);backdrop-filter:blur(24px) saturate(160%);padding:18px;margin-top:20px}
.row{display:flex;flex-wrap:wrap;justify-content:space-between;align-items:center;gap:8px;margin:8px 4px 12px}
.grid{display:grid;grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:12px}
.card{overflow:hidden;display:flex;flex-direction:column;-webkit-backdrop-filter:blur(18px) saturate(170%);backdrop-filter:blur(18px) saturate(170%)}
.thumb{position:relative;display:block;aspect-ratio:1;background:var(--tile);margin:8px 8px 0;border-radius:14px;overflow:hidden}
.thumb img{position:absolute;inset:0;width:100%;height:100%;object-fit:cover;z-index:1}
.thumb,.thumb img{-webkit-touch-callout:none;-webkit-user-select:none;user-select:none}
.ph{position:absolute;inset:0;display:flex;align-items:center;justify-content:center;color:var(--sub);font-weight:600;text-transform:uppercase}
.thumb:has(img.ok) .ph{display:none}
.badge{position:absolute;z-index:2;left:6px;top:6px;background:rgba(0,0,0,.55);color:#fff;border-radius:99px;padding:2px 8px;font-size:12px}body.selecting .badge{left:36px}
.meta{padding:8px 12px 0}.name{font-size:13px;word-break:break-all;display:-webkit-box;-webkit-line-clamp:2;-webkit-box-orient:vertical;overflow:hidden}
.sub{font-size:13px;color:var(--sub);margin:4px 0 0;line-height:1.4}
.btn{display:inline-block;background:var(--pbg);color:var(--pfg);border:1px solid var(--pedge);border-radius:999px;padding:10px 18px;
box-shadow:var(--pshadow);font:600 15px -apple-system,system-ui,sans-serif;text-decoration:none;text-align:center;cursor:pointer;transition:transform .12s ease}
.btn.soft{background:var(--sbg);color:var(--sfg);border:1px solid var(--sedge);box-shadow:inset 0 1px 0 var(--rim-hi),0 2px 12px var(--shadow);
-webkit-backdrop-filter:blur(20px) saturate(160%);backdrop-filter:blur(20px) saturate(160%)}
.btn:active,.sb:active,.cb:active{transform:scale(.97)}
.hint{color:var(--sub);font-size:14px;margin:0 4px 12px}
.card .meta:last-child{padding-bottom:12px}
.up .btn{margin-top:14px}.act{padding:10px 10px 12px}.act .btn{display:block}
.bulk{display:flex;flex-wrap:wrap;gap:8px;margin:0 4px 14px}.btn[disabled]{opacity:.45;box-shadow:none}
.lk{position:absolute;z-index:3;right:7px;top:7px;width:32px;height:32px;border-radius:50%;background:rgba(0,0,0,.5);color:#FF3B5C;
display:none;align-items:center;justify-content:center}
.lk svg{width:19px;height:19px}.lk path{fill:currentColor}
.rowb{display:flex;flex-wrap:wrap;gap:12px}.lnk{background:none;border:0;padding:4px 0;color:var(--link);font:600 16px -apple-system,system-ui,sans-serif;cursor:pointer}
.lnk[hidden]{display:none}
.thumb img{transition:filter .5s ease,transform .2s ease}
body.selecting .grid,body.selecting .card,body.selecting .thumb,body.selecting .thumb *{-webkit-user-select:none;user-select:none;-webkit-touch-callout:none}
body.selecting .thumb::after{content:"";position:absolute;z-index:4;left:7px;top:7px;width:24px;height:24px;border-radius:50%;
border:2px solid #fff;background:rgba(0,0,0,.25);box-shadow:0 1px 3px rgba(0,0,0,.35);box-sizing:border-box}
body.selecting .card.picked .thumb::after{background:var(--sel) url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24'%3E%3Cpath d='M5 12.5l4.5 4.5L19 7.5' fill='none' stroke='white' stroke-width='3' stroke-linecap='round' stroke-linejoin='round'/%3E%3C/svg%3E") center/15px no-repeat}
body.selecting .card.picked .thumb img{transform:scale(.92)}
body.selecting .card{cursor:pointer}
.card.busy .thumb img{filter:blur(8px) brightness(.9)}
.tb{position:absolute;z-index:4;left:10px;right:10px;bottom:10px;height:4px;border-radius:2px;background:rgba(255,255,255,.35);overflow:hidden}
.tb i{display:block;height:100%;width:0;background:#fff;border-radius:2px;transition:width .5s ease}
body.haspill{padding-bottom:124px}
.pill{position:fixed;z-index:15;left:50%;transform:translateX(-50%);bottom:calc(env(safe-area-inset-bottom) + 20px);display:flex;flex-wrap:wrap;justify-content:center;align-items:center;gap:7px;padding:6px;
border-radius:24px;width:max-content;max-width:calc(100vw - 24px);white-space:normal;color:var(--pglass-fg);border:1px solid var(--pglass-edge);background:var(--pglass);
-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 var(--rim-hi),inset 0 -1px 0 var(--rim-lo),0 6px 24px var(--shadow)}
.pill[hidden]{display:none}
.pill.txt{padding:10px 18px;height:auto;min-height:44px;text-align:center;font:600 15px -apple-system,system-ui;font-variant-numeric:tabular-nums}
.pill .cb{height:auto;min-height:38px;padding:6px 14px;font-size:14px;line-height:1.15;white-space:normal}
.cb.lkb{background:rgba(255,255,255,.92);color:#FF3B5C;border:1px solid rgba(255,255,255,.85);box-shadow:inset 0 1px 0 rgba(255,255,255,.95),0 2px 8px rgba(0,0,0,.12)}
.sec{display:none}body.secure .sec{display:inline}body.secure .btn.sec,body.secure .cb.sec{display:inline-block}body.secure .insec{display:none}
#svp{overflow:hidden}
.svprog{position:absolute;left:0;right:0;bottom:0;height:3px;background:rgba(255,255,255,.15)}
#svfill{height:100%;width:0;background:var(--bar);transition:width .15s linear}
.pill .pt{align-self:center;padding:0 6px 0 12px;font:600 15px -apple-system,system-ui;font-variant-numeric:tabular-nums;
min-width:0;overflow:hidden;text-overflow:ellipsis}.pill .pt:empty{display:none}
.pill .cb.x{width:38px;min-width:38px;height:38px;padding:0;background:rgba(128,128,140,.22);color:var(--pglass-fg);border:1px solid var(--pglass-edge);box-shadow:none}
.pill .cb:disabled{background:rgba(128,128,140,.16);color:var(--sub);border-color:transparent;box-shadow:none}
.card.liked .lk{display:flex}
html.lock,html.lock body{overflow:hidden}
.feed{position:fixed;inset:0;z-index:20;background:#000;color:#fff}.feed[hidden]{display:none}
.fs{position:absolute;inset:0;overflow-y:scroll;scroll-snap-type:y mandatory;overscroll-behavior:contain;-webkit-overflow-scrolling:touch;scrollbar-width:none}
.fs::-webkit-scrollbar{display:none}
.sl{height:100%;padding:6px 0;scroll-snap-align:start;scroll-snap-stop:always;display:flex;align-items:center;justify-content:center;overflow:hidden}
.sl img,.sl video{max-width:100%;max-height:100%;object-fit:contain;-webkit-touch-callout:default}
.sl img{border-radius:12px}
.sl video{width:100%;max-height:calc(100% - 140px);margin-bottom:56px}
.fx{position:absolute;z-index:2;top:max(14px,env(safe-area-inset-top));left:14px;width:40px;height:40px;border-radius:50%;
border:1px solid rgba(255,255,255,.26);background:rgba(22,22,26,.54);-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 rgba(255,255,255,.25),0 4px 16px rgba(0,0,0,.3);color:#fff;font-size:17px}
.fc{position:absolute;z-index:1;top:max(14px,env(safe-area-inset-top));left:50%;transform:translateX(-50%);height:40px;padding:0 16px;
display:flex;align-items:center;gap:8px;white-space:nowrap;border-radius:999px;font:600 15px -apple-system,system-ui;pointer-events:none;
border:1px solid rgba(255,255,255,.26);background:rgba(22,22,26,.54);-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 rgba(255,255,255,.25),0 4px 16px rgba(0,0,0,.3)}
.fb{position:absolute;z-index:2;left:16px;bottom:calc(env(safe-area-inset-bottom) + 24px);max-width:calc(100vw - 32px);min-height:44px;height:auto;padding:5px 6px 5px 16px;
display:flex;flex-wrap:wrap;align-items:center;gap:10px;border-radius:22px;font:600 15px -apple-system,system-ui;
border:1px solid rgba(255,255,255,.26);background:rgba(22,22,26,.54);-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 rgba(255,255,255,.25),0 4px 16px rgba(0,0,0,.3)}
.fp{position:absolute;z-index:2;top:50%;left:50%;transform:translate(-50%,-50%);padding:10px 18px;border-radius:999px;white-space:nowrap;
font:600 17px -apple-system,system-ui;font-variant-numeric:tabular-nums;pointer-events:none;
border:1px solid rgba(255,255,255,.26);background:rgba(22,22,26,.54);-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 rgba(255,255,255,.25),0 4px 16px rgba(0,0,0,.3)}
.fp[hidden]{display:none}
.cb{white-space:nowrap;flex:none;height:34px;padding:0 14px;border-radius:999px;border:1px solid rgba(255,228,154,.75);
background:linear-gradient(180deg,#FFDF9E,#E08C24);color:#1E1002;box-shadow:0 0 14px rgba(255,158,26,.28),inset 0 1px 0 rgba(255,255,255,.45);
font:600 14px -apple-system,system-ui;transition:transform .12s ease}
.cb[hidden]{display:none}.fb:not(:has(.cb:not([hidden]))){padding-right:16px}
.cb.rv{background:rgba(255,255,255,.92);color:#1E1002;border:0;box-shadow:none;margin-left:-6px}
.cb:disabled{background:rgba(255,255,255,.14);color:rgba(255,255,255,.55);border-color:transparent;box-shadow:none}
.sl img{transition:filter .6s ease}.sl.blur img{filter:blur(22px) brightness(.85)}
.side{position:absolute;z-index:2;left:16px;bottom:calc(env(safe-area-inset-bottom) + 82px);display:flex;flex-direction:column;gap:16px}
.sb{width:52px;height:52px;border-radius:50%;display:flex;align-items:center;justify-content:center;color:#fff;padding:0;
border:1px solid rgba(255,255,255,.26);background:rgba(22,22,26,.54);-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 rgba(255,255,255,.25),0 4px 16px rgba(0,0,0,.3);transition:transform .12s ease}
.sb svg{width:26px;height:26px;filter:drop-shadow(0 1px 2px rgba(0,0,0,.4))}
#bl.on{color:#FF3B5C}#bl.on path{fill:currentColor}
#bl.pop{animation:pop .35s ease}@keyframes pop{40%{transform:scale(1.3)}100%{transform:scale(1)}}
.toast{position:absolute;z-index:2;left:80px;right:16px;bottom:calc(env(safe-area-inset-bottom) + 82px);padding:12px 14px;border-radius:18px;
border:1px solid rgba(255,255,255,.22);background:rgba(22,22,26,.64);-webkit-backdrop-filter:blur(22px) saturate(175%);backdrop-filter:blur(22px) saturate(175%);
box-shadow:inset 0 1px 0 rgba(255,255,255,.22),0 4px 16px rgba(0,0,0,.3);font-size:14px;line-height:1.4}
.toast[hidden]{display:none}
.tip{color:var(--sub);font-size:13px;line-height:1.55;margin:16px 4px 0}.empty{color:var(--sub);margin:4px}
.up input[type=file]{display:none}.bar{height:6px;background:var(--tile);border-radius:3px;margin-top:14px;overflow:hidden;display:none}
.bar div{height:100%;width:0;background:var(--bar)}#ustat{font-size:13px;color:var(--sub);margin-top:8px}
.txts{display:flex;flex-direction:column;gap:10px;margin:0 0 20px}.tx{padding:14px 14px 12px;-webkit-backdrop-filter:blur(18px) saturate(170%);backdrop-filter:blur(18px) saturate(170%)}
.tv{white-space:pre-wrap;word-break:break-word;font-size:15px;line-height:1.45;max-height:220px;overflow:auto;margin-bottom:10px}.tv a{color:var(--link)}
#tx{display:block;width:100%;margin-top:18px;padding:12px 14px;border-radius:16px;border:1px solid var(--edge);background:var(--tile);color:var(--fg);font:16px -apple-system,system-ui,sans-serif;resize:vertical}
#txs{display:block;font-size:13px;color:var(--sub);margin:8px 4px 0}#txs:empty{display:none}
/* ---- look: the app's mark, quiet section labels, photo-first grid */
.top{display:flex;flex-wrap:wrap;align-items:center;gap:12px;margin:6px 2px 22px}
.mark{width:44px;height:44px;flex:none;border-radius:11px;box-shadow:0 4px 14px rgba(224,140,36,.25)}
.top h1{font-size:26px;letter-spacing:-.02em;margin:0;flex:1}
.chip{display:flex;align-items:center;gap:7px;padding:6px 12px 6px 10px;border-radius:999px;font-size:13px;font-weight:600;color:var(--sub);
background:var(--glass);border:1px solid var(--edge);-webkit-backdrop-filter:blur(16px);backdrop-filter:blur(16px)}
.chip i{width:8px;height:8px;border-radius:50%;background:#34C759;box-shadow:0 0 0 0 rgba(52,199,89,.5);animation:live 2.4s ease-out infinite}
@keyframes live{0%{box-shadow:0 0 0 0 rgba(52,199,89,.55)}70%,100%{box-shadow:0 0 0 7px rgba(52,199,89,0)}}
@media (prefers-reduced-motion:reduce){.chip i{animation:none}}
h2{font-size:13px;font-weight:650;letter-spacing:.07em;text-transform:uppercase;color:var(--sub)}
.row{margin:4px 4px 12px}.lnk{font-size:15px}
.bulk{gap:6px;padding:6px;border-radius:24px;margin:0 0 14px;background:var(--glass);border:1px solid var(--edge);
-webkit-backdrop-filter:blur(20px) saturate(160%);backdrop-filter:blur(20px) saturate(160%);box-shadow:inset 0 1px 0 var(--rim-hi),0 4px 18px var(--shadow)}
.bulk .btn{flex:1 1 auto;min-width:110px;padding:10px 12px;font-size:14px;white-space:normal;line-height:1.2;display:inline-flex;align-items:center;justify-content:center}
.bulk .btn.soft{background:transparent;border:1.5px solid var(--link);color:var(--link);box-shadow:none;-webkit-backdrop-filter:none;backdrop-filter:none}
.bulk .btn.soft[disabled]{opacity:.4}
.hint{font-size:13px;margin:0 6px 10px}
.grid{grid-template-columns:repeat(3,1fr);gap:6px}
@media (min-width:600px){.grid{grid-template-columns:repeat(auto-fill,minmax(150px,1fr));gap:10px}}
.card[data-kind=p],.card[data-kind=v]{position:relative;background:none;border:0;box-shadow:none;border-radius:16px;-webkit-backdrop-filter:none;backdrop-filter:none}
.card[data-kind=p] .thumb,.card[data-kind=v] .thumb{margin:0;border-radius:16px}
.card[data-kind=p] .name,.card[data-kind=v] .name{display:none}
.card[data-kind=p] .meta,.card[data-kind=v] .meta{position:absolute;z-index:3;right:6px;bottom:6px;padding:0;pointer-events:none}
.card[data-kind=p] .sub,.card[data-kind=v] .sub{margin:0;padding:2px 7px;border-radius:99px;font-size:11px;font-weight:600;color:#fff;
background:rgba(0,0,0,.45);-webkit-backdrop-filter:blur(8px);backdrop-filter:blur(8px)}
.card[data-kind=p] .sub:empty,.card[data-kind=v] .sub:empty{display:none}
.card[data-kind=f]{grid-column:span 3}@media (min-width:600px){.card[data-kind=f]{grid-column:auto}}
.card[data-kind=f]{flex-direction:row;align-items:center}.card[data-kind=f] .thumb{width:56px;flex:none;margin:8px}
.card[data-kind=f] .meta{flex:1;padding:8px 4px}.card[data-kind=f] .act{padding:8px 12px}
.badge{font-size:11px;padding:2px 7px}
.tip{margin:14px 4px 0}.tip summary{cursor:pointer;font-weight:600;color:var(--link);list-style:none;display:inline-flex;align-items:center;gap:7px}.tip summary::-webkit-details-marker{display:none}
.tip summary::after{content:"";width:5px;height:5px;border-right:1.75px solid currentColor;border-bottom:1.75px solid currentColor;transform:rotate(-45deg);transition:transform .2s ease;flex:none}.tip[open] summary::after{transform:rotate(45deg) translate(-1px,-1px)}.tip p{margin:8px 0 0}
.up{padding:16px;margin-top:22px}.up h2{margin:2px 4px 12px}
.drop{display:flex;align-items:center;gap:14px;padding:14px;border-radius:18px;cursor:pointer;border:1.5px dashed var(--edge);border:1.5px dashed color-mix(in srgb,var(--link) 55%,transparent);
background:color-mix(in srgb,var(--link) 7%,transparent);transition:transform .12s ease}.drop:active{transform:scale(.98)}
.drop b{display:block;font-size:16px;color:var(--fg)}.drop .sub{display:block;margin:2px 0 0}
.plus{width:46px;height:46px;flex:none;border-radius:14px;display:flex;align-items:center;justify-content:center;background:var(--pbg);color:var(--pfg);box-shadow:var(--pshadow)}
.plus svg{width:28px;height:28px}.send svg{width:24px;height:24px}.plus svg path,.send svg path{stroke-width:2.6}
.txrow{display:flex;align-items:flex-end;gap:8px;margin-top:12px;padding:5px 5px 5px 14px;border-radius:24px;background:var(--tile);border:1px solid var(--edge)}
#tx{flex:1;width:auto;margin:0;padding:9px 0;border:0;border-radius:0;background:none;resize:none;outline:none;max-height:160px;line-height:1.35}
.send{width:38px;height:38px;flex:none;border-radius:50%;border:0;padding:0;display:flex;align-items:center;justify-content:center;
background:var(--pbg);color:var(--pfg);box-shadow:var(--pshadow);cursor:pointer;transition:transform .12s ease}.send:active{transform:scale(.94)}.send:disabled{opacity:.5}
.tx .btn{padding:8px 16px;font-size:14px}
.empty{font-size:15px;line-height:1.45;margin:0 6px 4px}
.up h2.msg{font-size:20px;font-weight:650;letter-spacing:-.01em;text-transform:none;color:var(--fg);margin:2px 2px 6px}
.up.drag .drop{transform:scale(1.015);border-color:var(--link);background:color-mix(in srgb,var(--link) 16%,transparent)}
.uprow{display:flex;align-items:center;gap:12px;margin-top:8px}.uprow #ustat{margin-top:0;flex:1}
.wtxts{margin-top:14px;padding-top:12px;border-top:1px solid var(--edge);display:flex;flex-direction:column;gap:8px}.wtxts[hidden]{display:none}
.wtxh{font-size:12px;font-weight:650;letter-spacing:.05em;text-transform:uppercase;color:var(--sub)}
.wtx{display:flex;align-items:center;gap:10px;padding:8px 12px;border-radius:14px;background:var(--tile);border:1px solid var(--edge);font-size:14px}
.wtx span{flex:1;word-break:break-word}.wtx .lnk{font-size:14px;padding:2px 6px}
body.likedonly .card:not(.liked){display:none}
.card.fhide{display:none}
[hidden]{display:none!important}
.flt{display:flex;flex-wrap:wrap;gap:6px;margin:0 4px 10px;align-items:center}.sty{display:flex;gap:6px}
body.selecting #flt [data-f]{display:none}
.chip{border:1px solid var(--edge);background:var(--glass);color:inherit;border-radius:999px;padding:5px 12px;font:600 13px -apple-system,system-ui,sans-serif;cursor:pointer}
.chip.on{background:var(--link);color:#fff;border-color:transparent}
""".trimIndent()
    }
}
