package dev.astradrop

import android.content.ContentResolver
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.atomic.AtomicInteger

data class SharedItem(
    val id: String,
    val uri: Uri,
    val name: String,
    val mime: String,
    val size: Long,
    /** For a converted RAW: the original file this JPEG was made from. */
    val orig: Uri? = null,
    val origMime: String? = null,
    /** Already squeezed by [Compressor] (or found not to need it). */
    val compressed: Boolean = false,
    /** Relative path inside a shared folder (empty for individual files). */
    val relPath: String = "",
)

data class ReceivedItem(val name: String, val uri: Uri, val mime: String)

/** Text or a link sent to the iPhone; its page shows it with a Copy button. */
data class SharedText(val id: String, val text: String)

data class LocalAddr(val iface: String, val ip: String, val kind: String) {
    val label: String get() = "$kind  $ip  ($iface)"
}

/** Process-wide state shared by the UI, the web server and the NFC tag service. */
object ShareState {
    val items = CopyOnWriteArrayList<SharedItem>()
    val received = CopyOnWriteArrayList<ReceivedItem>()
    val texts = CopyOnWriteArrayList<SharedText>()
    /** Fixed for the life of the app, so an archive is the same bytes each time it is asked for (resuming). */
    val startedAt = System.currentTimeMillis()
    @Volatile private var queueLoaded = false

    @Volatile var token: String = newToken()
    @Volatile var port: Int = 0
    /** Port of the HTTPS copy of the server (0 when it isn't running). */
    @Volatile var tlsPort: Int = 0
    @Volatile var host: String? = null
    @Volatile var running: Boolean = false
    /** AstraDrop is on screen (the idle auto-stop waits while it is). */
    @Volatile var uiVisible: Boolean = false

    private val nextId = AtomicInteger(1)
    private val listeners = CopyOnWriteArraySet<() -> Unit>()
    private val tapListeners = CopyOnWriteArraySet<() -> Unit>()

    /** When the server last got any request (elapsedRealtime): a tap with none after it never connected. */
    @Volatile var lastHitMs = 0L

    /** Hotspot name and password while its Wi-Fi code is on screen: the NFC tag then hands those out. */
    @Volatile var wifiTag: Pair<String, String>? = null
    private val main = Handler(Looper.getMainLooper())
    private const val TAP_DEBOUNCE_NS = 1_500_000_000L
    private var lastTapNs = 0L
    @Volatile var tapCount: Int = 0
        private set

    /** The live QR link handed to the iPhone, or null when nothing is being served. */
    fun url(): String? {
        val h = host ?: return null
        if (!running || port <= 0) return null
        return "http://$h:$port/$token/?k=${Devices.ticket}"
    }

    /**
     * A one-time link for a notification to an iPhone: the HTTPS twin (TlsCert) when it is up, so the
     * Home Screen app can hand it to Safari itself (iOS opens x-safari-https://, not plain http).
     */
    /** Sharing is up with an address, so [pushUrl] has something to give. */
    fun pushReady(): Boolean = host != null && running && port > 0

    fun pushUrl(peer: PushPeers.Peer): String? {
        val h = host ?: return null
        if (!running || port <= 0) return null
        // a ticket tied to this iPhone, so the page knows it's already paired (no "Set up" line)
        val k = Devices.ticketForPeer(peer.id, peer.devId)
        if (tlsPort > 0 && h.matches(Regex("\\d{1,3}(\\.\\d{1,3}){3}")))
            return "https://${TlsCert.hostFor(h)}:$tlsPort/$token/?k=$k"
        return "http://$h:$port/$token/?k=$k"
    }

    /** An independent one-time link for Copy link (does not invalidate the QR code on screen). */
    fun copyUrl(): String? {
        val h = host ?: return null
        if (!running || port <= 0) return null
        return "http://$h:$port/$token/?k=${Devices.issueTicket()}"
    }

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    fun notifyChanged() { main.post { listeners.forEach { it() } } }

    fun addTapListener(l: () -> Unit) { tapListeners.add(l) }
    fun removeTapListener(l: () -> Unit) { tapListeners.remove(l) }

    fun notifyTapped(nowNs: Long = System.nanoTime()) {
        synchronized(this) {
            if (lastTapNs != 0L && nowNs - lastTapNs < TAP_DEBOUNCE_NS) return
            lastTapNs = nowNs
            tapCount++
        }
        main.post { tapListeners.forEach { it() } }
    }

    internal fun resetTapDebounce() {
        synchronized(this) { lastTapNs = 0L }
    }

    fun rotateToken() {
        val old = token
        var t = newToken()
        while (t == old) t = newToken()
        token = t
        Devices.clear()
        notifyChanged()
    }

