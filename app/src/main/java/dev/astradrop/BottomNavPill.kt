package dev.astradrop

import android.content.Context
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderEffect
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.Typeface
import android.util.TypedValue
import android.view.Choreographer
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.tanh

data class BottomTab(val key: String, val label: String, val icon: Int)

/**
 * Shared live-blurred Liquid Glass bar renderer used by [BottomNavPill] and [FloatingGlassBar].
 * Records the live backdrop + scrolled content behind the floating bar into a RenderNode, blurs it,
 * and applies the refracted beveled edge shader.
 */
internal class LiveGlassLayer(
    private val host: View,
    private val dark: Boolean,
    private val d: Float,
    private val maxRadiusPx: Float,
) {
    private val padRefr = (16f * d).toInt()
    private val outerGlass = LiquidGlass(maxRadiusPx, dark, d, level = 0).apply { callback = host }
    private var backdropSources: () -> List<View> = { emptyList() }
    private val liveBlurNode = RenderNode("liveGlassBar")
    private val shader = RuntimeShader(LIQUID_BAR_SRC).apply {
        val barTint = if (dark) Color.argb(82, 0x18, 0x14, 0x0F) else Color.argb(98, 255, 252, 246)
        setFloatUniform("radius", maxRadiusPx)
        setFloatUniform("offset", padRefr.toFloat())
        setFloatUniform(
            "tint",
            Color.red(barTint) / 255f,
            Color.green(barTint) / 255f,
            Color.blue(barTint) / 255f,
            Color.alpha(barTint) / 255f,
        )
        setFloatUniform("bevel", 14f * d)
        setFloatUniform("refr", 11f * d)
        setFloatUniform("sat", 1.22f)
        setFloatUniform("tame", if (dark) 0.30f else 0f)
        setFloatUniform("rimA", if (dark) 0.65f else 0.90f)
        setFloatUniform("rimSide", if (dark) 0.22f else 0.42f)
        setFloatUniform("rimW", 1.15f * d)
        setFloatUniform("bandA", if (dark) 0.09f else 0.12f)
        setFloatUniform("bandW", 1.9f * d)
        if (dark) setFloatUniform("rimTint", 1f, 0.949f, 0.839f, 1f)
        else setFloatUniform("rimTint", 1f, 1f, 1f, 1f)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(if (dark) 115 else 38, 0, 0, 0)
        maskFilter = BlurMaskFilter(12f * d, BlurMaskFilter.Blur.NORMAL)
    }
    private val shadowRect = RectF()
    private var recording = false
    private var dirty = true
    private var lastL = Int.MIN_VALUE
    private var lastT = Int.MIN_VALUE
    private var lastW = -1
    private var lastH = -1

    fun setBackdropSources(sources: () -> List<View>) {
        backdropSources = sources
        invalidate()
    }

    fun invalidate() {
        dirty = true
        host.invalidate()
    }

    fun onSizeChanged(w: Int, h: Int) {
        dirty = true
        if (w > 0 && h > 0) {
            val r = minOf(maxRadiusPx, h * 0.5f)
            shader.setFloatUniform("size", w.toFloat(), h.toFloat())
            shader.setFloatUniform("radius", r)
            shader.setFloatUniform("offset", padRefr.toFloat())
            val blur = RenderEffect.createBlurEffect(14f * d, 14f * d, Shader.TileMode.CLAMP)
            val glass = RenderEffect.createRuntimeShaderEffect(shader, "src")
            liveBlurNode.setRenderEffect(RenderEffect.createChainEffect(glass, blur))
        }
    }

    fun draw(canvas: Canvas) {
        val w = host.width
        val h = host.height
        if (recording || w <= 0 || h <= 0) return
        Glow.request(host)
        val r = minOf(maxRadiusPx, h * 0.5f)
        shadowRect.set(0f, 3f * d, w.toFloat(), h.toFloat() + 3f * d)
        canvas.drawRoundRect(shadowRect, r, r, shadowPaint)

        val sources = if (canvas.isHardwareAccelerated && !dev.astradrop.Lite.on) backdropSources() else emptyList()
        if (sources.isNotEmpty()) {
            val nodeW = w + padRefr * 2
            val nodeH = h + padRefr * 2
            if (dirty || !liveBlurNode.hasDisplayList() ||
                host.left != lastL || host.top != lastT || nodeW != lastW || nodeH != lastH
            ) {
                liveBlurNode.setPosition(0, 0, nodeW, nodeH)
                val rc = liveBlurNode.beginRecording(nodeW, nodeH)
                recording = true
                try {
                    rc.translate(-(host.left - padRefr).toFloat(), -(host.top - padRefr).toFloat())
                    for (src in sources) {
                        if (src.isShown) {
                            rc.save()
                            rc.translate(src.left.toFloat(), src.top.toFloat())
                            src.draw(rc)
                            rc.restore()
                        }
                    }
                } finally {
                    recording = false
                    liveBlurNode.endRecording()
                }
                lastL = host.left
                lastT = host.top
                lastW = nodeW
                lastH = nodeH
                dirty = false
            }
            canvas.save()
            canvas.translate(-padRefr.toFloat(), -padRefr.toFloat())
            canvas.drawRenderNode(liveBlurNode)
            canvas.restore()
        } else {
            outerGlass.setBounds(0, 0, w, h)
            outerGlass.draw(canvas)
        }
    }

    companion object {
        const val LIQUID_BAR_SRC = """
uniform shader src;
uniform float2 size;
uniform float radius;
uniform float offset;
uniform float4 tint;
uniform float bevel;
uniform float refr;
uniform float sat;
uniform float tame;
uniform float rimA;
uniform float rimSide;
uniform float rimW;
uniform float bandA;
uniform float bandW;
uniform float4 rimTint;

float sdRR(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r);
    return length(max(q, float2(0.0))) + min(max(q.x, q.y), 0.0) - r;
}

float3 sampleSrc(float2 cp) {
    half4 c = src.eval(cp);
    float3 rgb = float3(c.rgb);
    if (c.a > 0.001) rgb /= c.a;
    return clamp(rgb, 0.0, 1.0);
}

half4 main(float2 fc) {
    float2 localFc = fc - float2(offset);
    float2 b = size * 0.5;
    float2 p = localFc - b;
    float r = min(radius, min(b.x, b.y));
    float d = sdRR(p, b, r);
    float cov = clamp(0.5 - d, 0.0, 1.0);
    if (cov <= 0.0) return half4(0.0);

    float depth = max(-d, 0.0);
    float edge = 1.0 - clamp(depth / bevel, 0.0, 1.0);
    float k = edge * edge * edge;

    float2 g = float2(sdRR(p + float2(1.0, 0.0), b, r) - sdRR(p - float2(1.0, 0.0), b, r),
                      sdRR(p + float2(0.0, 1.0), b, r) - sdRR(p - float2(0.0, 1.0), b, r));
    float2 n = g / max(length(g), 0.0001);
    float2 dv = n * refr * k;

    float3 base = sampleSrc(fc + dv);
    if (k > 0.002) {
        base = float3(base.r, sampleSrc(fc + dv * 1.12).g, sampleSrc(fc + dv * 1.24).b);
    }
    float l = dot(base, float3(0.2126, 0.7152, 0.0722));
    base = clamp(mix(float3(l), base, sat), 0.0, 1.0);
    base *= 1.0 - tame * l;

    float4 P = float4(base, 1.0);
    P = P * (1.0 - tint.a) + float4(tint.rgb * tint.a, tint.a);

    float dir = (rimSide + (1.0 - rimSide) * n.y * n.y) * (n.y > 0.0 ? 1.0 : 0.8);
    float rim = rimA * dir * exp(-pow(depth / rimW, 1.6));
    float band = bandA * exp(-depth / bandW);
    float h = clamp(rim + band, 0.0, 1.0);
    P = P * (1.0 - h) + float4(rimTint.rgb * h, h);
    return half4(P * cov);
}
"""
    }
}

