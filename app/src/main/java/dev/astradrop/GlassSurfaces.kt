package dev.astradrop

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import java.util.WeakHashMap

/**
 * Liquid glass for every surface in TapDrop (AGSL, API 33+), shared with SolCube.
 *
 * Each pane is a slab of glass with a rounded bevel along its edge:
 *  - it shows the GlassBackdrop wallpaper behind it, blurred more the deeper it is nested
 *    (10 / 17 / 24 dp for levels 0 / 1 / 2, like stacked frosted panes); nested panes also get
 *    their parents' tint; in dark mode bright things behind the glass are toned down so text
 *    on it stays readable;
 *  - inside the bevel the backdrop is refracted outwards (with a touch of chromatic split), so the
 *    edge looks thick and curved;
 *  - a crisp rim, brightest along the bottom and top edges, plus a soft band of light just
 *    inside it (matched to the OriginOS control centre with a laptop prototype);
 *  - filled buttons drop a soft shadow outside their outline; the big cards on the wallpaper
 *    have none (small cards get theirs from FloatingCardHost).
 * Pop-ups have no GlassBackdrop: there the pane is a translucent tint over the window blur.
 * Panes re-draw whenever their view moves on screen (scrolling, sections opening above them).
 */
/** How much rounder every corner is than the sizes written in the code (24 dp cards → 30 dp). */
const val ROUND = 1.25f

