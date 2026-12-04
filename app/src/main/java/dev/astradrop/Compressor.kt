package dev.astradrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorSpace
import android.graphics.ImageDecoder
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import java.io.DataInputStream
import java.io.File
import java.io.InputStream
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/** Compression preset for JPEG output. */
object CompressPref {
    const val HIGH = 0
    const val BALANCED = 1
    const val COMPACT = 2
    val CHOICES = listOf(HIGH, BALANCED, COMPACT)

    fun preset(ctx: Context): Int =
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).getInt("compress_preset", HIGH).coerceIn(0, 2)

    fun set(ctx: Context, v: Int) =
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).edit().putInt("compress_preset", v.coerceIn(0, 2)).apply()

    fun quality(ctx: Context): Int = when (preset(ctx)) {
        BALANCED -> 82
        COMPACT -> 75
        else -> 90
    }

    fun maxSide(ctx: Context): Int = when (preset(ctx)) {
        BALANCED -> 4096
        COMPACT -> 2048
        else -> 0
    }

    fun label(p: Int): String = when (p) {
        BALANCED -> "Balanced (82%, 4K)"
        COMPACT -> "Compact (75%, 2K)"
        else -> "High (90%)"
    }

    fun desc(p: Int): String = when (p) {
        BALANCED -> "Resizes photos over 4K (4096 px) and uses 82% JPEG quality for much smaller files."
        COMPACT -> "Resizes photos over 2K (2048 px) and uses 75% JPEG quality for the smallest size."
        else -> "Keeps original resolution. Re-saves as JPEG and strips extra metadata (keeps date, GPS & color)."
    }
}

/** Optional setting: convert PNG screenshots to smaller JPEGs on compression. */
object PngCompressPref {
    fun on(ctx: Context): Boolean = runCatching {
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).getBoolean("compress_png", false)
    }.getOrDefault(false)

    fun set(ctx: Context, v: Boolean) {
        Compressor.allowPng = v
        runCatching {
            ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).edit()
                .putBoolean("compress_png", v).apply()
        }
    }
}

/**
 * On-request photo compression for the web viewer or Android UI.
 * Re-saves photos as JPEG with only orientation, EXIF date/GPS and colour profile kept.
 */
object Compressor {
    private const val STRIP = 1024 // rows decoded at a time (multiple of 16)
    private const val CHUNK = 64 // rows encoded between progress updates
    private val lock = Any()
    @Volatile var batchBusy = false; private set
    @Volatile var allowPng = false
    @Volatile var batchCancelled = false; private set
    @Volatile var batchDone = 0; private set
    @Volatile var batchTotal = 0; private set
    @Volatile var batchStartMs = 0L; private set
    @Volatile var batchCurrentId: String? = null; private set

    /** Progress of a running compression: when it started and how far (0..1) it got. */
    class Progress {
        /** When the work itself started (0 while still waiting for another photo). */
        @Volatile var startMs = 0L
        @Volatile var done = 0f
    }

    private val running = ConcurrentHashMap<String, Progress>()

    fun progress(id: String): Progress? = running[id]

    /** Photos that can be compressed: still images except GIFs, PNGs and SVGs. */
    fun canCompress(item: SharedItem) =
        !item.compressed && item.mime.startsWith("image/") &&
            !item.mime.contains("gif") && !item.mime.contains("svg") &&
            (allowPng || !item.mime.contains("png"))

    fun canCompressAny(item: SharedItem): Boolean = canCompress(item) || VideoCompressor.canCompress(item)

    fun progressAny(id: String): Progress? = progress(id) ?: VideoCompressor.progress(id)

    /** Items the running batch has not finished yet. */
    private val batchLeft = ConcurrentHashMap.newKeySet<String>()

    /** True while [id] is being compressed or still waits its turn in the batch. */
    fun busyWith(id: String): Boolean =
        progressAny(id) != null || (batchBusy && !batchCancelled && id in batchLeft)

