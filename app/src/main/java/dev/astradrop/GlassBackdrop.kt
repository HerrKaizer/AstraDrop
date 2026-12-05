package dev.astradrop

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import java.util.Collections
import java.util.WeakHashMap
import kotlin.concurrent.thread

/**
 * Wallpaper behind TapDrop (same system as SolCube, own pictures): a photo for light and one for
 * dark mode spanning the screen width, moving at 30 % of the scroll speed, breathing slowly for a
 * few seconds after the screen opens, with a band of light drifting across it and a soft fade
 * behind the title. Glass panes evaluate the same function (see LiquidGlass) on pre-blurred
 * copies: the deeper the pane, the more it blurs.
 */
class GlassBackdrop(context: Context) : View(context) {
    private val dark = Look.isDark(context)
    private val density = resources.displayMetrics.density
    private val shader = RuntimeShader(SRC)
    private val paint = Paint()
    private val glass = Collections.newSetFromMap(WeakHashMap<View, Boolean>())
    private val visRect = android.graphics.Rect()
    private var set: Wall? = null

    /** Seconds; continues across launches so the light isn't always in the same place. */
    private var time = ((SystemClock.elapsedRealtime() / 1000.0) % 3600.0).toFloat()
    private var parallax = 0f
    private var lastScroll = 0

    private var running = false
    private var lastFrame = 0L
    // The drift plays for SWAY_NS after the screen opens or comes back, then slows and stops;
    // a still screen draws nothing, so the GPU can rest.
    private var swayStart = 0L