class LiquidGlass(
    radius: Float,
    private val dark: Boolean,
    private val density: Float,
    /** 0 = on the backdrop, 1 = inside a card, 2 = inside a small card. */
    private val level: Int = 0,
    /** Own tint (straight ARGB). Null = clear glass for this level. */
    tint: Int? = null,
    /** Highlight strength multiplier (lower for filled buttons). */
    shine: Float = 1f,
    /** Soft shadow outside the outline (nested panes only, never level 0). Small cards get
     *  theirs from FloatingCardHost and the chevron badges from their elevation, so it's off by default. */
    shadow: Boolean = false,
    /** Soft coloured halo around the pane (0 = none), e.g. the glowing gold buttons. */
    halo: Int = 0,
    /** Thin coloured rim on the outline (0 = none). */
    stroke: Int = 0,
    /** Top-corner radius (defaults to [radius] for uniform corners). */
    topRadius: Float = Float.NaN,
) : Drawable() {
    /** The corners as drawn: all a little rounder ([ROUND]); a top set larger than the rest (the top cards) keeps its size. */
    private val radius: Float = radius * ROUND
    private val topRadius: Float = if (topRadius.isNaN() || topRadius <= radius) this.radius else topRadius
    /** Corner radii, for a stand-in pane of the same shape (CardMorph). */
    val cornerRadius: Float get() = radius
    val cornerTop: Float get() = topRadius
    /** Skips drawing (CardMorph records a card's content without its pane). */
    var suppressed = false

    private val haloPaint = if (halo == 0) null else Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = halo
        maskFilter = BlurMaskFilter(9f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val strokePaint = if (stroke == 0) null else Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = stroke; style = Paint.Style.STROKE; strokeWidth = 1.2f * density
    }

    private val shader = RuntimeShader(SRC)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()
    private val path = Path()
    private val radii = FloatArray(8)
    private val shadowPath = Path()
    private val loc = IntArray(2)
    private val cloc = IntArray(2)
    private val tintColor = tint ?: clearTint(level, dark)
    private val fallbackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val a = if (tint != null && Color.alpha(tint) > 200) 255
        else Color.alpha(tintColor).coerceAtLeast(if (dark) 115 else 135)
        color = Color.argb(a, Color.red(tintColor), Color.green(tintColor), Color.blue(tintColor))
    }
    private val shadowOn = shadow
    private val shadowDy = when {
        level == 0 -> 5f * density
        level == 1 -> 2f * density
        else -> 1.5f * density
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        val filled = tint != null && Color.alpha(tint) > 200
        color = when {
            level == 0 -> Color.argb(if (dark) 128 else 40, if (dark) 0 else 40, if (dark) 0 else 30, if (dark) 0 else 20)
            dark -> Color.argb(if (level == 1) 102 else 77, 0, 0, 0)
            filled -> Color.argb(31, 40, 30, 20)
            else -> Color.argb(if (level == 1) 20 else 15, 60, 45, 30)
        }
        val blurR = when {
            level == 0 -> 11f
            level == 1 -> 7f
            else -> 4.5f
        }
        maskFilter = BlurMaskFilter(blurR * density, BlurMaskFilter.Blur.NORMAL)
    }
    private val shadowRect = RectF()

    init {
        // parents' clear tints, already "baked into" what this pane sees behind it
        var under = 0f
        for (l in 0 until level) under = 1f - (1f - under) * (1f - Color.alpha(clearTint(l, dark)) / 255f)
        shader.setFloatUniform("underA", under)
        val uc = clearTint(0, dark)
        shader.setFloatUniform("underC", Color.red(uc) / 255f, Color.green(uc) / 255f, Color.blue(uc) / 255f)
        shader.setFloatUniform("tint", Color.red(tintColor) / 255f, Color.green(tintColor) / 255f,
            Color.blue(tintColor) / 255f, Color.alpha(tintColor) / 255f)
        shader.setFloatUniform("blurDp", GlassBackdrop.LEVEL_BLUR[level.coerceIn(0, 2)])
        // numbers matched against OriginOS screenshots with a laptop prototype (control centre tiles)
        shader.setFloatUniform("sat", 1.15f)
        shader.setFloatUniform("tame", if (dark) 0.45f else 0f)
        shader.setFloatUniform("rimA", (if (dark) 0.55f else 0.85f) * shine)
        shader.setFloatUniform("rimSide", if (dark) 0.18f else 0.40f)
        shader.setFloatUniform("rimW", 1f * density)
        shader.setFloatUniform("bandA", (if (dark) 0.075f else 0.10f) * shine)
        shader.setFloatUniform("bandW", 1.7f * density)
    }

    override fun onBoundsChange(bounds: Rect) {
        rect.set(0f, 0f, bounds.width().toFloat(), bounds.height().toFloat())
        val rTop = minOf(topRadius, rect.width() / 2, rect.height() / 2)
        val rBot = minOf(radius, rect.width() / 2, rect.height() / 2)
        radii[0] = rTop; radii[1] = rTop
        radii[2] = rTop; radii[3] = rTop
        radii[4] = rBot; radii[5] = rBot
        radii[6] = rBot; radii[7] = rBot
        path.reset()
        path.addRoundRect(rect, radii, Path.Direction.CW)
        shader.setFloatUniform("size", rect.width(), rect.height())
        shader.setFloatUniform("radius", radius)
        shader.setFloatUniform("topRadius", topRadius)
        shader.setFloatUniform("bevel", 14f * density)
        shader.setFloatUniform("refr", 10f * density)
    }

    // ---- Lite (slow GPU): plain frosted glass, no per-pixel shader. The top pane shows the pre-blurred
    // wallpaper as a bitmap at its place on screen; panes inside it only add their tint (what's behind
    // them is already frosted); a thin light rim stands in for the refracting edge.
    private var liteOx = 0f
    private var liteOy = 0f
    private var liteBmp: Bitmap? = null
    private var liteShader: BitmapShader? = null
    private val liteMatrix = android.graphics.Matrix()
    private val litePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val liteTint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tintColor }
    private val liteRim = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeWidth = density
        color = Color.argb(((if (dark) 0.22f else 0.45f) * shine * 255).toInt().coerceIn(0, 255), 255, 255, 255)
    }
    private val liteBase = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        // dark glass tames the bright wallpaper behind it a little (what the full shader's "tame" does)
        color = if (dark) Color.argb(46, 0, 0, 0) else Color.argb(20, 255, 255, 255)
    }

    private fun drawLite(canvas: Canvas, wall: GlassBackdrop) {
        if (level == 0) {
            val bmp = wall.liteBitmap(level)
            if (bmp != null && wall.width > 0) {
                if (liteBmp !== bmp) {
                    liteBmp = bmp
                    liteShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply { filterMode = BitmapShader.FILTER_MODE_LINEAR }
                }
                val k = wall.width / bmp.width.toFloat()
                liteMatrix.setScale(k, k)
                liteMatrix.postTranslate(-liteOx, -(liteOy + wall.liteShift()))
                liteShader!!.setLocalMatrix(liteMatrix)
                litePaint.shader = liteShader
                canvas.drawPath(path, litePaint)
                canvas.drawPath(path, liteBase)
            } else canvas.drawPath(path, fallbackPaint)
        }
        canvas.drawPath(path, liteTint)
        val i = liteRim.strokeWidth / 2
        canvas.save()
        canvas.clipPath(path)
        canvas.drawPath(path, liteRim)
        canvas.restore()
    }

    private fun host(): View? {
        var cb: Any? = callback
        while (cb is Drawable) cb = cb.callback
        return cb as? View
    }

    override fun draw(canvas: Canvas) {
        if (rect.isEmpty || suppressed) return
        val b = bounds
        canvas.save()
        canvas.translate(b.left.toFloat(), b.top.toFloat())
        if (!canvas.isHardwareAccelerated) {
            canvas.drawPath(path, fallbackPaint)
            canvas.restore()
            return
        }

        // The shadow lies outside the outline. If the parent clips its children, all that's left of
        // it is the bit inside the view's rectangle around the rounded corners, cut off square:
        // faint dark corners on every chip. Only draw it where it can show whole.
        val parentClips = (host()?.parent as? android.view.ViewGroup)?.clipChildren != false
        if (shadowOn && !parentClips) {
            canvas.save()
            canvas.clipOutPath(path)
            shadowRect.set(rect); shadowRect.offset(0f, shadowDy)
            if (topRadius == radius) {
                val r = minOf(radius, rect.width() / 2, rect.height() / 2)
                canvas.drawRoundRect(shadowRect, r, r, shadowPaint)
            } else {
                shadowPath.reset()
                shadowPath.addRoundRect(shadowRect, radii, Path.Direction.CW)
                canvas.drawPath(shadowPath, shadowPaint)
            }
            canvas.restore()
        }
        if (haloPaint != null) Glow.request(host())
        if (haloPaint != null && !parentClips) {
            canvas.save()
            canvas.clipOutPath(path)
            canvas.drawPath(path, haloPaint)
            canvas.restore()
        }

        val view = host()
        var sees = 0f
        var liteWall: GlassBackdrop? = null
        if (view != null) {
            track(view)
            val content = view.rootView.findViewById<View>(android.R.id.content)
            val wall = content?.let { findBackdrop(it) }
            if (content != null && wall != null && wall.width > 0) {
                wall.register(view)
                view.getLocationOnScreen(loc)
                content.getLocationOnScreen(cloc)
                if (Lite.on) {
                    liteWall = wall
                    liteOx = (loc[0] - cloc[0] + b.left).toFloat()
                    liteOy = (loc[1] - cloc[1] + b.top).toFloat()
                } else {
                    wall.applyWall(shader)
                    shader.setFloatUniform("origin", (loc[0] - cloc[0] + b.left).toFloat(), (loc[1] - cloc[1] + b.top).toFloat())
                }
                sees = 1f
            } else {
                val overlay = OverlayBackdrop.forView(view)
                if (overlay != null) {
                    view.getLocationOnScreen(loc)
                    overlay.applyOverlay(shader)
                    shader.setFloatUniform(
                        "origin",
                        (loc[0] - overlay.screenX + b.left).toFloat(),
                        (loc[1] - overlay.screenY + b.top).toFloat(),
                    )
                    sees = 1f
                }
            }
        }
        if (liteWall != null) drawLite(canvas, liteWall) else {
            if (sees == 0f) { GlassBackdrop.applyNone(shader); shader.setFloatUniform("origin", 0f, 0f) }
            shader.setFloatUniform("hasBd", sees)
            shader.setFloatUniform("frost", 0f)
            paint.shader = shader
            canvas.drawRect(rect, paint)
        }
        strokePaint?.let { sp ->
            val rTop = minOf(topRadius, rect.width() / 2, rect.height() / 2)
            val rBot = minOf(radius, rect.width() / 2, rect.height() / 2)
            val i = sp.strokeWidth / 2
            if (rTop == rBot) {
                canvas.drawRoundRect(rect.left + i, rect.top + i, rect.right - i, rect.bottom - i, rBot - i, rBot - i, sp)
            } else {
                shadowRect.set(rect.left + i, rect.top + i, rect.right - i, rect.bottom - i)
                val itop = (rTop - i).coerceAtLeast(0f)
                val ibot = (rBot - i).coerceAtLeast(0f)
                shadowPath.reset()
                shadowPath.addRoundRect(shadowRect, floatArrayOf(itop, itop, itop, itop, ibot, ibot, ibot, ibot), Path.Direction.CW)
                canvas.drawPath(shadowPath, sp)
            }
        }
        canvas.restore()
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = PixelFormat.TRANSLUCENT

    companion object {
        /** Clear glass tint per nesting level: white by day, smoky near-black by night. */
        fun clearTint(level: Int, dark: Boolean): Int = if (dark) when (level) {
            0 -> Color.argb(77, 0x15, 0x16, 0x1C)
            1 -> Color.argb(46, 0x15, 0x16, 0x1C)
            else -> Color.argb(41, 0x15, 0x16, 0x1C)
        } else when (level) {
            0 -> Color.argb(77, 255, 255, 255)
            1 -> Color.argb(41, 255, 255, 255)
            else -> Color.argb(56, 255, 255, 255)
        }

        /** Liquid glass tint for floating menus and pop-ups: lets refracted screen colours shine through while keeping text legible. */
        fun popupTint(dark: Boolean): Int =
            if (dark) Color.argb(122, 0x15, 0x16, 0x1C) else Color.argb(145, 255, 253, 249)

        /** Screens built on a GlassBackdrop: content → FrameLayout → [GlassBackdrop, …]. */
        private fun findBackdrop(content: View): GlassBackdrop? {
            val frame = (content as? ViewGroup)?.getChildAt(0) as? ViewGroup ?: return null
            return if (frame.childCount > 0) frame.getChildAt(0) as? GlassBackdrop else null
        }

        private val tracked = WeakHashMap<View, Boolean>()

        /** Re-draws [view] whenever its position on screen changes. */
        private fun track(view: View) {
            if (tracked.containsKey(view)) return
            tracked[view] = true
            val last = IntArray(2).also { view.getLocationOnScreen(it) }
            val now = IntArray(2)
            val listener = ViewTreeObserver.OnPreDrawListener {
                if (view.isShown) {
                    view.getLocationOnScreen(now)
                    if (now[0] != last[0] || now[1] != last[1]) {
                        last[0] = now[0]; last[1] = now[1]
                        view.invalidate()
                    }
                }
                true
            }
            if (view.isAttachedToWindow) view.viewTreeObserver.addOnPreDrawListener(listener)
            view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                override fun onViewAttachedToWindow(v: View) { v.viewTreeObserver.addOnPreDrawListener(listener) }
                override fun onViewDetachedFromWindow(v: View) { v.viewTreeObserver.removeOnPreDrawListener(listener) }
            })
        }

        private const val SRC = GlassBackdrop.WALL + """
uniform float2 size;
uniform float radius;
uniform float topRadius;
uniform float2 origin;
uniform float hasBd;
uniform float underA;
uniform float3 underC;
uniform float4 tint;
uniform float blurDp;
uniform float bevel;
uniform float refr;
uniform float sat;
uniform float tame;
uniform float rimA;
uniform float rimSide;
uniform float rimW;
uniform float bandA;
uniform float bandW;
uniform float frost;

float sdRR(float2 p, float2 b, float rTop, float rBot) {
    float r = p.y < 0.0 ? rTop : rBot;
    float2 q = abs(p) - b + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

half4 main(float2 fc) {
    float2 b = size * 0.5;
    float2 p = fc - b;
    float rTop = min(topRadius, min(b.x, b.y));
    float rBot = min(radius, min(b.x, b.y));
    float d = sdRR(p, b, rTop, rBot);
    float cov = clamp(0.5 - d, 0.0, 1.0);
    if (cov <= 0.0) return half4(0.0);

    // Interior fast path: deeper than the bevel and the rim/band glow, those add nothing (bevel
    // ends at depth == bevel; the band is < 0.1 % beyond 7 bandW, the rim far sooner), so skip the
    // edge normal, the refraction and the glow. Most of every pane is interior.
    float depth0 = -d;
    if (frost > 0.5 || depth0 > max(bevel, 7.0 * bandW) + 1.0) {
        float4 Q = float4(0.0);
        if (hasBd > 0.5) {
            float3 base = wall(origin + fc, blurDp);
            float l = dot(base, float3(0.2126, 0.7152, 0.0722));
            base = clamp(mix(float3(l), base, sat), 0.0, 1.0);
            base *= 1.0 - tame * l;
            base = mix(base, underC, underA);
            Q = float4(base, 1.0);
        }
        Q = Q * (1.0 - tint.a) + float4(tint.rgb * tint.a, tint.a);
        if (frost > 0.5) { float hh = clamp(rimA * 0.7 * exp(-depth0 / rimW) + bandA * exp(-depth0 / bandW), 0.0, 1.0); Q = Q * (1.0 - hh) + float4(hh); }
        return half4(Q * cov);
    }

    float2 g = float2(sdRR(p + float2(1.0, 0.0), b, rTop, rBot) - sdRR(p - float2(1.0, 0.0), b, rTop, rBot),
                      sdRR(p + float2(0.0, 1.0), b, rTop, rBot) - sdRR(p - float2(0.0, 1.0), b, rTop, rBot));
    float2 n = g / max(length(g), 0.0001);
    float depth = max(-d, 0.0);
    float edge = 1.0 - clamp(depth / bevel, 0.0, 1.0);   // 1 at the rim, 0 on the flat top
    float k = edge * edge * edge;

    float4 P = float4(0.0);
    if (hasBd > 0.5) {
        float2 cp = origin + fc;
        float2 dv = n * refr * k;                          // the curved edge bends in what lies beyond it
        float3 base = wall(cp + dv, blurDp);
        if (k > 0.002) base = float3(base.r, wall(cp + dv * 1.12, blurDp).g, wall(cp + dv * 1.24, blurDp).b);
        float l = dot(base, float3(0.2126, 0.7152, 0.0722));
        base = clamp(mix(float3(l), base, sat), 0.0, 1.0);
        base *= 1.0 - tame * l;                            // dark glass tames bright things behind it
        base = mix(base, underC, underA);
        P = float4(base, 1.0);
    }
    P = P * (1.0 - tint.a) + float4(tint.rgb * tint.a, tint.a);

    // crisp rim (strongest along the bottom, then the top) plus a soft band of light inside it
    float dir = (rimSide + (1.0 - rimSide) * n.y * n.y) * (n.y > 0.0 ? 1.0 : 0.8);
    float rim = rimA * dir * exp(-pow(depth / rimW, 1.6));
    float band = bandA * exp(-depth / bandW);
    float h = clamp(rim + band, 0.0, 1.0);
    P = P * (1.0 - h) + float4(h);
    return half4(P * cov);
}
"""
    }
}