    fun add(cr: ContentResolver, uri: Uri, relPath: String = ""): Boolean {
        if (items.any { it.uri == uri || it.orig == uri }) return false
        var name: String? = null
        var size = -1L
        try {
            cr.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (_: Exception) {
        }
        val finalName = (name ?: uri.lastPathSegment ?: "file").replace('/', '_')
        val mime = resolveMime(cr.getType(uri), finalName)
        val cleanRel = relPath.replace('\\', '/').trimStart('/').split('/').filter { it.isNotEmpty() && it != "." && it != ".." }.joinToString("/")
        items.add(SharedItem(nextId.getAndIncrement().toString(), uri, finalName, mime, size, relPath = cleanRel))
        return true
    }

    internal fun resolveMime(rawMime: String?, name: String): String {
        if (!rawMime.isNullOrBlank() && !rawMime.equals("application/octet-stream", true) && rawMime != "*/*") {
            return rawMime
        }
        val ext = name.substringAfterLast('.', "").lowercase(java.util.Locale.US)
        if (ext.isNotEmpty()) {
            EXT_MIME[ext]?.let { return it }
            runCatching { android.webkit.MimeTypeMap.getSingleton()?.getMimeTypeFromExtension(ext) }
                .getOrNull()?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return "application/octet-stream"
    }

    private val EXT_MIME = mapOf(
        "png" to "image/png",
        "jpg" to "image/jpeg",
        "jpeg" to "image/jpeg",
        "webp" to "image/webp",
        "gif" to "image/gif",
        "bmp" to "image/bmp",
        "heic" to "image/heic",
        "heif" to "image/heif",
        "avif" to "image/avif",
        "dng" to "image/x-adobe-dng",
        "svg" to "image/svg+xml",
        "mp4" to "video/mp4",
        "m4v" to "video/mp4",
        "mov" to "video/quicktime",
        "mkv" to "video/x-matroska",
        "webm" to "video/webm",
        "3gp" to "video/3gpp",
    )

    /** Adds [text] for the iPhone (blank or a repeat of the last one is ignored). */
    fun addText(text: String): Boolean {
        val t = text.trim().take(MAX_TEXT)
        if (t.isEmpty() || texts.any { it.text == t }) return false
        texts.add(SharedText("x" + nextId.getAndIncrement(), t))
        notifyChanged()
        return true
    }

    fun saveQueue(ctx: android.content.Context) {
        val app = ctx.applicationContext
        val snapItems = items.toList()
        val snapTexts = texts.toList()
        Thread {
            try {
                val f = java.io.File(app.filesDir, "queue.json")
                if (snapItems.isEmpty() && snapTexts.isEmpty()) {
                    f.delete()
                    return@Thread
                }
                val root = org.json.JSONObject()
                val arr = org.json.JSONArray()
                for (it in snapItems) {
                    val u = it.orig ?: it.uri
                    if (u.scheme == "file") continue
                    arr.put(org.json.JSONObject().apply {
                        put("uri", u.toString())
                        put("name", it.name)
                        put("mime", it.origMime ?: it.mime)
                        put("size", it.size)
                        put("rel", it.relPath)
                    })
                }
                val tx = org.json.JSONArray()
                for (t in snapTexts) tx.put(t.text)
                root.put("items", arr)
                root.put("texts", tx)
                val tmp = java.io.File(f.path + ".tmp")
                tmp.writeText(root.toString())
                tmp.renameTo(f)
            } catch (_: Exception) {
            }
        }.start()
    }

    fun clearQueue(ctx: android.content.Context) {
        Compressor.reset()
        items.clear()
        texts.clear()
        runCatching { java.io.File(ctx.filesDir, "queue.json").delete() }
        notifyChanged()
    }

    fun loadQueue(ctx: android.content.Context, onLoaded: () -> Unit = {}) {
        if (queueLoaded) return
        queueLoaded = true
        val app = ctx.applicationContext
        Thread {
            try {
                val f = java.io.File(app.filesDir, "queue.json")
                if (!f.exists()) return@Thread
                if (items.isNotEmpty() || texts.isNotEmpty()) return@Thread
                val root = org.json.JSONObject(f.readText())
                val arr = root.optJSONArray("items")
                val cr = app.contentResolver
                var added = 0
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val uStr = o.optString("uri")
                        if (uStr.isEmpty()) continue
                        val uri = Uri.parse(uStr)
                        val readable = try {
                            cr.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
                        } catch (_: Exception) { false }
                        if (!readable) continue
                        if (add(cr, uri, o.optString("rel"))) {
                            added++
                            items.lastOrNull()?.let {
                                ThumbStore.prefetch(app, it.uri, it.mime)
                                RawConverter.start(app, it)
                            }
                        }
                    }
                }
                val tx = root.optJSONArray("texts")
                if (tx != null) {
                    for (i in 0 until tx.length()) {
                        val s = tx.optString(i).trim().take(MAX_TEXT)
                        if (s.isNotEmpty() && texts.none { it.text == s }) {
                            texts.add(SharedText("x" + nextId.getAndIncrement(), s))
                            added++
                        }
                    }
                }
                if (added > 0) {
                    notifyChanged()
                    main.post { onLoaded() }
                }
            } catch (_: Exception) {
            }
        }.start()
    }

    const val MAX_TEXT = 100_000

    /** A new random link code (see LinkCode). */
    private fun newToken(): String = LinkCode.new()

    /** Private IPv4 addresses this phone can be reached on, hotspot first. */
    fun localAddresses(): List<LocalAddr> {
        val out = mutableListOf<LocalAddr>()
        try {
            for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                val name = ni.name ?: continue
                if (listOf("rmnet", "ccmni", "tun", "dummy", "lo", "p2p", "ifb", "v4-").any { name.startsWith(it) }) continue
                for (a in ni.inetAddresses.toList()) {
                    if (a !is Inet4Address || !a.isSiteLocalAddress) continue
                    val ip = a.hostAddress ?: continue
                    val kind = when {
                        name == "wlan0" && !ip.endsWith(".1") -> "Wi-Fi"
                        name.startsWith("ap") || name.startsWith("swlan") || name.startsWith("softap") ||
                            name.matches(Regex("wlan[1-9].*")) || ip.endsWith(".1") -> "Hotspot"
                        name.startsWith("wlan") -> "Wi-Fi"
                        else -> "Other"
                    }
                    out.add(LocalAddr(name, ip, kind))
                }
            }
        } catch (_: Exception) {
        }
        val order = mapOf("Hotspot" to 1, "Wi-Fi" to 2, "Other" to 3)
        return out.sortedBy { order[it.kind] ?: 3 }
    }
}