    private val frame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!running) return
            if (lastFrame == 0L) lastFrame = now
            if (swayStart == 0L) swayStart = now
            val dt = now - lastFrame
            if (dt >= 15_000_000L) {
                lastFrame = now
                val left = (SWAY_NS - (now - swayStart)) / SLOW_NS.toFloat()
                if (left <= 0f) { running = false; refresh(); return }
                val speed = left.coerceAtMost(1f).let { it * it * (3 - 2 * it) }
                time += (dt / 1e9f).coerceAtMost(0.1f) * speed
                refresh()
            }
            Choreographer.getInstance().postFrameCallback(this)
        }
    }

    init {
        load(context.applicationContext, dark) { if (isAttachedToWindow) { set = it; setScroll(lastScroll); refresh() } }
        set = cache[dark]
    }

    // ---- Lite (slow GPU): a still photo, drawn as a plain bitmap; frosted panes use the blurred copies.
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val fadePaint = Paint()
    private var fadeH = 0

    /** The soft fade behind the title, which the full shader draws itself. */
    private fun drawTitleFade(c: Canvas) {
        val h = (200f * density).toInt()
        if (fadeH != h) {
            fadeH = h
            val top = if (dark) Color.argb(115, 0, 0, 0) else Color.argb(77, 0xF4, 0xEE, 0xE6)
            val clear = if (dark) Color.argb(0, 0, 0, 0) else Color.argb(0, 0xF4, 0xEE, 0xE6)
            fadePaint.shader = android.graphics.LinearGradient(0f, 50f * density, 0f, h.toFloat(), top, clear, Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, 0f, width.toFloat(), h.toFloat(), fadePaint)
    }

    /** Blurred wallpaper for a frosted pane at glass [level]; it spans this view's width. */
    fun liteBitmap(level: Int): Bitmap? = (set ?: cache[dark])?.small?.getOrNull(level.coerceIn(0, 2))
    /** How far down the photo the top of this view is (no parallax in Lite). */
    fun liteShift(): Float = OFF_DP * density


    /** Glass panes that show this wallpaper re-draw with it. */
    fun register(v: View) { glass.add(v) }

    private var range = 0

    /** Called with the screen's scroll position. On long pages the wallpaper moves slower, so it
     *  keeps moving all the way down and reaches its bottom exactly at the end of the page. */
    fun setScroll(y: Int, sv: android.view.ViewGroup? = null) {
        lastScroll = y
        if (Lite.on) { if (parallax != 0f) { parallax = 0f; refresh() }; return }   // weak GPU: the wallpaper stays put
        if (sv != null && sv.childCount > 0) range = (sv.getChildAt(0).height - sv.height).coerceAtLeast(0)
        val w = set
        val max = if (w != null && width > 0)
            (width.toFloat() * w.full.height / w.full.width - OFF_DP * density - height).coerceAtLeast(0f) else 0f
        val k = if (range > 0) minOf(PARALLAX, max / range) else PARALLAX
        val p = (y * k).coerceAtMost(max)
        if (p != parallax) { parallax = p; refresh() }
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); setScroll(lastScroll) }

    private fun refresh() {
        invalidate()
        // only panes that are on screen
        for (v in glass.toList()) if (v.isShown && v.getGlobalVisibleRect(visRect)) v.invalidate()
    }

    /** Sets the wallpaper uniforms on [s] (backdrop or glass shader). */
    fun applyWall(s: RuntimeShader) {
        val w = set ?: cache[dark]
        s.setFloatUniform("wReady", if (w != null) 1f else 0f)
        val any = w ?: placeholder
        s.setInputShader("w0", any.s0); s.setInputShader("w1", any.s1)
        s.setInputShader("w2", any.s2); s.setInputShader("w3", any.s3)
        s.setFloatUniform("wFullW", any.full.width.toFloat())
        s.setFloatUniform("wSmallW", any.small[0].width.toFloat())
        s.setFloatUniform("wSmallSize", any.small[0].width.toFloat(), any.small[0].height.toFloat())
        s.setFloatUniform("wWidth", width.coerceAtLeast(1).toFloat())
        s.setFloatUniform("wScreen", width.coerceAtLeast(1).toFloat(), height.coerceAtLeast(1).toFloat())
        s.setFloatUniform("wOverlay", 0f)
        s.setFloatUniform("wScroll", parallax)
        s.setFloatUniform("wOff", OFF_DP * density)
        s.setFloatUniform("wDens", density)
        s.setFloatUniform("wT", time)
        s.setFloatUniform("wDark", if (dark) 1f else 0f)
        val b = if (dark) DARK_BASE else LIGHT_BASE
        s.setFloatUniform("wBase", Color.red(b) / 255f, Color.green(b) / 255f, Color.blue(b) / 255f)
    }

    override fun onDraw(canvas: Canvas) {
        if (set == null) set = cache[dark]
        if (!canvas.isHardwareAccelerated || Lite.on) {
            canvas.drawColor(if (dark) DARK_BASE else LIGHT_BASE)
            val w = set
            if (w != null && width > 0 && height > 0) {
                val bm = w.full
                val srcH = (height * bm.width / width.toFloat()).toInt().coerceAtLeast(1)
                val srcTop = ((parallax + OFF_DP * density) * bm.width / width.toFloat()).toInt()
                    .coerceIn(0, (bm.height - srcH).coerceAtLeast(0))
                val srcRect = android.graphics.Rect(0, srcTop, bm.width, (srcTop + srcH).coerceAtMost(bm.height))
                val dstRect = android.graphics.Rect(0, 0, width, height)
                canvas.drawBitmap(bm, srcRect, dstRect, bmpPaint)
            }
            if (Lite.on) drawTitleFade(canvas)
            return
        }
        applyWall(shader)
        paint.shader = shader
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
    }

    private fun updateRunning() {
        // paused while a pop-up has focus: the window behind it would otherwise be re-drawn and
        // re-blurred under the pop-up every frame
        val want = isAttachedToWindow && windowVisibility == VISIBLE && hasWindowFocus() && ValueAnimator.areAnimatorsEnabled() && !Lite.on
        if (want == running) return
        running = want
        lastFrame = 0L
        swayStart = 0L   // each time the screen comes back, the drift plays again
        if (want) Choreographer.getInstance().postFrameCallback(frame)
        else Choreographer.getInstance().removeFrameCallback(frame)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (set == null) set = cache[dark]
        updateRunning()
    }
    override fun onDetachedFromWindow() {
        running = false
        Choreographer.getInstance().removeFrameCallback(frame)
        super.onDetachedFromWindow()
    }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); updateRunning() }
    override fun onWindowFocusChanged(hasFocus: Boolean) { super.onWindowFocusChanged(hasFocus); updateRunning() }

    /** The photo plus copies blurred for glass levels 0/1/2, as shaders in bitmap-pixel space. */
    private class Wall(val full: Bitmap, val small: List<Bitmap>) {
        val s0 = smooth(full)
        val s1 = smooth(small[0])
        val s2 = smooth(small[1])
        val s3 = smooth(small[2])
        private fun smooth(b: Bitmap) = BitmapShader(b, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            .apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
    }

    companion object {
        const val PARALLAX = 0.3f
        /** How far down the photo the top of the screen starts. */
        private const val OFF_DP = 0f
        /** Blur (dp) seen through glass at nesting level 0, 1, 2. */
        val LEVEL_BLUR = floatArrayOf(10f, 17f, 24f)
        const val SWAY_NS = 6_000_000_000L
        const val SLOW_NS = 1_500_000_000L
        private const val SMALL = 4                       // blurred copies are 1/4 size
        private val DARK_BASE = Color.rgb(0x0A, 0x07, 0x04)
        private val LIGHT_BASE = Color.rgb(0xEE, 0xE6, 0xDA)

        private val cache = HashMap<Boolean, Wall>()
        private val loading = HashSet<Boolean>()
        private val waiting = HashMap<Boolean, MutableList<(Wall) -> Unit>>()
        private val main = Handler(Looper.getMainLooper())
        private val placeholder by lazy {
            val one = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
            Wall(one, listOf(one, one, one))
        }

        /** For glass with no backdrop behind it: the shader still needs its inputs set. */
        fun applyNone(s: RuntimeShader) {
            s.setFloatUniform("wReady", 0f)
            s.setInputShader("w0", placeholder.s0); s.setInputShader("w1", placeholder.s1)
            s.setInputShader("w2", placeholder.s2); s.setInputShader("w3", placeholder.s3)
            s.setFloatUniform("wFullW", 1f)
            s.setFloatUniform("wSmallW", 1f)
            s.setFloatUniform("wSmallSize", 1f, 1f)
            s.setFloatUniform("wWidth", 1f)
            s.setFloatUniform("wScreen", 1f, 1f)
            s.setFloatUniform("wOverlay", 0f)
            s.setFloatUniform("wScroll", 0f)
            s.setFloatUniform("wOff", 0f)
            s.setFloatUniform("wDens", 1f)
            s.setFloatUniform("wT", 0f)
            s.setFloatUniform("wDark", 0f)
            s.setFloatUniform("wBase", 0f, 0f, 0f)
        }

        /** Called from App.onCreate: the wallpaper for the current theme starts decoding right away. */
        fun preload(ctx: Context) {
            val dark = Look.isDark(ctx)
            main.post { load(ctx.applicationContext, dark) {} }
        }

        private fun load(ctx: Context, dark: Boolean, done: (Wall) -> Unit) {
            cache[dark]?.let { return }
            waiting.getOrPut(dark) { mutableListOf() }.add(done)
            if (!loading.add(dark)) return
            val dm = ctx.resources.displayMetrics
            val screenDp = minOf(dm.widthPixels, dm.heightPixels) / dm.density
            thread(name = "astradrop-wallpaper") {
                val resId = if (dark) R.drawable.wall_dark else R.drawable.wall_light
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeResource(ctx.resources, resId, bounds)
                var sample = 1
                val maxW = dm.widthPixels.coerceAtLeast(1)
                val maxH = dm.heightPixels.coerceAtLeast(1)
                while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) sample *= 2
                val opts = BitmapFactory.Options().apply {
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                    inSampleSize = sample
                }
                val full = BitmapFactory.decodeResource(ctx.resources, resId, opts)
                val sw = (full.width / SMALL).coerceAtLeast(1)
                val sh = (full.height / SMALL).coerceAtLeast(1)
                val base = Bitmap.createScaledBitmap(full, sw, sh, true)
                val pxPerDp = sw / screenDp
                // the blurred copies are made once per wallpaper/screen size and kept on disk
                val radii = LEVEL_BLUR.map { blur -> (blur / 2f * 0.85f * pxPerDp).toInt().coerceAtLeast(1) }
                val stamp = runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).lastUpdateTime }.getOrDefault(0L)
                val dir = java.io.File(ctx.cacheDir.parentFile, "wall").apply { mkdirs() }
                val small = radii.mapIndexed { i, r ->
                    val f = java.io.File(dir, "${if (dark) "d" else "l"}_${sw}x${sh}_r${r}_$stamp.png")
                    f.takeIf { it.exists() }?.let { runCatching { BitmapFactory.decodeFile(it.path, BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }) }.getOrNull() }
                        ?: blurred(base, r).also { b ->
                            if (i == 0) dir.listFiles()?.forEach { o -> if (!o.name.endsWith("_$stamp.png")) o.delete() }
                            runCatching { java.io.FileOutputStream(f).use { b.compress(Bitmap.CompressFormat.PNG, 100, it) } }
                        }
                }
                base.recycle()
                full.prepareToDraw()
                val w = Wall(full, small)
                main.post {
                    cache[dark] = w
                    loading.remove(dark)
                    waiting.remove(dark)?.forEach { it(w) }
                }
            }
        }

        /** Three box-blur passes each way ≈ a gaussian with sigma ≈ [r]. */
        internal fun blurred(src: Bitmap, r: Int): Bitmap {
            val w = src.width
            val h = src.height
            var a = IntArray(w * h).also { src.getPixels(it, 0, w, 0, 0, w, h) }
            var b = IntArray(w * h)
            repeat(3) {
                box(a, b, w, h, r, true); val t = a; a = b; b = t
                box(a, b, w, h, r, false); val u = a; a = b; b = u
            }
            return Bitmap.createBitmap(a, w, h, Bitmap.Config.ARGB_8888)
        }

        private fun box(src: IntArray, dst: IntArray, w: Int, h: Int, r: Int, horiz: Boolean) {
            val n = if (horiz) w else h
            val m = if (horiz) h else w
            val div = 2 * r + 1
            for (j in 0 until m) {
                fun at(i: Int) = src[if (horiz) j * w + i.coerceIn(0, n - 1) else i.coerceIn(0, n - 1) * w + j]
                var sr = 0; var sg = 0; var sb = 0
                for (i in -r..r) { val c = at(i); sr += (c shr 16) and 255; sg += (c shr 8) and 255; sb += c and 255 }
                for (i in 0 until n) {
                    dst[if (horiz) j * w + i else i * w + j] = (0xFF shl 24) or ((sr / div) shl 16) or ((sg / div) shl 8) or (sb / div)
                    val add = at(i + r + 1)
                    val rem = at(i - r)
                    sr += ((add shr 16) and 255) - ((rem shr 16) and 255)
                    sg += ((add shr 8) and 255) - ((rem shr 8) and 255)
                    sb += (add and 255) - (rem and 255)
                }
            }
        }

        /** Wallpaper function shared by the backdrop and the glass. cp = content px, blur in dp. */
        const val WALL = """
uniform shader w0;
uniform shader w1;
uniform shader w2;
uniform shader w3;
uniform float wReady;
uniform float wFullW;
uniform float wSmallW;
uniform float2 wSmallSize;
uniform float wWidth;
uniform float2 wScreen;
uniform float wOverlay;
uniform float wScroll;
uniform float wOff;
uniform float wDens;
uniform float wT;
uniform float wDark;
uniform float3 wBase;

float3 wall(float2 cp, float blur) {
    if (wOverlay > 0.5) {
        float2 uv = clamp(cp / max(wScreen, float2(1.0)), 0.0, 1.0) * wSmallSize;
        return blur < 13.5 ? w1.eval(uv).rgb : w2.eval(uv).rgb;
    }
    // position on the photo, in units of its width (it spans the screen width)
    float2 u = float2(cp.x, cp.y + wScroll + wOff) / wWidth;
    float t = wT;
    // the whole picture breathes and drifts very slowly (cropped a little so the edges never show)
    float s = 0.92 - 0.008 * (0.5 + 0.5 * sin(t * 0.07));
    u = (u - float2(0.5, 1.2)) * s + float2(0.5 + 0.004 * sin(t * 0.05), 1.2 + 0.01 * sin(t * 0.04));
    float3 c = wBase;
    if (wReady > 0.5) {
        if (blur < 5.0) c = w0.eval(u * wFullW).rgb;
        else if (blur < 13.5) c = w1.eval(u * wSmallW).rgb;
        else if (blur < 20.5) c = w2.eval(u * wSmallW).rgb;
        else c = w3.eval(u * wSmallW).rgb;
    }
    // a broad, slow band of light drifting diagonally across; it catches the lit forms more than the background
    float sw = fract(t / 30.0) * 3.2 - 1.1;
    float v = u.x * 0.55 + (u.y - wOff / wWidth) * 0.3 - sw;
    float l = dot(c, float3(0.2126, 0.7152, 0.0722));
    float3 lc = wDark > 0.5 ? float3(1.0, 0.906, 0.76) : float3(1.0);
    c += lc * exp(-v * v / 0.04) * l * l * (wDark > 0.5 ? 0.16 : 0.10);
    // soft fade behind the title (screen space)
    float k = smoothstep(200.0, 50.0, cp.y / wDens);
    c = wDark > 0.5 ? c * (1.0 - 0.45 * k) : mix(c, float3(0.957, 0.933, 0.902), 0.30 * k);
    return clamp(c, 0.0, 1.0);
}
"""

        private const val SRC = WALL + """
half4 main(float2 fc) {
    float3 c = wall(fc, 0.0);
    float n = fract(sin(dot(fc, float2(12.9898, 78.233))) * 43758.5453) - 0.5;   // dither against banding
    return half4(half3(c + n / 255.0), 1.0);
}
"""
    }
}