/**
 * The gold glow around filled controls lies outside their bounds. Any container that clips its
 * children cuts it off square, so the first time a glowing control draws, its containers (up to
 * the scroll view, which must keep clipping) stop clipping.
 */
object Glow {
    private val done = java.util.Collections.newSetFromMap(WeakHashMap<View, Boolean>())

    fun hostOf(d: Drawable): View? {
        var cb: Any? = d.callback
        while (cb is Drawable) cb = cb.callback
        return cb as? View
    }

    /** Call from draw(); does the work once per view, after the current frame. */
    fun request(v: View?) {
        if (v == null || !done.add(v)) return
        v.post { unclip(v) }
    }

    fun unclip(v: View) {
        var p = v.parent
        var n = 0
        while (p is ViewGroup && p !is android.widget.ScrollView && p !is android.widget.HorizontalScrollView && n < 10) {
            // Re-set even when already false: setClipChildren only pushes the flag to the children
            // that exist at the time, so children added later still clip their own drawing.
            p.clipChildren = true
            p.clipChildren = false
            p.clipToPadding = false
            p.invalidate()
            if (p.id == android.R.id.content) break
            p = p.parent
            n++
        }
        v.invalidate()
    }
}

/**
 * Blurred snapshot of the host Activity's content behind a Dialog or PopupWindow, so LiquidGlass
 * inside separate pop-up windows refracts and frosts real screen colors rather than drawing flat tint.
 */
