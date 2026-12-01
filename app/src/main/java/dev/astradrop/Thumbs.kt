package dev.astradrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.util.concurrent.Executors

/** Puts thumbnails from [ThumbStore] into ImageViews, off the main thread, with a decoded-bitmap cache. */
class Thumbs(context: Context) {
    private val ctx = context.applicationContext
    private val pool = Executors.newFixedThreadPool(2)
    private val main = Handler(Looper.getMainLooper())
    private val durations = HashMap<String, Long>()
    private val videoTags = HashMap<String, String>()
    private val cacheKb = minOf(24 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 12).toInt().coerceAtLeast(4 * 1024))
    private val cache = object : LruCache<String, Bitmap>(cacheKb) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    fun clear() = cache.evictAll()

    fun load(uri: Uri, mime: String, target: ImageView, onMeta: ((Long, String) -> Unit)? = null) {
        val key = uri.toString()
        target.tag = key
        cache.get(key)?.let { bmp ->
            target.setImageBitmap(bmp)
            val dur = durations[key] ?: -1L
            val vt = videoTags[key].orEmpty()
            if (dur >= 0 || vt.isNotEmpty()) onMeta?.invoke(dur, vt)
            return
        }
        target.setImageDrawable(null)
        pool.execute {
            val t = ThumbStore.get(ctx, uri, mime)
            val bmp = t?.let { BitmapFactory.decodeByteArray(it.bytes, 0, it.bytes.size) }
            main.post {
                if (bmp != null) cache.put(key, bmp)
                val dur = t?.durationMs ?: -1L
                val vt = t?.videoTag.orEmpty()
                if (dur >= 0) durations[key] = dur
                if (vt.isNotEmpty()) videoTags[key] = vt
                if (target.tag == key) {
                    if (bmp != null) target.setImageBitmap(bmp)
                    if (dur >= 0 || vt.isNotEmpty()) onMeta?.invoke(dur, vt)
                }
            }
        }
    }
}
