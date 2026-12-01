package dev.astradrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Size
import java.io.ByteArrayOutputStream
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/** A ready-made thumbnail: WebP bytes, video length (or -1), and optional video tag ("HDR", "AV1"). */
class Thumb(val bytes: ByteArray, val durationMs: Long, val mime: String = "image/webp", val videoTag: String = "")

/**
 * One thumbnail per file, shared by the app's grid and the web page. Thumbnails
 * are made in the background as soon as a file is added, so by the time an
 * iPhone opens the page they're already waiting in memory.
 */
object ThumbStore {
    private const val PX = 384
    private const val MAX_JOBS = 500
    private val pool = Executors.newFixedThreadPool(4)
    private val jobs = object : LinkedHashMap<String, Future<Thumb?>>(MAX_JOBS, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Future<Thumb?>>?): Boolean {
            if (size <= MAX_JOBS) return false
            eldest?.value?.cancel(false)
            return true
        }
    }

    fun prefetch(ctx: Context, uri: Uri, mime: String) {
        future(ctx.applicationContext, uri, mime)
    }

    /** Blocks until the thumbnail is ready (or gives up). Call off the main thread. */
    fun get(ctx: Context, uri: Uri, mime: String): Thumb? = try {
        future(ctx.applicationContext, uri, mime).get(30, TimeUnit.SECONDS)
    } catch (_: Exception) {
        null
    }

    fun forget(uri: Uri) {
        synchronized(jobs) { jobs.remove(uri.toString()) }?.cancel(false)
    }

    fun clear() = synchronized(jobs) {
        jobs.values.forEach { it.cancel(false) }
        jobs.clear()
    }

    private fun future(ctx: Context, uri: Uri, mime: String): Future<Thumb?> = synchronized(jobs) {
        val key = uri.toString()
        val existing = jobs[key]
        if (existing != null) {
            val failed = existing.isCancelled || (existing.isDone && runCatching { existing.get() }.getOrNull() == null)
            if (!failed) return existing
            jobs.remove(key)
        }
        pool.submit(Callable { make(ctx, uri, mime) }).also { jobs[key] = it }
    }

    /** Returns cached HDR/AV1 tag for a video if already probed, or "". */
    fun videoTag(uri: Uri): String {
        val f = synchronized(jobs) { jobs[uri.toString()] } ?: return ""
        return if (f.isDone) runCatching { f.get()?.videoTag }.getOrNull().orEmpty() else ""
    }

    /** Returns cached video duration in ms if already probed, or -1L. */
    fun durationMs(uri: Uri): Long {
        val f = synchronized(jobs) { jobs[uri.toString()] } ?: return -1L
        return if (f.isDone) runCatching { f.get()?.durationMs ?: -1L }.getOrDefault(-1L) else -1L
    }

    private fun make(ctx: Context, uri: Uri, mime: String): Thumb? {
        val isVideo = mime.startsWith("video/")
        var bmp: Bitmap? = try {
            ctx.contentResolver.loadThumbnail(uri, Size(PX, PX), null)
        } catch (_: Exception) {
            null
        }
        var dur = -1L
        var vTag = ""
        try {
            if (isVideo) {
                val r = MediaMetadataRetriever()
                var isHdr = false
                try {
                    r.setDataSource(ctx, uri)
                    dur = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: -1L
                    val ct = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_COLOR_TRANSFER)?.toIntOrNull() ?: 0
                    isHdr = ct == MediaFormat.COLOR_TRANSFER_ST2084 || ct == MediaFormat.COLOR_TRANSFER_HLG
                    if (bmp == null) bmp = r.getScaledFrameAtTime(-1, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, PX, PX)
                } finally {
                    r.release()
                }
                var isAv1 = false
                val ex = MediaExtractor()
                try {
                    ex.setDataSource(ctx, uri, null)
                    for (i in 0 until ex.trackCount) {
                        val tm = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                        if (tm.startsWith("video/av01", ignoreCase = true)) { isAv1 = true; break }
                    }
                } catch (_: Exception) {
                } finally {
                    runCatching { ex.release() }
                }
                vTag = listOfNotNull(if (isAv1) "AV1" else null, if (isHdr) "HDR" else null).joinToString(" ")
            } else if (bmp == null && mime.startsWith("image/")) {
                bmp = runCatching {
                    ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                        d.setTargetSampleSize(maxOf(1, minOf(info.size.width, info.size.height) / PX))
                        d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                    }
                }.getOrNull() ?: decodeScaledFactory(ctx, uri, PX)
            }
        } catch (_: Exception) {
        }
        var b = bmp ?: return null
        return try {
            if (b.config == Bitmap.Config.HARDWARE || b.config == Bitmap.Config.ALPHA_8 || b.config == Bitmap.Config.RGBA_F16) {
                val sw = b.copy(Bitmap.Config.ARGB_8888, false)
                if (sw != null && sw !== b) {
                    b.recycle()
                    b = sw
                }
            }
            val bos = ByteArrayOutputStream()
            var outMime = "image/webp"
            if (!b.compress(Bitmap.CompressFormat.WEBP_LOSSY, 74, bos) || bos.size() == 0) {
                bos.reset()
                if (!b.compress(Bitmap.CompressFormat.PNG, 100, bos) || bos.size() == 0) return null
                outMime = "image/png"
            }
            Thumb(bos.toByteArray(), dur, mime = outMime, videoTag = vTag)
        } finally {
            b.recycle()
        }
    }

    private fun decodeScaledFactory(ctx: Context, uri: Uri, targetPx: Int): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) return@runCatching null
        var sample = 1
        while (minOf(w / (sample * 2), h / (sample * 2)) >= targetPx) sample *= 2
        val opts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
    }.getOrNull()
}