class OverlayBackdrop private constructor(
    val screenX: Int,
    val screenY: Int,
    private val widthPx: Float,
    private val heightPx: Float,
    private val smallW: Float,
    private val smallH: Float,
    private val s1: BitmapShader,
    private val s2: BitmapShader,
) {
    fun applyOverlay(s: RuntimeShader) {
        s.setFloatUniform("wReady", 1f)
        s.setInputShader("w0", s1)
        s.setInputShader("w1", s1)
        s.setInputShader("w2", s2)
        s.setInputShader("w3", s2)
        s.setFloatUniform("wFullW", smallW)
        s.setFloatUniform("wSmallW", smallW)
        s.setFloatUniform("wSmallSize", smallW, smallH)
        s.setFloatUniform("wWidth", widthPx)
        s.setFloatUniform("wScreen", widthPx, heightPx)
        s.setFloatUniform("wOverlay", 1f)
        s.setFloatUniform("wScroll", 0f)
        s.setFloatUniform("wOff", 0f)
        s.setFloatUniform("wDens", 1f)
        s.setFloatUniform("wT", 0f)
        s.setFloatUniform("wDark", 0f)
        s.setFloatUniform("wBase", 0f, 0f, 0f)
    }

    companion object {
        private val attached = WeakHashMap<View, OverlayBackdrop>()

        fun forView(view: View?): OverlayBackdrop? {
            var v: View? = view
            while (v != null) {
                attached[v]?.let { return it }
                v = v.parent as? View
            }
            return null
        }

        fun attach(popupRoot: View, ctx: Context, strongBlur: Boolean): OverlayBackdrop? {
            val act = findActivity(ctx) ?: return null
            val content = act.window?.decorView?.findViewById<View>(android.R.id.content) ?: return null
            val w = content.width
            val h = content.height
            if (w <= 0 || h <= 0) return null
            return runCatching {
                val scale = 4
                val sw = (w / scale).coerceAtLeast(1)
                val sh = (h / scale).coerceAtLeast(1)
                val base = Bitmap.createBitmap(sw, sh, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(base)
                canvas.scale(sw.toFloat() / w, sh.toFloat() / h)
                content.draw(canvas)
                val dens = act.resources.displayMetrics.density.coerceAtLeast(1f)
                val pxPerDp = dens / scale
                val r1 = ((if (strongBlur) 26f else 20f) / 2f * 0.85f * pxPerDp).toInt().coerceAtLeast(2)
                val r2 = ((if (strongBlur) 34f else 28f) / 2f * 0.85f * pxPerDp).toInt().coerceAtLeast(r1 + 1)
                val b1 = GlassBackdrop.blurred(base, r1)
                val b2 = GlassBackdrop.blurred(base, r2)
                base.recycle()
                val s1 = BitmapShader(b1, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
                val s2 = BitmapShader(b2, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
                    filterMode = BitmapShader.FILTER_MODE_LINEAR
                }
                val loc = IntArray(2)
                content.getLocationOnScreen(loc)
                OverlayBackdrop(loc[0], loc[1], w.toFloat(), h.toFloat(), sw.toFloat(), sh.toFloat(), s1, s2).also {
                    attached[popupRoot] = it
                }
            }.getOrNull()
        }

        private fun findActivity(ctx: Context): Activity? {
            var c: Context? = ctx
            var guard = 0
            while (c is ContextWrapper && guard < 12) {
                if (c is Activity) return c
                c = c.baseContext
                guard++
            }
            return c as? Activity
        }
    }
}