    // ---- variants: a compressed copy sits NEXT TO the original instead of replacing it, so each
    // device on the page picks Compress/Original for itself. The phone's own Compress/Restore
    // is the sender's choice for everyone (it resets the devices' own picks for those files).

    /** The file as it was added, for ids that have a compressed copy. */
    private val originals = ConcurrentHashMap<String, SharedItem>()
    /** The compressed copy, for ids that have one. */
    private val variants = ConcurrentHashMap<String, SharedItem>()

    /** Set on the phone's batch thread, so its Cancel stops only the batch's own work. */
    private val inBatch = ThreadLocal<Boolean>()
    val stopNow: Boolean get() = batchCancelled && inBatch.get() == true

    /** The uncompressed item for [id] (what every compression starts from). */
    fun original(id: String): SharedItem? =
        originals[id] ?: ShareState.items.find { it.id == id }?.takeIf { !it.compressed }

    /** Called by both compressors when a copy is made; false if the item was removed meanwhile. */
    internal fun putVariant(src: SharedItem, done: SharedItem): Boolean {
        if (ShareState.items.none { it.id == src.id }) return false
        originals[src.id] = src
        variants[src.id] = done
        return true
    }

    internal fun variant(id: String): SharedItem? = variants[id]

    /** Makes (or reuses) the compressed copy of [id] without changing what anyone is shown. */
    fun ensureVariant(ctx: Context, id: String): SharedItem? {
        variants[id]?.let { return it }
        RawConverter.await(id)
        val src = original(id) ?: return null
        return if (src.mime.startsWith("video/")) VideoCompressor.compress(ctx, id) else compress(ctx, id)
    }

    /** [item] as [dev] sees it: its own Compress/Original pick, else the phone's. */
    fun view(dev: Devices.Device?, item: SharedItem): SharedItem = when (dev?.choice?.get(item.id)) {
        true -> if (item.compressed) item else variants[item.id] ?: item
        false -> if (item.compressed) originals[item.id] ?: item else item
        else -> item
    }

    fun viewAll(dev: Devices.Device?): List<SharedItem> = ShareState.items.toList().map { view(dev, it) }

    /** Phone side: compress for everyone. */
    fun compressAny(ctx: Context, id: String): SharedItem? {
        val v = ensureVariant(ctx, id) ?: return null
        val i = ShareState.items.indexOfFirst { it.id == id }
        if (i < 0) return null
        ShareState.items[i] = v
        Devices.all().forEach { it.choice.remove(id) }
        ShareState.notifyChanged()
        return v
    }

    /** Phone side: the original back for everyone. */
    fun revertAny(id: String): SharedItem? {
        val i = ShareState.items.indexOfFirst { it.id == id }
        if (i < 0 || !ShareState.items[i].compressed) return null
        val o = originals[id] ?: return null
        ShareState.items[i] = o
        Devices.all().forEach { it.choice.remove(id) }
        dropUnused(id)
        ShareState.notifyChanged()
        return o
    }

    /** One device on the page asked for the compressed copy (nobody else is affected). */
    fun compressFor(ctx: Context, dev: Devices.Device, id: String): SharedItem? {
        ensureVariant(ctx, id) ?: return null
        val item = ShareState.items.find { it.id == id } ?: return null
        dev.choice[id] = true
        ShareState.notifyChanged()
        return view(dev, item)
    }

    /** One device on the page asked for the original back. */
    fun revertFor(dev: Devices.Device, id: String): SharedItem? {
        val item = ShareState.items.find { it.id == id } ?: return null
        dev.choice[id] = false
        dropUnused(id)
        ShareState.notifyChanged()
        return view(dev, item)
    }