/** Pinned floating Liquid Glass container for selection action buttons that wraps cleanly and stays visible on scroll. */
class FloatingGlassBar(ctx: Context, dark: Boolean) : FrameLayout(ctx) {
    private val d = resources.displayMetrics.density
    private val layer = LiveGlassLayer(this, dark, d, 26f * d)

    init {
        setWillNotDraw(false)
        clipChildren = false
        clipToPadding = false
    }

    fun setBackdropSources(sources: () -> List<View>) = layer.setBackdropSources(sources)
    fun invalidateBackdrop() = layer.invalidate()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        layer.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layer.onSizeChanged(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        layer.draw(canvas)
    }
}

/**
 * SolCube's floating LiquidGlass bottom navigation pill bar with an animated, slideable glowing gold thumb.
 * Inactive tabs show icons; the active (or scrubbed) tab expands horizontally to show icon + label.
 */
class BottomNavPill(
    ctx: Context,
    private val p: Look.Palette,
    fontMedium: Typeface,
    private val dark: Boolean,
) : View(ctx) {

    companion object {
        const val ICON_SHARE = 0
        const val ICON_ANDROID = 1
        const val ICON_SETTINGS = 5

        private const val GEAR_STEPS = 72
        private val GEAR_X = FloatArray(GEAR_STEPS)
        private val GEAR_Y = FloatArray(GEAR_STEPS)

        init {
            val rMid = 9.1
            val rAmp = 1.4
            val k = 2.1
            val norm = tanh(k)
            for (i in 0 until GEAR_STEPS) {
                val theta = i * (2.0 * PI / GEAR_STEPS)
                val w = tanh(k * cos(6.0 * (theta + PI / 2.0))) / norm
                val r = rMid + rAmp * w
                GEAR_X[i] = (r * cos(theta)).toFloat()
                GEAR_Y[i] = (r * sin(theta)).toFloat()
            }
        }

        fun drawTabIcon(
            canvas: Canvas,
            icon: Int,
            cx: Float,
            cy: Float,
            boxPx: Float,
            @Suppress("UNUSED_PARAMETER") d: Float,
            strokePaint: Paint,
            fillPaint: Paint,
            path: Path,
            path2: Path,
            rect: RectF,
        ) {
            val u = boxPx / 24f
            when (icon) {
                ICON_SHARE -> {
                    val prevStroke = strokePaint.strokeWidth
                    // Left: Authentic Apple silhouette logo mapped from a 24x24 viewBox
                    val acx = cx - 11.4f * u
                    val sc = (boxPx * 0.78f) / 24f
                    fun px(v: Float) = acx + (v - 11.85f) * sc
                    fun py(v: Float) = cy + (v - 12f) * sc
                    path.reset()
                    path.moveTo(px(18.71f), py(19.5f))
                    path.cubicTo(px(17.88f), py(20.74f), px(17.0f), py(21.95f), px(15.66f), py(21.97f))
                    path.cubicTo(px(14.32f), py(22.0f), px(13.89f), py(21.18f), px(12.37f), py(21.18f))
                    path.cubicTo(px(10.84f), py(21.18f), px(10.37f), py(21.95f), px(9.1f), py(22.0f))
                    path.cubicTo(px(7.79f), py(22.05f), px(6.8f), py(20.68f), px(5.96f), py(19.47f))
                    path.cubicTo(px(4.25f), py(17.0f), px(2.94f), py(12.45f), px(4.7f), py(9.39f))
                    path.cubicTo(px(5.57f), py(7.87f), px(7.13f), py(6.91f), px(8.82f), py(6.88f))
                    path.cubicTo(px(10.1f), py(6.86f), px(11.32f), py(7.75f), px(12.11f), py(7.75f))
                    path.cubicTo(px(12.89f), py(7.75f), px(14.37f), py(6.68f), px(15.92f), py(6.84f))
                    path.cubicTo(px(16.57f), py(6.87f), px(18.39f), py(7.1f), px(19.56f), py(8.82f))
                    path.cubicTo(px(19.47f), py(8.88f), px(17.39f), py(10.1f), px(17.41f), py(12.63f))
                    path.cubicTo(px(17.44f), py(15.65f), px(20.06f), py(16.66f), px(20.09f), py(16.67f))
                    path.cubicTo(px(20.06f), py(16.74f), px(19.67f), py(18.11f), px(18.71f), py(19.5f))
                    path.close()

                    path.moveTo(px(13.0f), py(3.5f))
                    path.cubicTo(px(13.73f), py(2.67f), px(14.94f), py(2.04f), px(15.94f), py(2.0f))
                    path.cubicTo(px(16.07f), py(3.17f), px(15.6f), py(4.35f), px(14.9f), py(5.19f))
                    path.cubicTo(px(14.21f), py(6.04f), px(13.07f), py(6.7f), px(11.95f), py(6.61f))
                    path.cubicTo(px(11.8f), py(5.46f), px(12.36f), py(4.26f), px(13.0f), py(3.5f))
                    path.close()
                    canvas.drawPath(path, fillPaint)

                    // Center: '/' slash
                    val sx = cx + 0.4f * u
                    strokePaint.strokeWidth = 1.6f * u
                    canvas.drawLine(sx + 1.8f * u, cy - 7.5f * u, sx - 1.8f * u, cy + 7.5f * u, strokePaint)

                    // Right: Soft rounded monitor icon (screen + stand + base)
                    val mx = cx + 11.9f * u
                    strokePaint.strokeWidth = 1.85f * u
                    rect.set(mx - 6.6f * u, cy - 6.2f * u, mx + 6.6f * u, cy + 3.0f * u)
                    canvas.drawRoundRect(rect, 2.2f * u, 2.2f * u, strokePaint)
                    canvas.drawLine(mx, cy + 3.0f * u, mx, cy + 6.0f * u, strokePaint)
                    canvas.drawLine(mx - 3.6f * u, cy + 6.0f * u, mx + 3.6f * u, cy + 6.0f * u, strokePaint)
                    strokePaint.strokeWidth = prevStroke
                }
                ICON_ANDROID -> {
                    val prevStroke = strokePaint.strokeWidth
                    // Solo cute chubby full-figure Android mascot ("The Bot")
                    val ax = cx
                    val hr = 5.9f * u
                    val headH = 5.6f * u
                    val headBot = cy - 2.3f * u

                    path.reset()
                    rect.set(ax - hr, headBot - headH, ax + hr, headBot + headH)
                    path.arcTo(rect, 180f, 180f, true)
                    path.close()
                    path2.reset()
                    val eyeY = headBot - headH * 0.42f
                    val eyeDx = hr * 0.44f
                    val eyeR = 1.25f * u
                    path2.addCircle(ax - eyeDx, eyeY, eyeR, Path.Direction.CW)
                    path2.addCircle(ax + eyeDx, eyeY, eyeR, Path.Direction.CW)
                    path.op(path2, Path.Op.DIFFERENCE)
                    canvas.drawPath(path, fillPaint)

                    strokePaint.strokeWidth = 1.55f * u
                    canvas.drawLine(ax - hr * 0.40f, headBot - headH * 0.85f, ax - hr * 0.68f, headBot - headH * 1.32f, strokePaint)
                    canvas.drawLine(ax + hr * 0.40f, headBot - headH * 0.85f, ax + hr * 0.68f, headBot - headH * 1.32f, strokePaint)

                    val bodyTop = headBot + 0.9f * u
                    val bodyBot = cy + 6.9f * u
                    path2.reset()
                    rect.set(ax - hr, bodyTop, ax + hr, bodyBot)
                    val brTop = 0.9f * u
                    val brBot = 4.6f * u
                    path2.addRoundRect(
                        rect,
                        floatArrayOf(brTop, brTop, brTop, brTop, brBot, brBot, brBot, brBot),
                        Path.Direction.CW,
                    )
                    canvas.drawPath(path2, fillPaint)

                    val armW = 2.8f * u
                    val armGap = 0.85f * u
                    val armTop = bodyTop + 0.35f * u
                    val armBot = bodyBot - 1.5f * u
                    val armR = armW * 0.5f
                    rect.set(ax - hr - armGap - armW, armTop, ax - hr - armGap, armBot)
                    canvas.drawRoundRect(rect, armR, armR, fillPaint)
                    rect.set(ax + hr + armGap, armTop, ax + hr + armGap + armW, armBot)
                    canvas.drawRoundRect(rect, armR, armR, fillPaint)

                    val legW = 3.0f * u
                    val legTop = bodyBot - 1.9f * u
                    val legBot = cy + 10.0f * u
                    val legR = legW * 0.5f
                    val legDx = hr * 0.43f
                    rect.set(ax - legDx - legW * 0.5f, legTop, ax - legDx + legW * 0.5f, legBot)
                    canvas.drawRoundRect(rect, legR, legR, fillPaint)
                    rect.set(ax + legDx - legW * 0.5f, legTop, ax + legDx + legW * 0.5f, legBot)
                    canvas.drawRoundRect(rect, legR, legR, fillPaint)
                    strokePaint.strokeWidth = prevStroke
                }
                ICON_SETTINGS -> {
                    path.reset()
                    path.moveTo(cx + GEAR_X[0] * u, cy + GEAR_Y[0] * u)
                    for (i in 1 until GEAR_STEPS) {
                        path.lineTo(cx + GEAR_X[i] * u, cy + GEAR_Y[i] * u)
                    }
                    path.close()
                    path2.reset()
                    path2.addCircle(cx, cy, 4.0f * u, Path.Direction.CW)
                    path.op(path2, Path.Op.DIFFERENCE)
                    canvas.drawPath(path, fillPaint)
                }
            }
        }
    }

    private val d = resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(ctx).scaledTouchSlop

    private val pad = 5f * d
    private val outerRadius = 28f * d
    private val iconBox = 24f * d
    private val iconLabelGap = 6.5f * d
    private val minSlotW = 46f * d

    private fun iconWidth(icon: Int): Float = if (icon == ICON_SHARE) 40f * d else iconBox

    private val layer = LiveGlassLayer(this, dark, d, outerRadius)
    private val inactiveIconColor = if (dark) Color.rgb(0xD8, 0xC6, 0xA8) else Color.rgb(0x6B, 0x5D, 0x4A)

    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = p.fill
        if (p.halo != 0) setShadowLayer(8f * d, 0f, 0f, p.halo)
        else setShadowLayer(4f * d, 0f, 1.5f * d, alphaColor(Color.BLACK, if (dark) 0.45f else 0.18f))
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = if (p.fillStroke != 0) 1.2f * d else 1f * d
        color = if (p.fillStroke != 0) p.fillStroke else alphaColor(Color.WHITE, if (dark) 0.25f else 0.45f)
    }
    private val baseLabelPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 15f, resources.displayMetrics)
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = baseLabelPx
        typeface = fontMedium
        textAlign = Paint.Align.LEFT
    }
    private val iconPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.0f * d
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val iconFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private var tabs: List<BottomTab> = emptyList()
    private var labelWidths = FloatArray(0)
    private var expand = FloatArray(0)
    private var extra = FloatArray(0)
    private var slotMin = FloatArray(0)
    private var slotLeft = FloatArray(0)
    private var slotRight = FloatArray(0)

    private var activeIdx = 0
    private var pos = 0f
    private var onSelect: (Int) -> Unit = {}

    private var pressed = false
    private var lift = 0f
    private var lastShadowLift = -1f
    private var dragging = false
    private var downX = 0f
    private var lastTickIdx = 0

    private val shadowRect = RectF()
    private val thumbRect = RectF()
    private val iconRect = RectF()
    private val iconPath = Path()
    private val iconPath2 = Path()

    private var animRunning = false
    private var animLastNs = 0L
    private val animFrame = object : Choreographer.FrameCallback {
        override fun doFrame(now: Long) {
            if (!animRunning || !isAttachedToWindow || tabs.isEmpty()) {
                animRunning = false
                return
            }
            if (animLastNs == 0L) animLastNs = now
            val dt = ((now - animLastNs) / 1e9f).coerceIn(0.001f, 0.05f)
            animLastNs = now

            var more = false
            val targetLift = if (pressed || dragging) 1f else 0f
            val dl = targetLift - lift
            if (abs(dl) < 0.004f) {
                lift = targetLift
            } else {
                val la = 1f - exp(-dt * (if (targetLift > lift) 22f else 16f))
                lift += dl * la
                more = true
            }

            if (!dragging) {
                val a = 1f - exp(-dt * 18f)
                val targetPos = activeIdx.toFloat()
                val dp = targetPos - pos
                if (abs(dp) < 0.003f) {
                    pos = targetPos
                } else {
                    pos += dp * a
                    more = true
                }
                for (i in tabs.indices) {
                    val te = if (i == activeIdx) 1f else 0f
                    val de = te - expand[i]
                    if (abs(de) < 0.003f) {
                        expand[i] = te
                    } else {
                        expand[i] += de * a
                        more = true
                    }
                }
            }
            invalidate()
            if (more) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                animRunning = false
            }
        }
    }

    fun bind(tabs: List<BottomTab>, initialIndex: Int, onSelect: (Int) -> Unit) {
        this.tabs = tabs
        this.onSelect = onSelect
        val n = tabs.size
        labelWidths = FloatArray(n) { i -> labelPaint.measureText(tabs[i].label) }
        expand = FloatArray(n)
        extra = FloatArray(n)
        slotMin = FloatArray(n)
        slotLeft = FloatArray(n)
        slotRight = FloatArray(n)
        activeIdx = initialIndex.coerceIn(0, (n - 1).coerceAtLeast(0))
        pos = activeIdx.toFloat()
        if (n > 0) {
            expand[activeIdx] = 1f
            contentDescription = tabs[activeIdx].label
        }
        invalidate()
    }

    fun select(index: Int, notify: Boolean = false) {
        if (tabs.isEmpty()) return
        val next = index.coerceIn(0, tabs.lastIndex)
        val changed = next != activeIdx
        activeIdx = next
        contentDescription = tabs[next].label
        if (!isAttachedToWindow || !isLaidOut) {
            pos = next.toFloat()
            for (i in tabs.indices) expand[i] = if (i == next) 1f else 0f
            invalidate()
        } else {
            startAnim()
        }
        if (notify && changed) onSelect(next)
    }

    private fun startAnim() {
        if (!isAttachedToWindow) return
        if (!animRunning) {
            animRunning = true
            animLastNs = 0L
            Choreographer.getInstance().postFrameCallback(animFrame)
        }
    }

    private fun computeSlots() {
        val n = tabs.size
        if (n == 0 || width <= 0) return
        val trackLeft = pad
        val trackW = (width - 2f * pad).coerceAtLeast(1f)
        var totalBase = 0f
        var totalExtra = 0f
        for (i in 0 until n) {
            val minW = maxOf(minSlotW, iconWidth(tabs[i].icon) + 14f * d)
            slotMin[i] = minW
            totalBase += minW
            val e = expand[i] * (labelWidths[i] + iconLabelGap + 10f * d)
            extra[i] = e
            totalExtra += e
        }
        val rem = (trackW - totalBase).coerceAtLeast(0f)
        val evenSpare = if (rem > totalExtra) (rem - totalExtra) / n else 0f
        val extraScale = if (totalExtra > rem && totalExtra > 0f) rem / totalExtra else 1f
        val baseScale = if (totalBase > trackW && totalBase > 0f) trackW / totalBase else 1f
        var x = trackLeft
        for (i in 0 until n) {
            val w = slotMin[i] * baseScale + extra[i] * extraScale + evenSpare
            slotLeft[i] = x
            x += w
            slotRight[i] = if (i == n - 1) trackLeft + trackW else x
        }
    }

    fun preferredWidth(maxWidthPx: Int): Int {
        val n = tabs.size
        val minW = minOf((292f * d).toInt(), maxWidthPx)
        if (n == 0) return minW
        var baseSum = 0f
        var maxExpand = 0f
        for (i in 0 until n) {
            baseSum += maxOf(minSlotW, iconWidth(tabs[i].icon) + 14f * d)
            maxExpand = maxOf(maxExpand, labelWidths[i] + iconLabelGap + 14f * d)
        }
        val need = (2f * pad + baseSum + maxExpand + 12f * d).toInt()
        return need.coerceIn(minW, maxWidthPx)
    }

    fun setBackdropSources(sources: () -> List<View>) = layer.setBackdropSources(sources)

    fun invalidateBackdrop() = layer.invalidate()

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        layer.invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        layer.onSizeChanged(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        val n = tabs.size
        if (n == 0 || width <= 0 || height <= 0) return
        layer.draw(canvas)

        computeSlots()

        val i0 = floor(pos).toInt().coerceIn(0, n - 1)
        val i1 = (i0 + 1).coerceAtMost(n - 1)
        val frac = (pos - i0).coerceIn(0f, 1f)
        val thumbL = lerp(slotLeft[i0], slotLeft[i1], frac)
        val thumbR = lerp(slotRight[i0], slotRight[i1], frac)
        val thumbH = (height - 2f * pad).coerceAtLeast(1f)
        val extraY = 9f * d * lift
        val extraX = 3.5f * d * lift
        if (abs(lift - lastShadowLift) > 0.05f) {
            lastShadowLift = lift
            if (p.halo != 0) thumbPaint.setShadowLayer((8f + 3f * lift) * d, 0f, 0f, p.halo)
            else thumbPaint.setShadowLayer((4f + 2.5f * lift) * d, 0f, (1.5f + 1.5f * lift) * d,
                alphaColor(Color.BLACK, if (dark) 0.45f else 0.22f))
        }

        thumbRect.set(thumbL - extraX, pad - extraY, thumbR + extraX, pad + thumbH + extraY)
        val r = thumbRect.height() * 0.5f
        canvas.drawRoundRect(thumbRect, r, r, thumbPaint)
        val rimInset = rimPaint.strokeWidth * 0.5f
        thumbRect.inset(rimInset, rimInset)
        canvas.drawRoundRect(thumbRect, (r - rimInset).coerceAtLeast(0f), (r - rimInset).coerceAtLeast(0f), rimPaint)

        val cy = height * 0.5f

        for (i in 0 until n) {
            val sl = slotLeft[i]
            val sr = slotRight[i]
            val scx = (sl + sr) * 0.5f
            val t = expand[i].coerceIn(0f, 1f)
            val color = blendColor(inactiveIconColor, p.onAccent, t)
            val iw = iconWidth(tabs[i].icon)

            val availLbl = ((sr - sl) - iw - iconLabelGap - 10f * d).coerceAtLeast(1f)
            val lw = labelWidths[i]
            val fitScale = if (t > 0.9f && lw > availLbl) (availLbl / lw).coerceIn(0.65f, 1f) else 1f
            labelPaint.textSize = baseLabelPx * fitScale
            val fm = labelPaint.fontMetrics
            val baseline = cy - (fm.ascent + fm.descent) * 0.5f
            val shownLw = lw * fitScale

            val labelTotal = (iconLabelGap + shownLw) * t
            val iconCx = scx - labelTotal * 0.5f
            val itemScale = 1f + 0.06f * lift * t

            if (itemScale > 1.001f) {
                canvas.save()
                canvas.scale(itemScale, itemScale, scx, cy)
            }
            drawIcon(canvas, tabs[i].icon, iconCx, cy, color)

            val labelAlpha = ((t - 0.70f) / 0.30f).coerceIn(0f, 1f)
            if (labelAlpha > 0.01f) {
                labelPaint.color = alphaColor(color, labelAlpha)
                val labelX = iconCx + iw * 0.5f + iconLabelGap
                canvas.save()
                canvas.clipRect(sl - extraX, pad - extraY, sr + extraX, height - pad + extraY)
                canvas.drawText(tabs[i].label, labelX, baseline, labelPaint)
                canvas.restore()
            }
            if (itemScale > 1.001f) canvas.restore()
        }
        labelPaint.textSize = baseLabelPx
    }

    private fun drawIcon(canvas: Canvas, icon: Int, cx: Float, cy: Float, color: Int) {
        iconPaint.color = color
        iconFillPaint.color = color
        drawTabIcon(canvas, icon, cx, cy, iconBox, d, iconPaint, iconFillPaint, iconPath, iconPath2, iconRect)
    }

    private fun hitSlot(x: Float): Int {
        val n = tabs.size
        if (n <= 1 || width <= 0) return 0
        if (slotRight.size != n || slotRight[n - 1] <= 0f) computeSlots()
        for (i in 0 until n) {
            if (x <= slotRight[i] || i == n - 1) return i.coerceIn(0, n - 1)
        }
        return n - 1
    }

    override fun onTouchEvent(ev: MotionEvent): Boolean {
        val n = tabs.size
        if (n == 0 || width <= 0) return false
        val trackW = (width - 2f * pad).coerceAtLeast(1f)
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pressed = true
                downX = ev.x
                dragging = false
                val tapped = hitSlot(ev.x)
                if (tapped != activeIdx) {
                    activeIdx = tapped
                    lastTickIdx = tapped
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                    onSelect(tapped)
                } else {
                    lastTickIdx = activeIdx
                }
                startAnim()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && abs(ev.x - downX) > touchSlop) {
                    dragging = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                if (dragging) {
                    pressed = true
                    if (lift < 0.996f) startAnim()
                    pos = ((ev.x - pad) / trackW * n - 0.5f).coerceIn(0f, (n - 1).toFloat())
                    for (i in 0 until n) expand[i] = (1f - abs(pos - i)).coerceIn(0f, 1f)
                    val nearest = pos.roundToInt().coerceIn(0, n - 1)
                    if (nearest != lastTickIdx) {
                        lastTickIdx = nearest
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        activeIdx = nearest
                        onSelect(nearest)
                    }
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                pressed = false
                parent?.requestDisallowInterceptTouchEvent(false)
                if (ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                    dragging = false
                    startAnim()
                    return true
                }
                if (!dragging) {
                    startAnim()
                } else {
                    dragging = false
                    val target = pos.roundToInt().coerceIn(0, n - 1)
                    val changed = target != activeIdx
                    activeIdx = target
                    startAnim()
                    if (changed) onSelect(target)
                }
                return true
            }
        }
        return super.onTouchEvent(ev)
    }

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun alphaColor(c: Int, a: Float): Int = Color.argb(
        (Color.alpha(c) * a).toInt().coerceIn(0, 255),
        Color.red(c),
        Color.green(c),
        Color.blue(c),
    )

    private fun blendColor(a: Int, b: Int, t: Float): Int {
        val inv = 1f - t
        return Color.argb(
            (Color.alpha(a) * inv + Color.alpha(b) * t).toInt(),
            (Color.red(a) * inv + Color.red(b) * t).toInt(),
            (Color.green(a) * inv + Color.green(b) * t).toInt(),
            (Color.blue(a) * inv + Color.blue(b) * t).toInt(),
        )
    }

    override fun onDetachedFromWindow() {
        animRunning = false
        Choreographer.getInstance().removeFrameCallback(animFrame)
        super.onDetachedFromWindow()
    }
}
