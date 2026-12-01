package dev.astradrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Phone browsers can't show very big photos (a 200 MP camera shot renders as a
 * black slide), so the web viewer shows a screen-sized copy of big photos.
 * Downloads, sharing and ZIPs still hand out the full original.
 */
object Previews {
    /** Photos above this many pixels are shown as a preview in the viewer. */
    const val MAX_FULL_PIXELS = 16_000_000L
    const val MIME = "image/webp"
    private const val LONG_SIDE = 2048
    private const val KEEP = 16

    private val dims = ConcurrentHashMap<String, Long>()
    private val maxKeep = if (Runtime.getRuntime().maxMemory() < 256L * 1024 * 1024) 4 else KEEP
    private val cache = object : LinkedHashMap<String, ByteArray>(maxKeep, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ByteArray>?) = size > maxKeep
    }

    /** Width × height of an image (read from its header only), or -1 if unknown. */
    fun pixels(ctx: Context, uri: Uri): Long {
        if (dims.size > 500) dims.clear()
        return dims.getOrPut(uri.toString()) {
            try {
                val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, o) }
                if (o.outWidth > 0 && o.outHeight > 0) o.outWidth.toLong() * o.outHeight else -1L
            } catch (_: Exception) {
                -1L
            }
        }
    }

    fun clear() {
        dims.clear()
        synchronized(cache) { cache.clear() }
    }

    fun get(ctx: Context, uri: Uri): ByteArray? {
        val key = uri.toString()
        synchronized(cache) { cache[key]?.let { return it } }
        var bmp = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(ctx.contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val w = info.size.width
                val h = info.size.height
                val long = maxOf(w, h)
                if (long > LONG_SIDE) d.setTargetSize(w * LONG_SIDE / long, h * LONG_SIDE / long)
            }
        } catch (_: Throwable) {
            decodeScaledFactory(ctx, uri)
        } ?: decodeScaledFactory(ctx, uri) ?: return null
        return try {
            if (bmp.config == Bitmap.Config.HARDWARE || bmp.config == Bitmap.Config.ALPHA_8 || bmp.config == Bitmap.Config.RGBA_F16) {
                val sw = bmp.copy(Bitmap.Config.ARGB_8888, false)
                if (sw != null && sw !== bmp) {
                    bmp.recycle()
                    bmp = sw
                }
            }
            val bos = ByteArrayOutputStream()
            if (!bmp.compress(Bitmap.CompressFormat.WEBP_LOSSY, 82, bos) || bos.size() == 0) return null
            val bytes = bos.toByteArray()
            synchronized(cache) { cache[key] = bytes }
            bytes
        } finally {
            bmp.recycle()
        }
    }

    private fun decodeScaledFactory(ctx: Context, uri: Uri): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (w <= 0 || h <= 0) null else {
            var sample = 1
            while (maxOf(w / (sample * 2), h / (sample * 2)) >= LONG_SIDE) sample *= 2
            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
        }
    } catch (_: Throwable) {
        null
    }
}