    /** Deletes a compressed copy that neither the phone nor any device is using any more. */
    internal fun dropUnused(id: String) {
        val item = ShareState.items.find { it.id == id }
        if (item != null && item.compressed) return
        if (Devices.all().any { it.choice[id] == true }) return
        val v = variants.remove(id) ?: return
        val o = originals.remove(id)
        if (v.uri != o?.uri && v.uri != item?.uri) dropFile(v)
    }

    fun canRevert(id: String) = ShareState.items.find { it.id == id }?.compressed == true && originals.containsKey(id)

    fun canRevertAny(id: String) = canRevert(id)

    fun compressedIds(): List<String> = ShareState.items.filter { canRevertAny(it.id) }.map { it.id }

    fun revertBatch(ids: Collection<String>): Int {
        var n = 0
        ids.toList().forEach { if (revertAny(it) != null) n++ }
        return n
    }

    fun cancelBatch() { if (batchBusy) batchCancelled = true }

    fun compressiblePhotoIds(): List<String> = ShareState.items.filter { canCompress(it) }.map { it.id }

    fun compressibleVideoIds(): List<String> = ShareState.items.filter { VideoCompressor.canCompress(it) }.map { it.id }

    /** Compresses all eligible shared photos and videos in the background. */
    fun compressAll(ctx: Context, onProgress: (done: Int, total: Int) -> Unit, onDone: (ok: Int, total: Int) -> Unit) =
        compressBatch(ctx, ShareState.items.map { it.id }, onProgress, onDone)

    /** Compresses the given subset of eligible shared item IDs in the background. */
    fun compressBatch(
        ctx: Context,
        ids: Collection<String>,
        onProgress: (done: Int, total: Int) -> Unit,
        onDone: (ok: Int, total: Int) -> Unit,
    ) {
        if (batchBusy) return
        val app = ctx.applicationContext
        val idSet = ids.toHashSet()
        val targets = ShareState.items.filter { it.id in idSet && canCompressAny(it) }
        if (targets.isEmpty()) { onDone(0, 0); return }
        batchCancelled = false
        batchDone = 0
        batchTotal = targets.size
        batchStartMs = System.currentTimeMillis()
        batchLeft.clear()
        targets.forEach { batchLeft.add(it.id) }
        batchBusy = true
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        Thread {
            inBatch.set(true)
            var ok = 0
            try {
                targets.forEachIndexed { idx, item ->
                    if (batchCancelled) return@forEachIndexed
                    batchCurrentId = item.id
                    main.post { onProgress(idx, targets.size) }
                    try {
                        if (compressAny(app, item.id) != null) ok++
                    } finally {
                        batchLeft.remove(item.id)
                    }
                    batchDone = idx + 1
                }
            } finally {
                batchCurrentId = null
                batchLeft.clear()
                batchBusy = false
                main.post { onDone(ok, targets.size) }
            }
        }.start()
    }

    /** Makes the compressed copy of a photo (one at a time); null if it failed. */
    fun compress(ctx: Context, id: String): SharedItem? {
        val mine = Progress()
        // a second request for the same photo shares the first one's progress and just waits
        val prog = running.putIfAbsent(id, mine) ?: mine
        if (prog === mine) ShareState.notifyChanged()
        try {
            return synchronized(lock) {
                variants[id] ?: original(id)?.let { src ->
                    if (!canCompress(src)) null else doCompress(ctx, src, prog)?.let { done ->
                        if (putVariant(src, done)) done else { if (done.uri != src.uri) dropFile(done); null }
                    }
                }
            }
        } finally {
            if (prog === mine) {
                running.remove(id)
                ShareState.notifyChanged()
            }
        }
    }

    private fun doCompress(ctx: Context, item: SharedItem, prog: Progress): SharedItem? {
        val cr = ctx.contentResolver
        val dir = File(ctx.cacheDir, "converted").apply { mkdirs() }
        val name = item.name.replace(Regex("\\.[A-Za-z0-9]{1,5}$"), "") + ".jpg"
        val out = File(dir, "${item.id}-c-$name")
        val t0 = SystemClock.elapsedRealtime()
        prog.startMs = t0
        val quality = CompressPref.quality(ctx)
        val maxSide = CompressPref.maxSide(ctx)
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            cr.openInputStream(item.uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            val needDownscale = maxSide > 0 && maxOf(bounds.outWidth, bounds.outHeight) > maxSide
            val isPng = item.mime.contains("png", ignoreCase = true)
            @Suppress("DEPRECATION")
            val dec = if (!needDownscale && !isPng) {
                runCatching { cr.openInputStream(item.uri)?.use { BitmapRegionDecoder.newInstance(it, false) } }.getOrNull()
            } else null
            if (dec == null) {
                var bmp = ImageDecoder.decodeBitmap(ImageDecoder.createSource(cr, item.uri)) { d, info, _ ->
                    d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    d.setTargetColorSpace(ColorSpace.get(ColorSpace.Named.SRGB))
                    val iw = info.size.width
                    val ih = info.size.height
                    val longest = maxOf(iw, ih)
                    if (needDownscale && longest > maxSide) {
                        d.setTargetSize((iw.toLong() * maxSide / longest).toInt().coerceAtLeast(1), (ih.toLong() * maxSide / longest).toInt().coerceAtLeast(1))
                    }
                }
                if (bmp.hasAlpha() || isPng) {
                    val flat = Bitmap.createBitmap(bmp.width, bmp.height, Bitmap.Config.ARGB_8888)
                    Canvas(flat).apply { drawColor(Color.WHITE); drawBitmap(bmp, 0f, 0f, null) }
                    bmp.recycle()
                    bmp = flat
                }
                try {
                    val w = bmp.width
                    val h = bmp.height
                    val px = IntArray(w * CHUNK)
                    out.outputStream().buffered(1 shl 20).use { os ->
                        val enc = JpegStripEncoder(os, w, h, quality, orientation = 1)
                        var y = 0
                        while (y < h) {
                            if (stopNow) { out.delete(); return null }
                            val n = minOf(CHUNK, h - y)
                            bmp.getPixels(px, 0, w, 0, y, w, n)
                            enc.addRows(px, n)
                            y += n
                            prog.done = y.toFloat() / h
                        }
                    }
                    ExifCopy.copy(ctx, item.uri, out, orientation = false)
                    Log.i("AstraDrop", "compress(decoded): ${item.name} ${w}x$h q=$quality ${item.size} -> ${out.length()} bytes in ${SystemClock.elapsedRealtime() - t0} ms")
                } finally {
                    bmp.recycle()
                }
            } else {
                val orientation = try {
                    cr.openInputStream(item.uri)?.use { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) } ?: 1
                } catch (_: Exception) { 1 }
                val icc = if (item.mime.contains("jpeg") || item.mime.contains("jpg"))
                    cr.openInputStream(item.uri)?.use { iccSegments(it) } ?: emptyList()
                else emptyList()
                try {
                    val w = dec.width
                    val h = dec.height
                    val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
                    var strip = dec.decodeRegion(Rect(0, 0, w, minOf(STRIP, h)), opts) ?: return null
                    val cs = strip.colorSpace
                    if (icc.isEmpty() && cs != null && !cs.isSrgb) {
                        opts.inPreferredColorSpace = ColorSpace.get(ColorSpace.Named.SRGB)
                        strip.recycle()
                        strip = dec.decodeRegion(Rect(0, 0, w, minOf(STRIP, h)), opts) ?: return null
                    }
                    val raw = ByteBuffer.allocate(w * STRIP * 4)
                    val px = IntArray(w * STRIP)
                    out.outputStream().buffered(1 shl 20).use { os ->
                        val enc = JpegStripEncoder(os, w, h, quality, orientation, icc)
                        var y = 0
                        try {
                            while (y < h) {
                                if (stopNow) { out.delete(); return null }
                                val n = minOf(STRIP, h - y)
                                if (y > 0) {
                                    strip.recycle()
                                    strip = dec.decodeRegion(Rect(0, y, w, y + n), opts) ?: return null
                                }
                                raw.clear()
                                raw.limit(strip.byteCount)
                                strip.copyPixelsToBuffer(raw)
                                val a = raw.array()
                                val sw = strip.width
                                val rb = strip.rowBytes
                                for (r in 0 until n) for (x in 0 until w) {
                                    val o = r * rb + minOf(x, sw - 1) * 4
                                    px[r * w + x] = (0xFF shl 24) or ((a[o].toInt() and 0xFF) shl 16) or
                                        ((a[o + 1].toInt() and 0xFF) shl 8) or (a[o + 2].toInt() and 0xFF)
                                }
                                var r = 0
                                while (r < n) {
                                    if (stopNow) { out.delete(); return null }
                                    val k = minOf(CHUNK, n - r)
                                    enc.addRows(px, k, r)
                                    r += k
                                    prog.done = (y + r).toFloat() / h
                                }
                                y += n
                            }
                        } finally {
                            strip.recycle()
                        }
                    }
                    ExifCopy.copy(ctx, item.uri, out)
                    Log.i("AstraDrop", "compress: ${item.name} ${w}x$h q=$quality ${item.size} -> ${out.length()} bytes in ${SystemClock.elapsedRealtime() - t0} ms")
                } finally {
                    dec.recycle()
                }
            }
        } catch (t: Throwable) {
            Log.w("AstraDrop", "compress failed for ${item.name}", t)
            out.delete()
            return null
        }
        val done = if (item.size in 1..out.length()) {
            // already as small as it gets: keep the original, just mark it
            out.delete()
            item.copy(compressed = true)
        } else {
            SharedItem(
                item.id, Uri.fromFile(out), name, "image/jpeg", out.length(),
                orig = item.orig ?: item.uri, origMime = item.origMime ?: item.mime, compressed = true, relPath = item.relPath,
            )
        }
        return done
    }

    /** Called when an item stops being shared: drops its compressed copy and kept original. */
    fun forget(item: SharedItem) {
        val o = originals.remove(item.id)
        val v = variants.remove(item.id)
        Devices.all().forEach { it.choice.remove(item.id) }
        if (o != null && o.uri != item.uri) dropFile(o)
        if (v != null && v.uri != item.uri && v.uri != o?.uri) dropFile(v)
        dropFile(item)
    }

    /** Nothing is shared any more (the files themselves go with the cache). */
    fun reset() {
        originals.clear()
        variants.clear()
    }

    /** Deletes a file this app made (converted/compressed copies); never the user's own. */
    internal fun dropFile(item: SharedItem) {
        if (item.orig != null && item.uri.scheme == "file") item.uri.path?.let { File(it).delete() }
    }

    /** The APP2 "ICC_PROFILE" segments of a JPEG, each as raw bytes including its marker. */
    private fun iccSegments(input: InputStream): List<ByteArray> {
        val s = DataInputStream(input.buffered())
        if (s.readUnsignedShort() != 0xFFD8) return emptyList()
        val out = mutableListOf<ByteArray>()
        while (true) {
            val marker = s.readUnsignedShort()
            if (marker and 0xFF00 != 0xFF00 || marker == 0xFFDA || marker == 0xFFD9) break
            val len = s.readUnsignedShort()
            if (len < 2) break
            val body = ByteArray(len - 2)
            s.readFully(body)
            if (marker == 0xFFE2 && body.size > 12 && String(body, 0, 11, Charsets.ISO_8859_1) == "ICC_PROFILE") {
                out += byteArrayOf(0xFF.toByte(), 0xE2.toByte(), (len shr 8).toByte(), len.toByte()) + body
            }
            if (marker in 0xFFC0..0xFFCF && marker != 0xFFC4 && marker != 0xFFCC) break // frame header: no APP segments follow
        }
        return out
    }
}
