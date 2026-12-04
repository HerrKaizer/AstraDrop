package dev.astradrop

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.view.View
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Looping animations drawn in code for the tour and the Autopilot setup (no image assets, so they
 * follow the theme and stay sharp on any screen). Pre-caches shaders, arrays, and photo tile
 * bitmaps so animations run smoothly at high refresh rates without per-frame allocations.
 */
class TourDemo(ctx: Context, private val kind: Kind, private val p: Look.Palette) : View(ctx) {

    enum class Kind { SECTIONS, TAP, PAIRED, QUICKSHARE, SHARED_QUEUE, AUTO, DEV, WIRELESS, PAIR }

    private val d = resources.displayMetrics.density
    private val startNs = System.nanoTime()
    private val light = !Look.isDark(ctx)
    private val gold get() = if (light) p.link else p.accent
    private val ink = if (light) Color.rgb(0x2A, 0x24, 0x1C) else Color.rgb(0xF4, 0xEE, 0xE4)
    private val screenInk = Color.rgb(0xF4, 0xEE, 0xE4)
    private val bold = Look.font(ctx, 680)
    private val medium = Look.font(ctx, 560)

    private val period = when (kind) {
        Kind.SECTIONS -> 10.5f
        Kind.TAP -> 10.8f
        Kind.PAIRED -> 11.4f
        Kind.QUICKSHARE -> 6.8f
        Kind.SHARED_QUEUE -> 6.8f
        Kind.AUTO -> 6.0f
        Kind.DEV -> 5.2f
        Kind.WIRELESS -> 4.6f
        Kind.PAIR -> 6.0f
    }

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bmpPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    private val r1 = RectF()
    private val r2 = RectF()
    private val r3 = RectF()
    private val screenA = RectF()
    private val screenB = RectF()
    private val screenC = RectF()
    private val path = Path()
    private val path2 = Path()

    private val slotsA = IntArray(4) { -1 }
    private val slotsB = IntArray(4) { -1 }
    private val slotsC = IntArray(4) { -1 }

    private var bgGrad: LinearGradient? = null
    private var bgGlow: RadialGradient? = null

    // Pre-allocated mini BottomNavPill buffers (used by Kind.SECTIONS)
    private val miniIcons = intArrayOf(BottomNavPill.ICON_SHARE, BottomNavPill.ICON_ANDROID, BottomNavPill.ICON_SETTINGS)
    private val miniLabels = arrayOf(I18n.t("iPhone"), I18n.t("Android"), I18n.t("Settings"))
    private val miniLblW = FloatArray(3)
    private val miniBaseW = FloatArray(3)
    private val miniExpand = FloatArray(3)
    private val miniExtraW = FloatArray(3)
    private val miniSlotL = FloatArray(3)
    private val miniSlotR = FloatArray(3)

    // a sunset, the sea, green hills, lavender dusk: sky top, sky bottom, ground
    private val photos = arrayOf(
        intArrayOf(Color.rgb(0xFF, 0x9A, 0x5C), Color.rgb(0xFF, 0xD6, 0x8A), Color.rgb(0x6B, 0x3A, 0x2A)),
        intArrayOf(Color.rgb(0x4F, 0xA8, 0xD8), Color.rgb(0xB8, 0xE4, 0xF0), Color.rgb(0x1E, 0x5F, 0x8C)),
        intArrayOf(Color.rgb(0x8E, 0xC9, 0xF0), Color.rgb(0xE8, 0xF4, 0xD8), Color.rgb(0x4E, 0x8A, 0x3C)),
        intArrayOf(Color.rgb(0x7C, 0x6B, 0xC8), Color.rgb(0xF0, 0xB8, 0xC8), Color.rgb(0x3A, 0x2E, 0x5A)),
    )

    private val tileBmpSize = (56f * d).toInt().coerceIn(64, 160)
    private val photoBitmaps: Array<Bitmap> = Array(photos.size) { idx -> renderPhotoTile(idx, tileBmpSize) }

    init {
        text.typeface = medium
        text.textSize = 9.2f * d
        for (i in 0 until 3) {
            miniLblW[i] = text.measureText(miniLabels[i])
        }
        text.textAlign = Paint.Align.CENTER
    }

    private fun renderPhotoTile(kind: Int, px: Int): Bitmap {
        val col = photos[kind]
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val s = px.toFloat()
        val rect = RectF(0f, 0f, s, s)
        val clip = Path().apply { addRoundRect(rect, s * 0.18f, s * 0.18f, Path.Direction.CW) }
        val fp = Paint(Paint.ANTI_ALIAS_FLAG)
        val sp = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = max(1.5f, s * 0.045f)
            color = alpha(Color.WHITE, 0.5f)
        }
        c.save()
        c.clipPath(clip)
        fp.shader = LinearGradient(0f, 0f, 0f, s, col[0], col[1], Shader.TileMode.CLAMP)
        c.drawRect(rect, fp)
        fp.shader = null
        fp.color = alpha(Color.rgb(0xFF, 0xF4, 0xD8), 0.95f)
        c.drawCircle(s * 0.68f, s * 0.36f, s * 0.12f, fp)
        fp.color = col[2]
        val hill = Path().apply {
            moveTo(0f, s)
            lineTo(0f, s * 0.72f)
            quadTo(s * 0.35f, s * 0.48f, s * 0.62f, s * 0.7f)
            quadTo(s * 0.82f, s * 0.6f, s, s * 0.68f)
            lineTo(s, s)
            close()
        }
        c.drawPath(hill, fp)
        c.restore()
        val halfS = sp.strokeWidth * 0.5f
        rect.inset(halfS, halfS)
        c.drawRoundRect(rect, s * 0.18f, s * 0.18f, sp)
        return bmp
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        postInvalidateOnAnimation()
        if (w <= 0 || h <= 0) return
        val wf = w.toFloat()
        val hf = h.toFloat()
        bgGrad = LinearGradient(
            0f, 0f, 0f, hf,
            if (light) Color.rgb(0xFB, 0xF7, 0xF0) else Color.rgb(0x16, 0x13, 0x0F),
            if (light) Color.rgb(0xEC, 0xE3, 0xD5) else Color.rgb(0x08, 0x07, 0x06),
            Shader.TileMode.CLAMP,
        )
        bgGlow = RadialGradient(
            wf * 0.5f, hf * 0.55f, max(wf, hf) * 0.6f,
            intArrayOf(alpha(gold, 0.16f), Color.TRANSPARENT),
            null,
            Shader.TileMode.CLAMP,
        )
    }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) { if (isAttachedToWindow) postInvalidateOnAnimation(); return }
        val t = (((System.nanoTime() - startNs) / 1_000_000_000.0) % period.toDouble()).toFloat()

        r1.set(0f, 0f, w, h)
        fill.color = Color.BLACK
        fill.shader = bgGrad
        c.drawRoundRect(r1, 18 * d, 18 * d, fill)
        fill.shader = bgGlow
        c.drawRoundRect(r1, 18 * d, 18 * d, fill)
        fill.shader = null

        val a = smooth(seg(t, 0f, 0.28f)) * (1f - smooth(seg(t, period - 0.30f, period)))
        if (a < 0.995f) c.saveLayerAlpha(0f, 0f, w, h, (a * 255).toInt()) else c.save()
        // The settings phones carry readable text: when the card is short (long step text above it),
        // shrink the whole scene, text included, instead of only the phone.
        val minH = when (kind) { Kind.DEV, Kind.WIRELESS, Kind.PAIR -> 340 * d; else -> 0f }
        val k = if (minH > 0f && h < minH) h / minH else 1f
        if (k != 1f) c.scale(k, k)
        val sw = w / k
        val sh = h / k
        when (kind) {
            Kind.SECTIONS -> sections(c, sw, sh, t)
            Kind.TAP -> tap(c, sw, sh, t)
            Kind.PAIRED -> paired(c, sw, sh, t)
            Kind.QUICKSHARE -> quickShare(c, sw, sh, t)
            Kind.SHARED_QUEUE -> sharedQueue(c, sw, sh, t)
            Kind.AUTO -> auto(c, sw, sh, t)
            Kind.DEV -> dev(c, sw, sh, t)
            Kind.WIRELESS -> wireless(c, sw, sh, t)
            Kind.PAIR -> pair(c, sw, sh, t)
        }
        c.restore()
        if (isAttachedToWindow && isShown) postInvalidateOnAnimation()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        postInvalidateOnAnimation()
    }

    override fun onVisibilityAggregated(isVisible: Boolean) {
        super.onVisibilityAggregated(isVisible)
        if (isVisible) postInvalidateOnAnimation()
    }

    // ------------------------------------------------------------------ 1. three sections + live mini pill

    private fun sections(c: Canvas, w: Float, h: Float, t: Float) {
        val pillH = 28 * d
        val pillCy = h - 22 * d
        val stageTop = 10 * d
        val stageBot = pillCy - pillH * 0.5f - 8 * d
        val stageH = max(72 * d, stageBot - stageTop)
        val sy = stageTop + stageH * 0.5f - 8 * d
        val ph = min(stageH * 0.74f, w * 0.42f)
        val ly = sy + ph * 0.5f

        // Smooth pill thumb across 10.5s (~3.5s per section)
        val pos = when {
            t < 3.00f -> 0f
            t < 3.50f -> easeInOut(seg(t, 3.00f, 3.50f))
            t < 6.50f -> 1f
            t < 7.00f -> 1f + easeInOut(seg(t, 6.50f, 7.00f))
            else -> 2f
        }

        val slideDist = 14f * d

        // Scene 0 (0.0..3.5s): iPhone & Computer web sharing
        val a0 = 1f - smooth(seg(t, 2.95f, 3.45f))
        if (a0 > 0.01f) {
            if (a0 < 0.995f) c.saveLayerAlpha(0f, 0f, w, stageBot + 4 * d, (a0 * 255).toInt()) else c.save()
            val dx = -slideDist * (1f - a0)
            c.translate(dx, 0f)
            val and = android(c, w * 0.23f, sy, ph, screenA)
            val ios = iphone(c, w * 0.53f, sy, ph * 0.94f, screenB)
            val pc = laptop(c, w * 0.83f, sy + ph * 0.1f, ph * 0.5f, screenC)

            setSlots(slotsA, 0, 1, 2, -1)
            gridSlots(c, and, slotsA, 1f)

            val f1 = seg(t, 0.45f, 1.40f)
            setSlots(slotsB, if (t >= 1.40f) 0 else -1, -1, -1, -1)
            val pop0 = landingScale(seg(t, 1.40f, 1.72f))
            gridSlots(c, ios, slotsB, 1f, popSlot = 0, popScale = pop0)

            val f2 = seg(t, 1.15f, 2.10f)
            if (t >= 2.10f) {
                val popPc = landingScale(seg(t, 2.10f, 2.42f))
                val ps = min(pc.width(), pc.height()) * 0.58f * popPc
                fill.color = alpha(gold, 0.16f)
                c.drawCircle(pc.centerX(), pc.centerY() + 1 * d, ps * 0.72f, fill)
                photo(c, pc.centerX(), pc.centerY() + 1 * d, ps, 1, 1f, 0f)
            }

            if (f1 > 0f && f1 < 1f) {
                sendTileArc(c, cellX(and, 0), cellY(and, 0), cellX(ios, 0), cellY(ios, 0), cellSize(and), 0, f1, 1f, h * 0.14f)
            }
            if (f2 > 0f && f2 < 1f) {
                sendTileArc(c, cellX(and, 1), cellY(and, 1), pc.centerX(), pc.centerY() + 1 * d, cellSize(and), 1, f2, 1f, h * 0.16f)
            }
            deviceLabel(c, w * 0.23f, ly, "Android")
            deviceLabel(c, w * 0.53f, ly, "iPhone")
            deviceLabel(c, w * 0.83f, ly, "Computer")
            c.restore()
        }

        // Scene 1 (3.5..7.0s): Android native Quick Share discovery & transfer
        val in1 = smooth(seg(t, 3.05f, 3.55f))
        val out1 = smooth(seg(t, 6.45f, 6.95f))
        val a1 = in1 * (1f - out1)
        if (a1 > 0.01f) {
            if (a1 < 0.995f) c.saveLayerAlpha(0f, 0f, w, stageBot + 4 * d, (a1 * 255).toInt()) else c.save()
            val dx = slideDist * (1f - in1) - slideDist * out1
            c.translate(dx, 0f)
            val leftP = android(c, w * 0.29f, sy, ph, screenA)
            val rightP = android(c, w * 0.71f, sy, ph, screenB)

            setSlots(slotsA, 0, 1, -1, -1)
            gridSlots(c, leftP, slotsA, 1f)

            val sf0 = seg(t, 4.10f, 5.00f)
            val sf1 = seg(t, 4.75f, 5.65f)
            setSlots(slotsB, if (t >= 5.00f) 0 else -1, if (t >= 5.65f) 1 else -1, -1, -1)
            val popSlot = when {
                t >= 5.65f && t < 6.00f -> 1
                t >= 5.00f && t < 5.35f -> 0
                else -> -1
            }
            val popS = when (popSlot) {
                1 -> landingScale(seg(t, 5.65f, 5.97f))
                0 -> landingScale(seg(t, 5.00f, 5.32f))
                else -> 1f
            }
            gridSlots(c, rightP, slotsB, 1f, popSlot = popSlot, popScale = popS)

            // Smooth discovery radar waves fading out once sending begins
            val radarFade = 1f - smooth(seg(t, 4.20f, 4.80f))
            if (radarFade > 0.01f) {
                val lt = t - 3.05f
                for (k in 0..2) {
                    val rf = ((lt * 0.85f - k * 0.26f) % 1f + 1f) % 1f
                    stroke.color = alpha(gold, 0.72f * (1f - rf) * radarFade)
                    stroke.strokeWidth = 2f * d
                    val rr = 12 * d + rf * (rightP.left - leftP.right) * 0.88f
                    r2.set(leftP.right - rr, sy - rr, leftP.right + rr, sy + rr)
                    c.drawArc(r2, -32f, 64f, false, stroke)
                }
            }

            if (sf0 > 0f && sf0 < 1f) {
                sendTileArc(c, cellX(leftP, 0), cellY(leftP, 0), cellX(rightP, 0), cellY(rightP, 0), cellSize(leftP), 0, sf0, 1f, h * 0.13f)
            }
            if (sf1 > 0f && sf1 < 1f) {
                sendTileArc(c, cellX(leftP, 1), cellY(leftP, 1), cellX(rightP, 1), cellY(rightP, 1), cellSize(leftP), 1, sf1, 1f, h * 0.13f)
            }

            val ok = easeBack(seg(t, 5.65f, 6.00f))
            if (ok > 0.01f) {
                val cxOk = rightP.right - 2 * d
                val cyOk = rightP.top + 4 * d
                fill.color = alpha(p.ok, min(1f, ok))
                c.drawCircle(cxOk, cyOk, 8.5f * d * min(1.08f, ok), fill)
                check(c, cxOk, cyOk, 4f * d, Color.BLACK)
            }
            deviceLabel(c, w * 0.29f, ly, "Android")
            deviceLabel(c, w * 0.71f, ly, "Android")
            c.restore()
        }

        // Scene 2 (7.0..10.5s): Settings / Autopilot card switches
        val in2 = smooth(seg(t, 6.55f, 7.05f))
        if (in2 > 0.01f) {
            if (in2 < 0.995f) c.saveLayerAlpha(0f, 0f, w, stageBot + 4 * d, (in2 * 255).toInt()) else c.save()
            val dx = slideDist * (1f - in2)
            c.translate(dx, 0f)
            val cw = min(w * 0.72f, 212 * d)
            val ch = min(stageH * 0.84f, 108 * d)
            val cardTop = sy - ch * 0.5f
            r3.set(w * 0.5f - cw * 0.5f, cardTop, w * 0.5f + cw * 0.5f, cardTop + ch)
            fill.color = if (light) Color.argb(215, 255, 252, 246) else Color.argb(185, 0x22, 0x1D, 0x17)
            c.drawRoundRect(r3, 16 * d, 16 * d, fill)
            stroke.color = alpha(ink, if (light) 0.12f else 0.18f)
            stroke.strokeWidth = 1f * d
            c.drawRoundRect(r3, 16 * d, 16 * d, stroke)

            val rowH = ch / 3.4f
            for (i in 0 until 3) {
                val ry = r3.top + ch * (0.23f + i * 0.27f)
                val on = easeInOut(seg(t, 7.25f + i * 0.70f, 7.85f + i * 0.70f))
                val labelKey = when (i) { 0 -> "NFC"; 1 -> "Hotspot"; else -> "Wi-Fi" }
                miniSwitchRow(c, r3.left + 12 * d, ry, cw - 24 * d, rowH * 0.74f, labelKey, on)
            }
            c.restore()
        }

        // Animated mini BottomNavPill anchored at the bottom of the stage
        drawMiniNavPill(c, w * 0.5f, pillCy, min(w * 0.84f, 236 * d), pillH, pos)
    }

    private fun drawMiniNavPill(c: Canvas, cx: Float, cy: Float, pw: Float, ph: Float, pos: Float) {
        val pad = 3.5f * d
        r3.set(cx - pw * 0.5f, cy - ph * 0.5f, cx + pw * 0.5f, cy + ph * 0.5f)
        fill.color = if (light) Color.argb(200, 255, 252, 246) else Color.argb(170, 0x1C, 0x17, 0x12)
        c.drawRoundRect(r3, ph * 0.5f, ph * 0.5f, fill)
        stroke.color = alpha(ink, if (light) 0.14f else 0.20f)
        stroke.strokeWidth = 1f * d
        c.drawRoundRect(r3, ph * 0.5f, ph * 0.5f, stroke)

        val iconBoxPx = 11.5f * d
        val gap = 4f * d
        text.typeface = medium
        text.textSize = 9.2f * d

        val trackW = pw - 2f * pad
        var totalBase = 0f
        var totalExtra = 0f
        for (i in 0 until 3) {
            val bw = max(24 * d, (if (miniIcons[i] == BottomNavPill.ICON_SHARE) 19f * d else iconBoxPx) + 8 * d)
            miniBaseW[i] = bw
            totalBase += bw
            val e = (1f - abs(pos - i)).coerceIn(0f, 1f)
            miniExpand[i] = e
            val ew = e * (miniLblW[i] + gap + 6 * d)
            miniExtraW[i] = ew
            totalExtra += ew
        }

        val rem = max(0f, trackW - totalBase)
        val evenSpare = if (rem > totalExtra) (rem - totalExtra) / 3f else 0f
        val extraScale = if (totalExtra > rem && totalExtra > 0f) rem / totalExtra else 1f
        val baseScale = if (totalBase > trackW && totalBase > 0f) trackW / totalBase else 1f

        var x = r3.left + pad
        for (i in 0 until 3) {
            val sw = miniBaseW[i] * baseScale + miniExtraW[i] * extraScale + evenSpare
            miniSlotL[i] = x
            x += sw
            miniSlotR[i] = if (i == 2) r3.left + pad + trackW else x
        }

        val i0 = pos.toInt().coerceIn(0, 2)
        val i1 = (i0 + 1).coerceAtMost(2)
        val frac = (pos - i0).coerceIn(0f, 1f)
        val thumbL = miniSlotL[i0] + (miniSlotL[i1] - miniSlotL[i0]) * frac
        val thumbR = miniSlotR[i0] + (miniSlotR[i1] - miniSlotR[i0]) * frac
        val thumbH = ph - 2f * pad
        r3.set(thumbL, cy - thumbH * 0.5f, thumbR, cy + thumbH * 0.5f)
        fill.color = p.fill
        c.drawRoundRect(r3, thumbH * 0.5f, thumbH * 0.5f, fill)
        stroke.color = if (p.fillStroke != 0) p.fillStroke else alpha(Color.WHITE, 0.35f)
        stroke.strokeWidth = 0.9f * d
        c.drawRoundRect(r3, thumbH * 0.5f, thumbH * 0.5f, stroke)

        val inactive = if (light) Color.rgb(0x6B, 0x5D, 0x4A) else Color.rgb(0xD8, 0xC6, 0xA8)
        text.textAlign = Paint.Align.LEFT
        val fm = text.fontMetrics
        val baseline = cy - (fm.ascent + fm.descent) * 0.5f
        for (i in 0 until 3) {
            val tExp = miniExpand[i]
            val scx = (miniSlotL[i] + miniSlotR[i]) * 0.5f
            val col = blend(inactive, p.onAccent, tExp)
            val iw = if (miniIcons[i] == BottomNavPill.ICON_SHARE) 19f * d else iconBoxPx
            val totalLbl = (gap + miniLblW[i]) * tExp
            val iconCx = scx - totalLbl * 0.5f

            stroke.color = col
            fill.color = col
            BottomNavPill.drawTabIcon(c, miniIcons[i], iconCx, cy, iconBoxPx, d, stroke, fill, path, path2, r2)

            val la = ((tExp - 0.65f) / 0.35f).coerceIn(0f, 1f)
            if (la > 0.01f) {
                text.color = alpha(col, la)
                c.save()
                c.clipRect(miniSlotL[i], cy - thumbH * 0.5f, miniSlotR[i], cy + thumbH * 0.5f)
                c.drawText(miniLabels[i], iconCx + iw * 0.5f + gap, baseline, text)
                c.restore()
            }
        }
        text.textAlign = Paint.Align.CENTER
    }

    private fun miniSwitchRow(c: Canvas, x: Float, cy: Float, rw: Float, rh: Float, label: String, on: Float) {
        r2.set(x, cy - rh * 0.5f, x + rw, cy + rh * 0.5f)
        fill.color = blend(alpha(ink, 0.05f), alpha(gold, 0.18f), on)
        c.drawRoundRect(r2, rh * 0.5f, rh * 0.5f, fill)
        text.textAlign = Paint.Align.LEFT
        text.typeface = medium
        text.textSize = 9.5f * d
        text.color = blend(alpha(ink, 0.65f), ink, on)
        c.drawText(I18n.t(label), r2.left + 10 * d, cy + 3.2f * d, text)
        text.textAlign = Paint.Align.CENTER
        val sw = 24 * d
        val sh = min(13 * d, rh * 0.72f)
        val sx1 = r2.right - 7 * d
        r1.set(sx1 - sw, cy - sh * 0.5f, sx1, cy + sh * 0.5f)
        fill.color = blend(alpha(ink, 0.2f), gold, on)
        c.drawRoundRect(r1, sh * 0.5f, sh * 0.5f, fill)
        fill.color = if (light && on > 0.5f) Color.WHITE else if (on > 0.5f) p.onAccent else Color.WHITE
        c.drawCircle(r1.left + sh * 0.5f + (sw - sh) * on, cy, sh * 0.36f, fill)
    }

    // ------------------------------------------------------------------ 3. native Quick Share (Android & PC)

    private fun quickShare(c: Canvas, w: Float, h: Float, t: Float) {
        val sendingPhase = t > 2.10f
        chip(
            c,
            w * 0.5f,
            10 * d,
            if (sendingPhase) "Sending directly" else "Tap a nearby device",
            if (sendingPhase) smooth(seg(t, 2.10f, 2.40f)) else 1f - smooth(seg(t, 1.85f, 2.10f)),
        )

        val ph = min(h * 0.56f, w * 0.5f)
        val cy = h * 0.55f
        val from = android(c, w * 0.25f, cy, ph, screenA)
        setSlots(slotsA, 0, 1, 2, -1)
        gridSlots(c, from, slotsA, 1f)
        deviceLabel(c, w * 0.25f, cy + ph * 0.5f, "Android")

        val cardW = min(w * 0.40f, 138 * d)
        val cardH = min(h * 0.22f, 44 * d)
        val cxRight = w * 0.72f
        val topCy = cy - cardH * 0.68f
        val botCy = cy + cardH * 0.68f

        // Smooth card entrance
        val card1In = easeOut(seg(t, 0.15f, 0.65f))
        val card2In = easeOut(seg(t, 0.30f, 0.80f))

        // Discovery radar arcs while scanning / selecting
        val discFade = 1f - smooth(seg(t, 2.00f, 2.50f))
        if (discFade > 0.01f) {
            for (k in 0..2) {
                val f = ((t * 0.85f - k * 0.24f) % 1f + 1f) % 1f
                stroke.color = alpha(gold, 0.75f * (1f - f) * discFade)
                stroke.strokeWidth = 2.2f * d
                val maxR = (cxRight - cardW * 0.5f - from.right).coerceAtLeast(24 * d)
                val rr = 12 * d + f * maxR
                r2.set(from.right - rr, cy - rr, from.right + rr, cy + rr)
                c.drawArc(r2, -34f, 68f, false, stroke)
            }
        }

        // Top target card: Nearby Android phone (tapped at t=1.55)
        val selected = smooth(seg(t, 1.55f, 1.95f))
        val pressF = seg(t, 1.55f, 2.05f)
        val pressScale = if (pressF > 0f && pressF < 1f) 1f - 0.045f * sin(PI.toFloat() * pressF) else 1f
        val prog = easeInOut(seg(t, 2.15f, 4.10f))
        val done = easeBack(seg(t, 4.10f, 4.50f))

        if (card1In > 0.01f) {
            c.save()
            val xOff = (1f - card1In) * 10 * d
            c.translate(xOff, 0f)
            c.scale(pressScale, pressScale, cxRight, topCy)
            peerCard(c, cxRight, topCy, cardW, cardH, isPc = false, title = "Android", selected = selected, progress = prog, done = done, alphaMul = card1In)
            c.restore()
        }

        // Tap ripple on top peer card
        if (pressF > 0f && pressF < 1f) {
            fill.color = alpha(gold, 0.42f * (1f - pressF))
            c.drawCircle(cxRight - cardW * 0.15f, topCy, (10 + 16 * pressF) * d, fill)
        }

        // Bottom target card: Nearby Windows PC
        if (card2In > 0.01f) {
            c.save()
            c.translate((1f - card2In) * 10 * d, 0f)
            peerCard(c, cxRight, botCy, cardW, cardH, isPc = true, title = "PC", selected = 0f, progress = 0f, done = 0f, alphaMul = card2In)
            c.restore()
        }

        // Two photo tiles arcing smoothly into the selected peer card (photo 0 sunset, photo 1 sea)
        for (i in 0 until 2) {
            val f = seg(t, 2.10f + i * 0.75f, 3.10f + i * 0.75f)
            if (f <= 0f || f >= 1f) continue
            sendTileArc(c, cellX(from, i), cellY(from, i), cxRight - cardW * 0.2f, topCy, cellSize(from), i, f, 1f, h * 0.18f)
        }

        // "Accept all for 10 min" under the cards: tapped after the send, it counts down
        val accY = min(h - 16 * d, botCy + cardH * 0.5f + 24 * d)
        val on = t >= 5.0f
        val lbl = if (on) I18n.t("Stop accepting · %s").format("9:%02d".format(59 - (t - 5.0f).toInt().coerceIn(0, 59)))
            else I18n.t("Accept all for 10 min")
        val accCol = if (on) p.warn else gold
        val press = seg(t, 4.75f, 5.2f)
        val pressSc = if (press > 0f && press < 1f) 1f - 0.05f * sin(PI.toFloat() * press) else 1f
        c.save()
        c.translate((1f - card2In) * 10 * d, 0f)
        c.scale(pressSc, pressSc, cxRight, accY)
        r3.set(cxRight - cardW * 0.5f, accY - 12 * d, cxRight + cardW * 0.5f, accY + 12 * d)
        fill.color = alpha(accCol, 0.14f * card2In)
        c.drawRoundRect(r3, 12 * d, 12 * d, fill)
        stroke.color = alpha(accCol, 0.6f * card2In)
        stroke.strokeWidth = 1.1f * d
        c.drawRoundRect(r3, 12 * d, 12 * d, stroke)
        text.typeface = medium
        fit(lbl, cardW - 16 * d, 10f * d)
        text.color = alpha(accCol, card2In)
        c.drawText(lbl, cxRight, accY + 3.5f * d, text)
        c.restore()
        if (press > 0f && press < 1f) {
            fill.color = alpha(gold, 0.4f * (1f - press))
            c.drawCircle(cxRight, accY, (10 + 16 * press) * d, fill)
        }
    }

    private fun peerCard(
        c: Canvas,
        cx: Float,
        cy: Float,
        cw: Float,
        ch: Float,
        isPc: Boolean,
        title: String,
        selected: Float,
        progress: Float,
        done: Float,
        alphaMul: Float = 1f,
    ) {
        r3.set(cx - cw * 0.5f, cy - ch * 0.5f, cx + cw * 0.5f, cy + ch * 0.5f)
        fill.color = alpha(
            blend(
                if (light) Color.argb(200, 255, 252, 246) else Color.argb(175, 0x22, 0x1D, 0x17),
                alpha(gold, if (light) 0.16f else 0.22f),
                selected * (1f - min(1f, done) * 0.55f),
            ),
            alphaMul,
        )
        c.drawRoundRect(r3, 14 * d, 14 * d, fill)
        stroke.color = alpha(
            blend(alpha(ink, if (light) 0.14f else 0.18f), if (done > 0.5f) p.ok else gold, max(selected, min(1f, done))),
            alphaMul,
        )
        stroke.strokeWidth = (1.1f + 0.6f * selected) * d
        c.drawRoundRect(r3, 14 * d, 14 * d, stroke)

        val badgeR = min(ch * 0.34f, 13 * d)
        val bx = r3.left + badgeR + 9 * d
        fill.color = alpha(if (selected > 0.4f) gold else ink, (if (selected > 0.4f) 0.24f else 0.10f) * alphaMul)
        c.drawCircle(bx, cy, badgeR, fill)
        stroke.color = alpha(if (selected > 0.4f) gold else alpha(ink, 0.7f), alphaMul)
        stroke.strokeWidth = 1.4f * d
        if (isPc) {
            val mw = badgeR * 0.9f
            val mh = badgeR * 0.64f
            r2.set(bx - mw * 0.5f, cy - mh * 0.65f, bx + mw * 0.5f, cy + mh * 0.45f)
            c.drawRoundRect(r2, 1.5f * d, 1.5f * d, stroke)
            c.drawLine(bx - mw * 0.32f, cy + mh * 0.75f, bx + mw * 0.32f, cy + mh * 0.75f, stroke)
        } else {
            val pw = badgeR * 0.62f
            val ph = badgeR * 0.98f
            r2.set(bx - pw * 0.5f, cy - ph * 0.5f, bx + pw * 0.5f, cy + ph * 0.5f)
            c.drawRoundRect(r2, 2.2f * d, 2.2f * d, stroke)
        }

        text.textAlign = Paint.Align.LEFT
        text.typeface = medium
        val txLeft = bx + badgeR + 8 * d
        val room = r3.right - txLeft - 24 * d
        val lbl = I18n.t(title)
        fit(lbl, max(16 * d, room), 10.5f * d)
        text.color = alpha(ink, alphaMul)
        c.drawText(lbl, txLeft, cy + 3.5f * d, text)
        text.textAlign = Paint.Align.CENTER

        val indX = r3.right - 14 * d
        if (done > 0.05f) {
            fill.color = alpha(p.ok, min(1f, done) * alphaMul)
            c.drawCircle(indX, cy, 8 * d * min(1.08f, done), fill)
            check(c, indX, cy, 3.8f * d, alpha(Color.BLACK, min(1f, done) * alphaMul))
        } else if (progress > 0.01f) {
            stroke.color = alpha(gold, 0.25f * alphaMul)
            stroke.strokeWidth = 2.2f * d
            c.drawCircle(indX, cy, 7.5f * d, stroke)
            stroke.color = alpha(gold, alphaMul)
            r2.set(indX - 7.5f * d, cy - 7.5f * d, indX + 7.5f * d, cy + 7.5f * d)
            c.drawArc(r2, -90f, 360f * progress, false, stroke)
        }
    }

    // ------------------------------------------------------------------ 4. shared Sending queue & both ways

    private fun sharedQueue(c: Canvas, w: Float, h: Float, t: Float) {
        val topCy = h * 0.27f
        val ph = min(h * 0.38f, w * 0.30f)
        val iosX = w * 0.30f
        val andX = w * 0.70f

        val iosFocus = 1f - smooth(seg(t, 2.50f, 2.95f))
        val andFocus = smooth(seg(t, 2.60f, 3.05f))

        // Soft ambient glow halo behind the currently targeted device
        val pwHalo = ph * 0.49f + 12 * d
        val phHalo = ph + 12 * d
        if (iosFocus > 0.02f) {
            r2.set(iosX - pwHalo * 0.5f, topCy - phHalo * 0.5f, iosX + pwHalo * 0.5f, topCy + phHalo * 0.5f)
            fill.color = alpha(gold, 0.16f * iosFocus)
            c.drawRoundRect(r2, pwHalo * 0.22f, pwHalo * 0.22f, fill)
            stroke.color = alpha(gold, 0.45f * iosFocus)
            stroke.strokeWidth = 1.4f * d
            c.drawRoundRect(r2, pwHalo * 0.22f, pwHalo * 0.22f, stroke)
        }
        if (andFocus > 0.02f) {
            r2.set(andX - pwHalo * 0.5f, topCy - phHalo * 0.5f, andX + pwHalo * 0.5f, topCy + phHalo * 0.5f)
            fill.color = alpha(gold, 0.16f * andFocus)
            c.drawRoundRect(r2, pwHalo * 0.22f, pwHalo * 0.22f, fill)
            stroke.color = alpha(gold, 0.45f * andFocus)
            stroke.strokeWidth = 1.4f * d
            c.drawRoundRect(r2, pwHalo * 0.22f, pwHalo * 0.22f, stroke)
        }

        val ios = iphone(c, iosX, topCy, ph, screenA)
        val and = android(c, andX, topCy, ph, screenB)

        // Exact colored photo slots on top devices (no color change on landing!)
        val fOut1 = seg(t, 0.45f, 1.35f)
        val fBack1 = seg(t, 1.55f, 2.45f)
        val fOut2 = seg(t, 3.15f, 4.05f)
        val fOut3 = seg(t, 3.95f, 4.85f)

        setSlots(slotsA, if (t >= 1.35f) 0 else -1, -1, if (t < 1.55f) 3 else -1, -1)
        val iosPop = if (t >= 1.35f && t < 1.70f) landingScale(seg(t, 1.35f, 1.67f)) else 1f
        gridSlots(c, ios, slotsA, 1f, popSlot = 0, popScale = iosPop)

        setSlots(slotsB, if (t >= 4.05f) 2 else -1, if (t >= 4.85f) 1 else -1, -1, -1)
        val andPopSlot = when {
            t >= 4.85f && t < 5.20f -> 1
            t >= 4.05f && t < 4.40f -> 0
            else -> -1
        }
        val andPopScale = when (andPopSlot) {
            1 -> landingScale(seg(t, 4.85f, 5.17f))
            0 -> landingScale(seg(t, 4.05f, 4.37f))
            else -> 1f
        }
        gridSlots(c, and, slotsB, 1f, popSlot = andPopSlot, popScale = andPopScale)

        text.typeface = medium
        text.textSize = 9.5f * d
        text.color = alpha(ink, 0.72f)
        c.drawText(I18n.t("iPhone"), iosX, topCy + ph * 0.5f + 13 * d, text)
        c.drawText(I18n.t("Android"), andX, topCy + ph * 0.5f + 13 * d, text)

        // Anchored shared "Sending" tray at the bottom
        val qw = min(w * 0.78f, 246 * d)
        val qh = min(h * 0.34f, 60 * d)
        val qCy = h * 0.74f
        val qTop = qCy - qh * 0.5f
        r3.set(w * 0.5f - qw * 0.5f, qTop, w * 0.5f + qw * 0.5f, qTop + qh)
        fill.color = if (light) Color.argb(215, 255, 252, 246) else Color.argb(185, 0x22, 0x1D, 0x17)
        c.drawRoundRect(r3, 16 * d, 16 * d, fill)
        stroke.color = alpha(ink, if (light) 0.14f else 0.18f)
        stroke.strokeWidth = 1f * d
        c.drawRoundRect(r3, 16 * d, 16 * d, stroke)

        val tileS = min(qh * 0.54f, qw * 0.14f)
        val gap = (qw - 4 * tileS - 28 * d) / 3f
        val startX = r3.left + 14 * d + tileS * 0.5f
        val rowY = qCy + 6 * d

        text.textAlign = Paint.Align.LEFT
        text.typeface = bold
        text.textSize = 8.5f * d
        text.color = alpha(ink, 0.7f)
        c.drawText(I18n.t("Sending"), r3.left + 12 * d, r3.top + 13 * d, text)
        text.textAlign = Paint.Align.CENTER

        setSlots(slotsC, 0, 1, 2, if (t >= 2.45f) 3 else -1)
        val trayPop = if (t >= 2.45f && t < 2.80f) landingScale(seg(t, 2.45f, 2.77f)) else 1f
        for (i in 0 until 4) {
            val tx = startX + i * (tileS + gap)
            val sk = slotsC[i]
            if (sk >= 0) {
                val sc = if (i == 3) tileS * trayPop else tileS
                photo(c, tx, rowY, sc, sk, 1f, 0f)
            } else {
                fill.color = alpha(ink, 0.08f)
                c.drawRoundRect(tx - tileS * 0.5f, rowY - tileS * 0.5f, tx + tileS * 0.5f, rowY + tileS * 0.5f, tileS * 0.18f, tileS * 0.18f, fill)
            }
        }

        // Flight 1: tray slot 0 (sunset) -> iPhone slot 0 (sunset!)
        if (fOut1 > 0f && fOut1 < 1f) {
            sendTileArc(c, startX, rowY, cellX(ios, 0), cellY(ios, 0), tileS * 0.85f, 0, fOut1, -1f, h * 0.08f)
        }
        // Return flight: iPhone slot 2 (lavender dusk) -> tray slot 3 (lavender dusk!)
        if (fBack1 > 0f && fBack1 < 1f) {
            sendTileArc(c, cellX(ios, 2), cellY(ios, 2), startX + 3 * (tileS + gap), rowY, tileS * 0.85f, 3, fBack1, 1f, h * 0.08f)
        }
        // Flight 2: tray slot 2 (green hills) -> Android slot 0 (green hills!)
        if (fOut2 > 0f && fOut2 < 1f) {
            sendTileArc(c, startX + 2 * (tileS + gap), rowY, cellX(and, 0), cellY(and, 0), tileS * 0.85f, 2, fOut2, 1f, h * 0.08f)
        }
        // Flight 3: tray slot 1 (sea) -> Android slot 1 (sea!)
        if (fOut3 > 0f && fOut3 < 1f) {
            sendTileArc(c, startX + (tileS + gap), rowY, cellX(and, 1), cellY(and, 1), tileS * 0.85f, 1, fOut3, 1f, h * 0.08f)
        }
        // Return badge briefly above tray showing saved to AstraDrop
        val retIn = seg(t, 2.35f, 2.65f)
        val retOut = seg(t, 3.25f, 3.55f)
        if (retIn > 0.01f && retOut < 0.99f) {
            pill(c, w * 0.5f, r3.top - 12 * d, "AstraDrop", p.ok, retIn, retOut)
        }
    }

    private fun laptop(c: Canvas, cx: Float, cy: Float, lh: Float, out: RectF = screenC): RectF {
        val lw = lh * 1.42f
        val lidH = lh * 0.76f
        val lidTop = cy - lh * 0.45f
        r1.set(cx - lw * 0.44f, lidTop, cx + lw * 0.44f, lidTop + lidH)
        fill.shader = null
        fill.color = Color.rgb(0x28, 0x26, 0x24)
        c.drawRoundRect(r1, 5 * d, 5 * d, fill)
        stroke.color = if (light) Color.rgb(0x88, 0x86, 0x82) else Color.rgb(0xB8, 0xBA, 0xC0)
        stroke.strokeWidth = 1.1f * d
        c.drawRoundRect(r1, 5 * d, 5 * d, stroke)
        out.set(r1.left + 2.5f * d, r1.top + 2.5f * d, r1.right - 2.5f * d, r1.bottom - 2.5f * d)
        fill.color = Color.rgb(0x12, 0x14, 0x18)
        c.drawRoundRect(out, 3 * d, 3 * d, fill)
        // subtle browser page header + card on laptop screen
        fill.color = alpha(gold, 0.25f)
        c.drawRoundRect(out.left + 4 * d, out.top + 4 * d, out.right - 4 * d, out.top + 9 * d, 2 * d, 2 * d, fill)
        fill.color = alpha(Color.WHITE, 0.14f)
        c.drawRoundRect(out.left + 4 * d, out.top + 12 * d, out.right - 4 * d, out.bottom - 4 * d, 2 * d, 2 * d, fill)
        // base deck
        val baseTop = r1.bottom + 1 * d
        r2.set(cx - lw * 0.52f, baseTop, cx + lw * 0.52f, baseTop + 4 * d)
        fill.color = if (light) Color.rgb(0x9C, 0x9B, 0x9F) else Color.rgb(0xC2, 0xC4, 0xCA)
        c.drawRoundRect(r2, 2 * d, 2 * d, fill)
        return out
    }

    private fun sendTileArc(c: Canvas, sx: Float, sy: Float, ex: Float, ey: Float, size: Float, kind: Int, f: Float, rotSign: Float, arcLift: Float) {
        val e = easeInOut(f)
        val arc = sin(PI.toFloat() * e)
        val x = sx + (ex - sx) * e
        val y = sy + (ey - sy) * e - arc * arcLift
        val s = size * (1f + 0.42f * arc)
        fill.color = alpha(gold, 0.18f * arc)
        c.drawCircle(x, y, s * 0.9f, fill)
        photo(c, x, y, s, kind, 1f, rotSign * 11f * arc)
    }

    // ------------------------------------------------------------------ 2. tap, or scan

    private fun tap(c: Canvas, w: Float, h: Float, t: Float) {
        if (t > 6.4f) {
            chip(c, w * 0.5f, 14 * d, "Or type its address on a computer", seg(t, 6.4f, 6.7f))
            val a = seg(t, 6.4f, 6.75f)
            if (a < 0.995f) c.saveLayerAlpha(0f, 0f, w, h, (a * 255).toInt()) else c.save()
            computer(c, w, h, t - 6.4f)
            c.restore()
            return
        }
        val out = seg(t, 6.05f, 6.4f)
        if (out > 0f) c.saveLayerAlpha(0f, 0f, w, h, ((1f - out) * 255).toInt()) else c.save()
        tapPhones(c, w, h, t)
        c.restore()
    }

    /** Slide 2's last part: the Computer card's address and code, typed into a computer's browser. */
    private fun computer(c: Canvas, w: Float, h: Float, lt: Float) {
        val ph = min(h * 0.58f, w * 0.5f)
        val cy = h * 0.53f
        val ly = cy + ph * 0.5f
        val addr = "192.168.1.23:8080"
        val code = "482913"

        // the phone shows the address and the one-time code
        val and = android(c, w * 0.22f, cy, ph, screenA)
        text.textAlign = Paint.Align.LEFT
        val x0 = and.left + and.width() * 0.1f
        val room = and.width() * 0.8f
        text.typeface = medium; text.color = alpha(screenInk, 0.6f)
        fit(I18n.t("Address"), room, 7.5f * d)
        c.drawText(I18n.t("Address"), x0, and.top + and.height() * 0.3f, text)
        text.typeface = bold; text.color = screenInk
        fit(addr, room, 9f * d)
        c.drawText(addr, x0, and.top + and.height() * 0.38f, text)
        text.typeface = medium; text.color = alpha(screenInk, 0.6f)
        fit(I18n.t("Code"), room, 7.5f * d)
        c.drawText(I18n.t("Code"), x0, and.top + and.height() * 0.52f, text)
        text.typeface = bold; text.color = gold
        fit("482 913", room, 15f * d)
        c.drawText("482 913", x0, and.top + and.height() * 0.62f, text)
        text.textAlign = Paint.Align.CENTER
        deviceLabel(c, w * 0.22f, ly, "Android")

        // the computer's browser: the address goes in, then the code, then the files are there
        val pc = laptop(c, w * 0.67f, cy, min(h * 0.5f, w * 0.36f), screenC)
        deviceLabel(c, w * 0.67f, ly, "Computer")
        fill.color = Color.rgb(0x16, 0x18, 0x1D)
        c.drawRoundRect(pc, 3 * d, 3 * d, fill)
        val barH = max(9 * d, pc.height() * 0.17f)
        r2.set(pc.left + 4 * d, pc.top + 4 * d, pc.right - 4 * d, pc.top + 4 * d + barH)
        fill.color = alpha(Color.WHITE, if (lt > 1.9f && lt < 2.05f) 0.24f else 0.12f)
        c.drawRoundRect(r2, barH / 2, barH / 2, fill)
        val typed = ((lt - 0.3f) / 0.09f).toInt().coerceIn(0, addr.length)
        text.textAlign = Paint.Align.LEFT
        text.typeface = medium
        fit(addr, r2.width() - 12 * d, barH * 0.62f)
        text.color = screenInk
        val tx = r2.left + 6 * d
        val base = r2.centerY() + text.textSize * 0.36f
        if (typed > 0) c.drawText(addr, 0, typed, tx, base, text)
        if (lt < 1.95f && (lt * 2.5f).toInt() % 2 == 0) {
            val cx = tx + text.measureText(addr, 0, typed) + 1 * d
            stroke.color = screenInk; stroke.strokeWidth = 1 * d
            c.drawLine(cx, r2.centerY() - barH * 0.3f, cx, r2.centerY() + barH * 0.3f, stroke)
        }
        text.textAlign = Paint.Align.CENTER
        val pageTop = r2.bottom + 3 * d
        val pageCy = (pageTop + pc.bottom) / 2

        // the page asks for the code; the six digits go in
        val card = seg(lt, 2.0f, 2.2f) * (1f - seg(lt, 3.05f, 3.2f))
        if (card > 0f) {
            val n = 6
            val gap = 2.5f * d
            val bw = min((pc.width() - 16 * d - gap * (n - 1)) / n, (pc.bottom - pageTop) * 0.42f)
            val total = n * bw + (n - 1) * gap
            val bx0 = pc.centerX() - total / 2
            text.typeface = medium
            fit(I18n.t("Code"), pc.width() - 12 * d, 7.5f * d)
            text.color = alpha(screenInk, 0.6f * card)
            c.drawText(I18n.t("Code"), pc.centerX(), pageCy - bw * 0.5f - 3 * d, text)
            val digits = ((lt - 2.15f) / 0.13f).toInt().coerceIn(0, n)
            text.typeface = bold
            text.textSize = bw * 0.62f
            for (i in 0 until n) {
                val x = bx0 + i * (bw + gap)
                r3.set(x, pageCy - bw * 0.35f, x + bw, pageCy + bw * 0.65f)
                fill.color = alpha(Color.WHITE, 0.10f * card)
                c.drawRoundRect(r3, 2 * d, 2 * d, fill)
                stroke.color = alpha(if (i == digits && digits < n) gold else Color.WHITE, (if (i == digits) 0.9f else 0.2f) * card)
                stroke.strokeWidth = 1 * d
                c.drawRoundRect(r3, 2 * d, 2 * d, stroke)
                if (i < digits) {
                    text.color = alpha(screenInk, card)
                    c.drawText(code.substring(i, i + 1), r3.centerX(), r3.centerY() + text.textSize * 0.36f, text)
                }
            }
        }
        // in: the files shared from the phone show on the page
        val ps = min((pc.bottom - pageTop) * 0.62f, pc.width() * 0.26f)
        for (i in 0 until 2) {
            val at = 3.15f + i * 0.2f
            if (lt < at) continue
            val px = pc.centerX() + (i - 0.5f) * ps * 1.2f
            photo(c, px, pageCy, ps * landingScale(seg(lt, at, at + 0.32f)), i, seg(lt, at, at + 0.12f), 0f)
        }
        val ok = easeBack(seg(lt, 3.55f, 3.9f))
        if (ok > 0.01f) {
            fill.color = alpha(p.ok, min(1f, ok))
            c.drawCircle(pc.right - 1 * d, pc.top + 1 * d, 7.5f * d * min(1.08f, ok), fill)
            check(c, pc.right - 1 * d, pc.top + 1 * d, 3.5f * d, alpha(Color.BLACK, min(1f, ok)))
        }
    }

    private fun tapPhones(c: Canvas, w: Float, h: Float, t: Float) {
        val ph = min(h * 0.58f, w * 0.56f)
        val ly = h * 0.53f + ph * 0.5f
        val scan = t > 3.3f
        val local = if (scan) t - 3.3f else t
        chip(c, w * 0.5f, 14 * d, if (scan) "Or scan the QR code" else "Hold the phones together", if (scan) seg(t, 3.3f, 3.6f) else 1f - seg(t, 3.0f, 3.3f))
        val and = android(c, w * 0.34f, h * 0.53f, ph, screenA)
        deviceLabel(c, w * 0.34f, ly, "Android")
        if (!scan) {
            contentRows(c, and)
            // the iPhone comes in, touches the top of the Android phone, and moves back a little
            val inP = easeOut(seg(local, 0.2f, 1.0f))
            val outP = easeInOut(seg(local, 1.5f, 2.1f))
            val x = w * 1.15f + (w * 0.60f - w * 1.15f) * inP + w * 0.08f * outP
            val y = h * 0.42f - h * 0.03f * outP
            c.save()
            c.rotate(-14f * (1f - outP * 0.6f), x, y)
            val ios = iphone(c, x, y, ph * 0.92f, screenB)
            // banner on the iPhone right after the touch
            val b = seg(local, 1.25f, 1.55f) * (1f - seg(local, 2.8f, 3.1f))
            banner(c, ios, "AstraDrop", "Open 4 photos", b)
            c.restore()
            deviceLabel(c, x, ly, "iPhone")
            // gold rings from where the phones touch
            val touch = seg(local, 0.95f, 2.2f)
            if (touch > 0f && touch < 1f) {
                for (k in 0..2) {
                    val f = ((touch - k * 0.16f) / 0.7f).coerceIn(0f, 1f)
                    if (f <= 0f || f >= 1f) continue
                    stroke.color = alpha(gold, 0.85f * (1f - f))
                    stroke.strokeWidth = 2.4f * d * (1f - f * 0.5f)
                    c.drawCircle(and.centerX() + and.width() * 0.3f, and.top + and.height() * 0.18f, 10 * d + f * ph * 0.45f, stroke)
                }
            }
        } else {
            // QR on the Android screen, iPhone camera framing it
            val qrS = and.width() * 0.66f
            r2.set(and.centerX() - qrS / 2, and.centerY() - qrS / 2, and.centerX() + qrS / 2, and.centerY() + qrS / 2)
            qr(c, r2)
            val inP = easeOut(seg(local, 0.1f, 0.8f))
            val x = w * 1.15f + (w * 0.70f - w * 1.15f) * inP
            val ios = iphone(c, x, h * 0.53f, ph * 0.92f, screenB)
            deviceLabel(c, x, ly, "iPhone")
            // viewfinder: a smaller copy of the QR with corner brackets
            fill.color = Color.rgb(0x22, 0x20, 0x1C)
            c.drawRoundRect(ios, ios.width() * 0.12f, ios.width() * 0.12f, fill)
            val vs = ios.width() * 0.5f
            r2.set(ios.centerX() - vs / 2, ios.centerY() - vs / 2, ios.centerX() + vs / 2, ios.centerY() + vs / 2)
            qr(c, r2)
            val lock = seg(local, 1.0f, 1.3f)
            brackets(c, r2, 6 * d * (1f - lock) + 2 * d, if (lock > 0.5f) Color.rgb(0xFF, 0xD6, 0x4A) else screenInk)
            banner(c, ios, "Camera", "Open in Safari", seg(local, 1.4f, 1.7f) * (1f - seg(local, 2.7f, 2.95f)))
        }
    }

    // ------------------------------------------------------------------ 3. paired devices: set up once, then send without a tap

    private fun paired(c: Canvas, w: Float, h: Float, t: Float) {
        val phaseB = t > 3.0f
        chip(c, w * 0.5f, 10 * d, if (phaseB) "Send without a tap" else "Tap Set up once",
            if (phaseB) seg(t, 3.0f, 3.3f) else 1f - seg(t, 2.7f, 3.0f))
        val ph = min(h * 0.6f, w * 0.46f)
        val cy = h * 0.55f
        val ly = cy + ph * 0.5f

        // the Android phone: the photos picked, and below them its paired devices' tiles
        val and = android(c, w * 0.17f, cy, ph, screenA)
        setSlots(slotsA, 0, 1, -1, -1)
        gridSlots(c, and, slotsA, 1f)
        val ts = cellSize(and)
        val ty = and.bottom - ts * 0.5f - and.height() * 0.08f
        val lx = cellX(and, 0)
        val ix = cellX(and, 1)
        // a laptop paired before: its turn comes after the iPhone's
        val tapPc = seg(t, 7.1f, 7.55f)
        val pressPc = if (tapPc > 0f && tapPc < 1f) 1f - 0.1f * sin(PI.toFloat() * tapPc) else 1f
        deviceTile(c, lx, ty, ts * pressPc, iphone = false, a = 1f, lit = seg(t, 7.1f, 7.3f) * (1f - seg(t, 10.3f, 10.6f)))
        if (tapPc > 0f && tapPc < 1f) {
            fill.color = alpha(Color.WHITE, 0.45f * (1f - tapPc))
            c.drawCircle(lx, ty, (8 + 10 * tapPc) * d, fill)
        }
        val tileIn = seg(t, 2.25f, 2.6f)
        val tapTile = seg(t, 3.3f, 3.75f)
        if (tileIn > 0f) {
            val pop = if (tileIn < 1f) easeBack(tileIn) else 1f
            val press = if (tapTile > 0f && tapTile < 1f) 1f - 0.1f * sin(PI.toFloat() * tapTile) else 1f
            deviceTile(c, ix, ty, ts * pop * press, iphone = true, a = min(1f, tileIn * 1.6f),
                lit = seg(t, 3.3f, 3.5f) * (1f - seg(t, 6.2f, 6.6f)))
        }
        val ring = seg(t, 2.35f, 3.0f)
        if (ring > 0f && ring < 1f) {
            stroke.color = alpha(gold, 0.8f * (1f - ring))
            stroke.strokeWidth = 2f * d
            c.drawCircle(ix, ty, ts * (0.6f + 0.9f * ring), stroke)
        }
        if (tapTile > 0f && tapTile < 1f) {
            fill.color = alpha(Color.WHITE, 0.45f * (1f - tapTile))
            c.drawCircle(ix, ty, (8 + 10 * tapTile) * d, fill)
        }

        // the iPhone: AstraDrop's page and its Set up card, then its lock screen and the notification
        val pc = laptop(c, w * 0.8f, cy + ph * 0.1f, ph * 0.42f, screenC)
        val ios = iphone(c, w * 0.47f, cy, ph * 0.96f, screenB)
        deviceLabel(c, w * 0.17f, ly, "Android")
        deviceLabel(c, w * 0.47f, ly, "iPhone")
        deviceLabel(c, w * 0.8f, ly, "Computer")
        val pageA = 1f - seg(t, 2.85f, 3.1f)
        if (pageA > 0.01f) {
            c.saveLayerAlpha(ios.left, ios.top, ios.right, ios.bottom, (pageA * 255).toInt())
            pairPage(c, ios, t)
            c.restore()
        }
        if (phaseB) {
            val lockA = seg(t, 2.95f, 3.2f)
            val opened = seg(t, 4.75f, 5.0f)
            text.typeface = bold
            fit("9:41", ios.width() * 0.6f, 15 * d)
            text.color = alpha(screenInk, 0.85f * lockA * (1f - opened))
            c.drawText("9:41", ios.centerX(), ios.top + ios.height() * 0.4f, text)
            if (opened > 0f) {
                setSlots(slotsB, if (t >= 5.75f) 0 else -1, if (t >= 6.15f) 1 else -1, -1, -1)
                val popSlot = when {
                    t >= 6.15f && t < 6.5f -> 1
                    t >= 5.75f && t < 6.1f -> 0
                    else -> -1
                }
                val popS = when (popSlot) {
                    1 -> landingScale(seg(t, 6.15f, 6.47f))
                    0 -> landingScale(seg(t, 5.75f, 6.07f))
                    else -> 1f
                }
                gridSlots(c, ios, slotsB, opened, popSlot = popSlot, popScale = popS)
            }
            c.save()
            c.clipRect(ios)   // slides in from the screen edge, not from above the phone
            banner(c, ios, "AstraDrop", "Something is waiting. Tap to open.", seg(t, 3.75f, 4.05f) * (1f - seg(t, 4.75f, 4.95f)))
            c.restore()
            val tapN = seg(t, 4.45f, 4.85f)
            if (tapN > 0f && tapN < 1f) {
                fill.color = alpha(Color.rgb(0x60, 0x60, 0x68), 0.4f * (1f - tapN))
                c.drawCircle(ios.centerX(), ios.top + 4 * d + ios.height() * 0.085f, (8 + 10 * tapN) * d, fill)
            }
            for (i in 0 until 2) {
                val f = seg(t, 4.85f + i * 0.4f, 5.75f + i * 0.4f)
                if (f > 0f && f < 1f) sendTileArc(c, cellX(and, i), cellY(and, i), cellX(ios, i), cellY(ios, i), cellSize(and), i, f, 1f, h * 0.14f)
            }
            val ok = easeBack(seg(t, 6.5f, 6.85f))
            if (ok > 0.01f) {
                val cxOk = ios.right - 2 * d
                val cyOk = ios.top + 4 * d
                fill.color = alpha(p.ok, min(1f, ok))
                c.drawCircle(cxOk, cyOk, 8.5f * d * min(1.08f, ok), fill)
                check(c, cxOk, cyOk, 4f * d, alpha(Color.BLACK, min(1f, ok)))
            }
        }

        // the computer: its browser shows a notification, a click, and the files land on its page
        if (t > 7.0f) {
            val nShow = seg(t, 7.6f, 7.9f) * (1f - seg(t, 8.55f, 8.75f))
            if (nShow > 0f) {
                c.save()
                c.clipRect(pc)
                val e = easeOut(nShow)
                val nw = pc.width() * 0.62f
                val nh = pc.height() * 0.36f
                val nx = pc.right - 3 * d - nw + (1f - e) * nw * 0.6f
                r2.set(nx, pc.bottom - 3 * d - nh, nx + nw, pc.bottom - 3 * d)
                fill.color = alpha(Color.rgb(0xF2, 0xF2, 0xF4), 0.97f * nShow)
                c.drawRoundRect(r2, 3 * d, 3 * d, fill)
                val sq = nh * 0.5f
                fill.color = alpha(gold, nShow)
                c.drawRoundRect(r2.left + 3 * d, r2.centerY() - sq / 2, r2.left + 3 * d + sq, r2.centerY() + sq / 2, sq * 0.25f, sq * 0.25f, fill)
                text.textAlign = Paint.Align.LEFT
                text.typeface = bold
                val tx = r2.left + 6 * d + sq
                fit("AstraDrop", r2.right - tx - 2 * d, 7 * d)
                text.color = alpha(Color.rgb(0x18, 0x17, 0x1C), nShow)
                c.drawText("AstraDrop", tx, r2.centerY() + text.textSize * 0.36f, text)
                text.textAlign = Paint.Align.CENTER
                c.restore()
            }
            val click = seg(t, 8.25f, 8.6f)
            if (click > 0f && click < 1f) {
                fill.color = alpha(Color.rgb(0x60, 0x60, 0x68), 0.4f * (1f - click))
                c.drawCircle(pc.right - 3 * d - pc.width() * 0.31f, pc.bottom - 3 * d - pc.height() * 0.18f, (5 + 8 * click) * d, fill)
            }
            val ps = min(pc.height() * 0.42f, pc.width() * 0.26f)
            for (i in 0 until 2) {
                val px = pc.centerX() + (i - 0.5f) * ps * 1.2f
                val py = pc.centerY() + 3 * d
                val land = 8.95f + i * 0.4f + 0.9f
                val f = seg(t, 8.95f + i * 0.4f, land)
                if (f > 0f && f < 1f) sendTileArc(c, cellX(and, i), cellY(and, i), px, py, cellSize(and), i, f, 1f, h * 0.16f)
                if (t >= land) photo(c, px, py, ps * landingScale(seg(t, land, land + 0.32f)), i, 1f, 0f)
            }
            val ok = easeBack(seg(t, 10.3f, 10.65f))
            if (ok > 0.01f) {
                val cxOk = pc.right - 1 * d
                val cyOk = pc.top + 1 * d
                fill.color = alpha(p.ok, min(1f, ok))
                c.drawCircle(cxOk, cyOk, 7.5f * d * min(1.08f, ok), fill)
                check(c, cxOk, cyOk, 3.5f * d, alpha(Color.BLACK, min(1f, ok)))
            }
        }
    }

    /** AstraDrop's page on the iPhone: Set up, then Allow notifications, then All set. */
    private fun pairPage(c: Canvas, s: RectF, t: Float) {
        fill.color = alpha(gold, 0.85f)
        c.drawCircle(s.centerX(), s.top + s.height() * 0.2f, s.width() * 0.11f, fill)
        fill.color = alpha(Color.WHITE, 0.12f)
        val x0 = s.left + s.width() * 0.14f
        val x1 = s.right - s.width() * 0.14f
        c.drawRoundRect(x0, s.top + s.height() * 0.31f, x1, s.top + s.height() * 0.31f + 4 * d, 2 * d, 2 * d, fill)
        c.drawRoundRect(x0, s.top + s.height() * 0.37f, x1 - (x1 - x0) * 0.3f, s.top + s.height() * 0.37f + 4 * d, 2 * d, 2 * d, fill)
        val by = s.top + s.height() * 0.58f
        val bh = 18 * d
        val btnA = if (t < 1.3f) 1f - seg(t, 1.2f, 1.3f) else seg(t, 1.3f, 1.42f) * (1f - seg(t, 2.0f, 2.1f))
        if (btnA > 0f) {
            r2.set(s.left + 6 * d, by - bh / 2, s.right - 6 * d, by + bh / 2)
            fill.color = alpha(gold, btnA)
            c.drawRoundRect(r2, bh / 2, bh / 2, fill)
            val lbl = I18n.t(if (t < 1.3f) "Set up" else "Allow notifications")
            text.typeface = bold
            fit(lbl, r2.width() - 8 * d, 8.5f * d)
            text.color = alpha(Color.rgb(0x1E, 0x10, 0x02), btnA)
            c.drawText(lbl, r2.centerX(), by + text.textSize * 0.36f, text)
        }
        for (k in 0..1) {
            val tp = seg(t, 0.8f + k * 0.85f, 1.2f + k * 0.85f)
            if (tp > 0f && tp < 1f) {
                fill.color = alpha(Color.WHITE, 0.5f * (1f - tp))
                c.drawCircle(s.centerX(), by, (8 + 10 * tp) * d, fill)
            }
        }
        val done = seg(t, 2.1f, 2.35f)
        if (done > 0f) {
            val e = easeBack(done)
            fill.color = alpha(p.ok, min(1f, done))
            c.drawCircle(s.centerX(), by - 3 * d, 9 * d * min(1.08f, e), fill)
            check(c, s.centerX(), by - 3 * d, 4.2f * d, alpha(Color.BLACK, min(1f, done)))
            val lbl = I18n.t("All set")
            text.typeface = medium
            fit(lbl, s.width() - 10 * d, 9 * d)
            text.color = alpha(screenInk, min(1f, done))
            c.drawText(lbl, s.centerX(), by + 19 * d, text)
        }
    }

    /** The device's name under it (its top at [y]), so it's clear which phone is which. */
    private fun deviceLabel(c: Canvas, cx: Float, y: Float, label: String, a: Float = 1f) {
        if (a <= 0f) return
        text.typeface = medium
        text.textSize = 9.5f * d
        text.textAlign = Paint.Align.CENTER
        text.color = alpha(ink, 0.72f * a)
        c.drawText(I18n.t(label), cx, y + 13 * d, text)
    }

    /** A paired device's tile in AstraDrop: an iPhone (Dynamic Island) or a laptop. */
    private fun deviceTile(c: Canvas, cx: Float, cy: Float, s: Float, iphone: Boolean, a: Float, lit: Float) {
        r3.set(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
        fill.color = alpha(blend(alpha(Color.WHITE, 0.10f), alpha(gold, 0.38f), lit), a)
        c.drawRoundRect(r3, s * 0.24f, s * 0.24f, fill)
        stroke.color = alpha(gold, (0.55f + 0.45f * lit) * a)
        stroke.strokeWidth = 1.2f * d
        c.drawRoundRect(r3, s * 0.24f, s * 0.24f, stroke)
        stroke.color = alpha(screenInk, 0.9f * a)
        stroke.strokeWidth = max(1f * d, s * 0.06f)
        if (iphone) {
            val gw = s * 0.32f
            val gh = s * 0.56f
            r3.set(cx - gw / 2, cy - gh / 2, cx + gw / 2, cy + gh / 2)
            c.drawRoundRect(r3, gw * 0.28f, gw * 0.28f, stroke)
            fill.color = alpha(screenInk, 0.9f * a)
            c.drawRoundRect(cx - gw * 0.22f, r3.top + gh * 0.1f, cx + gw * 0.22f, r3.top + gh * 0.2f, gh * 0.05f, gh * 0.05f, fill)
        } else {
            val gw = s * 0.5f
            val gh = s * 0.32f
            r3.set(cx - gw / 2, cy - gh / 2 - s * 0.05f, cx + gw / 2, cy + gh / 2 - s * 0.05f)
            c.drawRoundRect(r3, s * 0.04f, s * 0.04f, stroke)
            c.drawLine(cx - s * 0.33f, r3.bottom + s * 0.09f, cx + s * 0.33f, r3.bottom + s * 0.09f, stroke)
        }
    }

    // ------------------------------------------------------------------ 5. Autopilot

    private fun auto(c: Canvas, w: Float, h: Float, t: Float) {
        val ph = h * 0.74f
        val and = android(c, w * 0.42f, h * 0.48f, ph, screenA)
        deviceLabel(c, w * 0.42f, h * 0.48f + ph * 0.5f, "Android")
        val open = seg(t, 0.9f, 1.2f) * (1f - seg(t, 3.9f, 4.3f))
        // home screen: app dots, ours in gold; a finger taps it
        val cols = 3
        for (i in 0 until 9) {
            val cx = and.left + and.width() * (0.22f + (i % cols) * 0.28f)
            val cy = and.top + and.height() * (0.32f + (i / cols) * 0.17f)
            val ours = i == 4
            fill.color = if (ours) gold else alpha(Color.WHITE, 0.16f)
            val r = minOf(9 * d, and.width() * 0.11f)   // a narrow phone (short demo) keeps gaps between tiles
            c.drawRoundRect(cx - r, cy - r, cx + r, cy + r, r * 0.66f, r * 0.66f, fill)
        }
        val tapA = seg(t, 0.4f, 0.6f) * (1f - seg(t, 0.85f, 1.0f))
        if (tapA > 0f) {
            fill.color = alpha(Color.WHITE, 0.45f * tapA)
            c.drawCircle(and.left + and.width() * 0.5f, and.top + and.height() * 0.49f, 13 * d, fill)
        }
        // AstraDrop open: the screen turns into the app
        if (open > 0f) {
            fill.color = alpha(Color.rgb(0x16, 0x12, 0x0C), open)
            c.drawRoundRect(and, and.width() * 0.13f, and.width() * 0.13f, fill)
            fill.color = alpha(gold, 0.85f * open)
            c.drawCircle(and.centerX(), and.top + and.height() * 0.38f, and.width() * 0.17f, fill)
            text.typeface = bold; text.textSize = 11 * d; text.color = alpha(screenInk, open)
            c.drawText(I18n.t("Ready"), and.centerX(), and.top + and.height() * 0.6f, text)
            // swipe up to close
            val sw = seg(t, 3.4f, 3.9f)
            if (sw > 0f && sw < 1f) {
                fill.color = alpha(Color.WHITE, 0.5f * sin(PI.toFloat() * sw))
                c.drawCircle(and.centerX(), and.bottom - and.height() * (0.08f + 0.4f * easeOut(sw)), 11 * d, fill)
            }
        }
        pill(c, and.centerX(), and.top + 3 * d, "NFC on", p.ok, seg(t, 1.3f, 1.7f), seg(t, 2.9f, 3.2f))
        pill(c, and.centerX(), and.top + 3 * d, "NFC off", gold, seg(t, 4.4f, 4.8f), seg(t, 5.4f, 5.7f))
        // the two things Autopilot switches, lit while AstraDrop is open
        val lit = seg(t, 1.5f, 1.9f) * (1f - seg(t, 4.3f, 4.7f))
        // spaced in dp so a short demo (setup's done screen) doesn't stack them on each other
        val gap = maxOf(h * 0.26f, 74 * d)
        val y1 = h * 0.49f - 6 * d - gap / 2
        val y2 = y1 + gap
        bubble(c, w * 0.82f, y1, 19 * d, lit, nfc = true)
        bubble(c, w * 0.82f, y2, 19 * d, seg(t, 1.9f, 2.3f) * (1f - seg(t, 4.3f, 4.7f)), nfc = false)
        text.typeface = medium; text.textSize = 10.5f * d; text.color = alpha(ink, 0.7f)
        c.drawText(I18n.t("NFC"), w * 0.82f, y1 + 34 * d, text)
        c.drawText(I18n.t("Hotspot"), w * 0.82f, y2 + 34 * d, text)
    }

    // ------------------------------------------------------------------ setup: Developer options

    private fun dev(c: Canvas, w: Float, h: Float, t: Float) {
        val s = android(c, w * 0.5f, h * 0.5f, h * 0.86f, screenA)
        settingsHeader(c, s, "About phone")
        settingsRow(c, s, 0, "Device name", highlight = false)
        settingsRow(c, s, 1, "Model", highlight = false)
        settingsRow(c, s, 2, "Android version", highlight = false)
        settingsRow(c, s, 3, "Build number", highlight = t < 4.0f)
        // seven taps on Build number
        val taps = ((t - 0.6f) / 0.38f).toInt().coerceIn(0, 7)
        val rx = s.centerX()
        val ry = rowY(s, 3)
        val phase = ((t - 0.6f) / 0.38f) % 1f
        if (t > 0.6f && taps < 7) {
            fill.color = alpha(Color.WHITE, 0.5f * (1f - phase))
            c.drawCircle(rx, ry, (8 + 8 * phase) * d, fill)
        }
        if (taps in 3..6) toast(c, s, I18n.plural(7 - taps, "%d more tap", "%d more taps"), 1f)
        if (t > 3.3f) toast(c, s, "You're now a developer!", seg(t, 3.3f, 3.5f) * (1f - seg(t, 4.6f, 4.9f)))
    }

    // ------------------------------------------------------------------ setup: Wireless debugging

    private fun wireless(c: Canvas, w: Float, h: Float, t: Float) {
        val s = android(c, w * 0.5f, h * 0.5f, h * 0.86f, screenA)
        settingsHeader(c, s, "Developer options")
        settingsRow(c, s, 0, "USB debugging")
        settingsRow(c, s, 1, "Wireless debugging", highlight = true, switchOn = seg(t, 0.9f, 1.1f))
        settingsRow(c, s, 2, "Disable adb timeout")
        val dlg = seg(t, 1.2f, 1.45f) * (1f - seg(t, 2.6f, 2.8f))
        if (dlg > 0f) {
            fill.color = alpha(Color.BLACK, 0.45f * dlg)
            c.drawRoundRect(s, s.width() * 0.13f, s.width() * 0.13f, fill)
            r2.set(s.left + s.width() * 0.08f, s.top + s.height() * 0.36f, s.right - s.width() * 0.08f, s.top + s.height() * 0.64f)
            fill.color = alpha(Color.rgb(0x2A, 0x26, 0x20), dlg)
            c.drawRoundRect(r2, 10 * d, 10 * d, fill)
            text.typeface = medium; text.color = alpha(screenInk, dlg)
            fit(I18n.t("Allow on this network?"), r2.width() - 10 * d, 9.5f * d)
            c.drawText(I18n.t("Allow on this network?"), r2.centerX(), r2.top + r2.height() * 0.34f, text)
            val bx = r2.centerX()
            val by = r2.bottom - r2.height() * 0.26f
            fill.color = alpha(gold, dlg)
            c.drawRoundRect(bx - 28 * d, by - 10 * d, bx + 28 * d, by + 10 * d, 10 * d, 10 * d, fill)
            text.color = alpha(Color.rgb(0x1E, 0x10, 0x02), dlg); text.typeface = bold
            c.drawText(I18n.t("Allow"), bx, by + 3.5f * d, text)
            val tp = seg(t, 2.0f, 2.4f)
            if (tp > 0f && tp < 1f) {
                fill.color = alpha(Color.WHITE, 0.5f * (1f - tp))
                c.drawCircle(bx, by, (8 + 10 * tp) * d, fill)
            }
        }
        if (t > 0.6f && t < 1.0f) {
            val rx = s.centerX()
            val ry = rowY(s, 1)
            fill.color = alpha(Color.WHITE, 0.45f)
            c.drawCircle(rx + s.width() * 0.3f, ry, 11 * d, fill)
        }
    }

    // ------------------------------------------------------------------ setup: pairing code

    private fun pair(c: Canvas, w: Float, h: Float, t: Float) {
        val s = android(c, w * 0.5f, h * 0.5f, h * 0.86f, screenA)
        settingsHeader(c, s, "Wireless debugging")
        settingsRow(c, s, 0, "Pair with QR code")
        settingsRow(c, s, 1, "Pair with pairing code", highlight = t < 1.2f)
        settingsRow(c, s, 2, "Paired devices")
        if (t > 0.5f && t < 0.9f) {
            val rx = s.centerX()
            val ry = rowY(s, 1)
            fill.color = alpha(Color.WHITE, 0.45f)
            c.drawCircle(rx, ry, 11 * d, fill)
        }
        val code = "482913"
        val dlg = seg(t, 1.0f, 1.25f) * (1f - seg(t, 5.0f, 5.3f))
        if (dlg > 0f) {
            fill.color = alpha(Color.BLACK, 0.45f * dlg)
            c.drawRoundRect(s, s.width() * 0.13f, s.width() * 0.13f, fill)
            r2.set(s.left + s.width() * 0.08f, s.top + s.height() * 0.42f, s.right - s.width() * 0.08f, s.top + s.height() * 0.66f)
            fill.color = alpha(Color.rgb(0x2A, 0x26, 0x20), dlg)
            c.drawRoundRect(r2, 10 * d, 10 * d, fill)
            text.typeface = medium; text.color = alpha(screenInk, 0.7f * dlg)
            fit(I18n.t("Wi-Fi pairing code"), r2.width() - 10 * d, 8.5f * d)
            c.drawText(I18n.t("Wi-Fi pairing code"), r2.centerX(), r2.top + r2.height() * 0.3f, text)
            text.typeface = bold; text.color = alpha(gold, dlg)
            fit("482 913", r2.width() - 12 * d, 15 * d)
            c.drawText("${code.substring(0, 3)} ${code.substring(3)}", r2.centerX(), r2.top + r2.height() * 0.68f, text)
        }
        // AstraDrop's notification slides down over it; the code goes in
        val n = easeOut(seg(t, 1.8f, 2.2f)) * (1f - seg(t, 4.6f, 4.9f))
        if (n > 0f) {
            val top = s.top + 6 * d - (1f - n) * 60 * d
            r2.set(s.left + 5 * d, top, s.right - 5 * d, top + s.height() * 0.26f)
            fill.color = alpha(Color.rgb(0x38, 0x33, 0x2B), n)
            c.drawRoundRect(r2, 9 * d, 9 * d, fill)
            fill.color = alpha(gold, n)
            c.drawCircle(r2.left + 11 * d, r2.top + 12 * d, 5 * d, fill)
            text.textAlign = Paint.Align.LEFT
            text.typeface = bold; text.textSize = 8.5f * d; text.color = alpha(screenInk, n)
            c.drawText("AstraDrop", r2.left + 20 * d, r2.top + 15 * d, text)
            // the reply field with the digits appearing
            val typed = ((t - 2.5f) / 0.22f).toInt().coerceIn(0, 6)
            val fy = r2.bottom - 16 * d
            fill.color = alpha(Color.WHITE, 0.12f * n)
            c.drawRoundRect(r2.left + 8 * d, fy - 9 * d, r2.right - 8 * d, fy + 9 * d, 9 * d, 9 * d, fill)
            text.typeface = medium; text.textSize = 9.5f * d
            text.color = alpha(if (typed == 0) Color.argb(140, 0xF4, 0xEE, 0xE4) else screenInk, n)
            c.drawText(if (typed == 0) I18n.t("Enter code") else code.substring(0, typed), r2.left + 15 * d, fy + 3.5f * d, text)
            text.textAlign = Paint.Align.CENTER
        }
        val ok = seg(t, 4.2f, 4.5f) * (1f - seg(t, 5.5f, 5.8f))
        if (ok > 0f) pill(c, s.centerX(), s.top + 3 * d, "Paired", p.ok, ok, 0f)
    }

    // ------------------------------------------------------------------ pieces

    /** Android phone body (gold rim, punch hole) centred at (cx, cy) with height [ph]; writes screen into [out]. */
    private fun android(c: Canvas, cx: Float, cy: Float, ph: Float, out: RectF = screenA): RectF {
        val pw = ph * 0.48f
        r1.set(cx - pw / 2, cy - ph / 2, cx + pw / 2, cy + ph / 2)
        fill.shader = null
        fill.color = Color.rgb(0x28, 0x23, 0x1D)
        c.drawRoundRect(r1, pw * 0.16f, pw * 0.16f, fill)
        stroke.strokeWidth = 1.3f * d
        stroke.color = alpha(gold, 0.58f)
        c.drawRoundRect(r1, pw * 0.16f, pw * 0.16f, stroke)
        out.set(r1.left + 3.5f * d, r1.top + 3.5f * d, r1.right - 3.5f * d, r1.bottom - 3.5f * d)
        fill.color = Color.rgb(0x0B, 0x0A, 0x09)
        c.drawRoundRect(out, pw * 0.13f, pw * 0.13f, fill)
        fill.color = Color.BLACK
        c.drawCircle(out.centerX(), out.top + 7 * d, 2.6f * d, fill)
        return out
    }

    /** iPhone body (silver rim, Dynamic Island); writes screen into [out]. */
    private fun iphone(c: Canvas, cx: Float, cy: Float, ph: Float, out: RectF = screenB): RectF {
        val pw = ph * 0.49f
        r1.set(cx - pw / 2, cy - ph / 2, cx + pw / 2, cy + ph / 2)
        fill.shader = null
        fill.color = Color.rgb(0xB2, 0xB4, 0xBA)
        c.drawRoundRect(r1, pw * 0.2f, pw * 0.2f, fill)
        stroke.strokeWidth = 1.0f * d
        stroke.color = Color.rgb(0xDF, 0xE0, 0xE5)
        c.drawRoundRect(r1, pw * 0.2f, pw * 0.2f, stroke)
        out.set(r1.left + 3 * d, r1.top + 3 * d, r1.right - 3 * d, r1.bottom - 3 * d)
        fill.color = Color.rgb(0x10, 0x12, 0x16)
        c.drawRoundRect(out, pw * 0.17f, pw * 0.17f, fill)
        fill.color = Color.BLACK
        c.drawRoundRect(out.centerX() - pw * 0.16f, out.top + 4 * d, out.centerX() + pw * 0.16f, out.top + 4 * d + pw * 0.1f, pw * 0.05f, pw * 0.05f, fill)
        return out
    }

    private fun setSlots(dst: IntArray, s0: Int, s1: Int, s2: Int, s3: Int) {
        dst[0] = s0
        dst[1] = s1
        dst[2] = s2
        dst[3] = s3
    }

    private fun landingScale(f: Float): Float = if (f <= 0f || f >= 1f) 1f else 1f + 0.14f * sin(PI.toFloat() * easeOut(f))

    private fun cellSize(s: RectF) = s.width() * 0.36f
    private fun cellX(s: RectF, i: Int): Float {
        val cs = cellSize(s)
        val gap = s.width() * 0.06f
        val x0 = s.centerX() - cs / 2 - gap / 2
        return x0 + (i % 2) * (cs + gap)
    }
    private fun cellY(s: RectF, i: Int): Float {
        val cs = cellSize(s)
        val gap = s.width() * 0.06f
        val y0 = s.top + s.height() * 0.3f
        return y0 + (i / 2) * (cs + gap)
    }

    private fun gridSlots(c: Canvas, s: RectF, slots: IntArray, a: Float, popSlot: Int = -1, popScale: Float = 1f) {
        val cs = cellSize(s)
        for (i in 0 until 4) {
            val x = cellX(s, i)
            val y = cellY(s, i)
            val sk = slots[i]
            if (sk >= 0) {
                val drawS = if (i == popSlot) cs * popScale else cs
                photo(c, x, y, drawS, sk, a, 0f)
            } else {
                fill.color = alpha(Color.WHITE, 0.06f * a)
                c.drawRoundRect(x - cs / 2, y - cs / 2, x + cs / 2, y + cs / 2, cs * 0.18f, cs * 0.18f, fill)
            }
        }
    }

    /** A tiny photo centred at (cx, cy), blitted cleanly from the pre-rendered tile bitmaps. */
    private fun photo(c: Canvas, cx: Float, cy: Float, s: Float, kind: Int, a: Float, rot: Float) {
        val bmp = photoBitmaps[kind % photoBitmaps.size]
        r2.set(cx - s / 2, cy - s / 2, cx + s / 2, cy + s / 2)
        bmpPaint.alpha = (a * 255f).toInt().coerceIn(0, 255)
        if (rot == 0f) {
            c.drawBitmap(bmp, null, r2, bmpPaint)
        } else {
            c.save()
            c.rotate(rot, cx, cy)
            c.drawBitmap(bmp, null, r2, bmpPaint)
            c.restore()
        }
    }

    private fun contentRows(c: Canvas, s: RectF, faint: Boolean = false) {
        val a = if (faint) 0.07f else 0.11f
        fill.color = alpha(Color.WHITE, a)
        val x0 = s.left + s.width() * 0.12f
        val x1 = s.right - s.width() * 0.12f
        r2.set(x0, s.top + s.height() * 0.14f, x0 + (x1 - x0) * 0.6f, s.top + s.height() * 0.14f + 5 * d)
        c.drawRoundRect(r2, 3 * d, 3 * d, fill)
        fill.color = alpha(gold, if (faint) 0.12f else 0.22f)
        c.drawCircle(s.centerX(), s.top + s.height() * 0.4f, s.width() * 0.17f, fill)
        fill.color = alpha(Color.WHITE, a)
        for (i in 0..2) {
            val y = s.top + s.height() * (0.62f + i * 0.08f)
            r2.set(x0, y, x1 - (if (i == 2) (x1 - x0) * 0.35f else 0f), y + 4 * d)
            c.drawRoundRect(r2, 2 * d, 2 * d, fill)
        }
    }

    /** iOS-style banner at the top of the iPhone screen. */
    private fun banner(c: Canvas, s: RectF, title: String, line: String, show: Float) {
        if (show <= 0f) return
        val e = easeOut(show)
        val top = s.top + 4 * d + (1f - e) * -30 * d
        r2.set(s.left + 4 * d, top, s.right - 4 * d, top + s.height() * 0.17f)
        fill.color = alpha(Color.rgb(0xF2, 0xF2, 0xF4), 0.97f * show)
        c.drawRoundRect(r2, 8 * d, 8 * d, fill)
        fill.color = alpha(gold, show)
        c.drawRoundRect(r2.left + 5 * d, r2.centerY() - 6 * d, r2.left + 17 * d, r2.centerY() + 6 * d, 3.5f * d, 3.5f * d, fill)
        text.textAlign = Paint.Align.LEFT
        // shrink to fit: translations and narrow phones would otherwise run past the banner
        val room = r2.right - (r2.left + 21 * d) - 5 * d
        val t1 = I18n.t(title)
        val t2 = I18n.t(line)
        text.typeface = bold; text.textSize = 7.5f * d; text.color = alpha(Color.rgb(0x18, 0x17, 0x1C), show)
        fit(t1, room, 7.5f * d)
        c.drawText(t1, r2.left + 21 * d, r2.centerY() - 1.5f * d, text)
        text.typeface = medium; text.color = alpha(Color.rgb(0x55, 0x55, 0x5C), show)
        fit(t2, room, 7.5f * d)
        c.drawText(t2, r2.left + 21 * d, r2.centerY() + 7.5f * d, text)
        text.textAlign = Paint.Align.CENTER
    }

    /** Text size [max] or smaller, so [s] fits in [room]. */
    private fun fit(s: String, room: Float, max: Float) {
        text.textSize = max
        val w = text.measureText(s)
        if (w > room && w > 0f) text.textSize = max * room / w
    }

    private fun qr(c: Canvas, r: RectF) {
        fill.color = Color.WHITE
        c.drawRoundRect(r, 4 * d, 4 * d, fill)
        val n = 11
        val cs = (r.width() - 4 * d) / n
        val x0 = r.left + 2 * d
        val y0 = r.top + 2 * d
        fill.color = Color.rgb(0x14, 0x12, 0x10)
        for (y in 0 until n) for (x in 0 until n) {
            val finder = (x < 3 && y < 3) || (x >= n - 3 && y < 3) || (x < 3 && y >= n - 3)
            if (finder) continue
            if (((x * 7 + y * 13 + x * y) % 5) < 2) c.drawRect(x0 + x * cs, y0 + y * cs, x0 + (x + 1) * cs, y0 + (y + 1) * cs, fill)
        }
        stroke.color = Color.rgb(0x14, 0x12, 0x10); stroke.strokeWidth = cs * 0.8f
        c.drawRect(x0 + cs * 0.4f, y0 + cs * 0.4f, x0 + 3 * cs - cs * 0.4f, y0 + 3 * cs - cs * 0.4f, stroke)
        c.drawRect(x0 + (n - 3) * cs + cs * 0.4f, y0 + cs * 0.4f, x0 + n * cs - cs * 0.4f, y0 + 3 * cs - cs * 0.4f, stroke)
        c.drawRect(x0 + cs * 0.4f, y0 + (n - 3) * cs + cs * 0.4f, x0 + 3 * cs - cs * 0.4f, y0 + n * cs - cs * 0.4f, stroke)
    }

    private fun brackets(c: Canvas, r: RectF, out: Float, color: Int) {
        stroke.color = color; stroke.strokeWidth = 2 * d
        val l = r.width() * 0.22f
        val x0 = r.left - out; val y0 = r.top - out; val x1 = r.right + out; val y1 = r.bottom + out
        c.drawLine(x0, y0, x0 + l, y0, stroke); c.drawLine(x0, y0, x0, y0 + l, stroke)
        c.drawLine(x1, y0, x1 - l, y0, stroke); c.drawLine(x1, y0, x1, y0 + l, stroke)
        c.drawLine(x0, y1, x0 + l, y1, stroke); c.drawLine(x0, y1, x0, y1 - l, stroke)
        c.drawLine(x1, y1, x1 - l, y1, stroke); c.drawLine(x1, y1, x1, y1 - l, stroke)
    }

    /** A label pill at the top of the scene. */
    private fun chip(c: Canvas, cx: Float, top: Float, label: String, a: Float) {
        if (a <= 0f) return
        @Suppress("NAME_SHADOWING") val label = I18n.t(label)
        text.typeface = medium; text.textSize = 11.5f * d
        fit(label, width - 40 * d, 11.5f * d)
        val tw = text.measureText(label)
        r2.set(cx - tw / 2 - 12 * d, top, cx + tw / 2 + 12 * d, top + 24 * d)
        fill.color = alpha(gold, 0.16f * a)
        c.drawRoundRect(r2, 12 * d, 12 * d, fill)
        stroke.color = alpha(gold, 0.55f * a); stroke.strokeWidth = 1 * d
        c.drawRoundRect(r2, 12 * d, 12 * d, stroke)
        text.color = alpha(gold, a)
        c.drawText(label, cx, top + 16 * d, text)
    }

    /** SolCube's island pill dropping out of the punch hole. */
    private fun pill(c: Canvas, cx: Float, top: Float, label: String, color: Int, inP: Float, outP: Float) {
        val show = easeBack(inP) * (1f - smooth(outP))
        if (show <= 0f) return
        @Suppress("NAME_SHADOWING") val label = I18n.t(label)
        text.typeface = medium; text.textSize = 9.5f * d
        val tw = text.measureText(label)
        val ph = 19 * d
        val pw = tw + ph + 12 * d
        c.save()
        c.translate(cx, top + ph / 2)
        val sc = 0.6f + 0.4f * show.coerceIn(0f, 1.1f)
        c.scale(sc, sc)
        val a = show.coerceIn(0f, 1f)
        r2.set(-pw / 2, -ph / 2, pw / 2, ph / 2)
        fill.color = alpha(Color.BLACK, 0.95f * a)
        c.drawRoundRect(r2, ph / 2, ph / 2, fill)
        val ix = -pw / 2 + ph * 0.55f
        fill.color = alpha(color, a)
        c.drawCircle(ix, 0f, 5.5f * d, fill)
        check(c, ix, 0f, 3f * d, alpha(Color.BLACK, a))
        text.color = alpha(Color.WHITE, a)
        text.textAlign = Paint.Align.LEFT
        c.drawText(label, ix + 9 * d, text.textSize * 0.36f, text)
        text.textAlign = Paint.Align.CENTER
        c.restore()
    }

    private fun bubble(c: Canvas, cx: Float, cy: Float, r: Float, lit: Float, nfc: Boolean) {
        val surface = if (light) Color.BLACK else Color.WHITE
        fill.color = blend(alpha(surface, 0.06f), alpha(gold, 0.24f), lit)
        c.drawCircle(cx, cy, r, fill)
        stroke.strokeWidth = 1.3f * d
        stroke.color = blend(alpha(surface, 0.16f), gold, lit)
        c.drawCircle(cx, cy, r, stroke)
        val col = blend(alpha(ink, 0.4f), ink, lit)
        stroke.color = col; stroke.strokeWidth = 2 * d
        if (nfc) {
            for (i in 0..2) {
                val rr = r * (0.2f + i * 0.2f)
                r2.set(cx - r * 0.3f - rr, cy - rr, cx - r * 0.3f + rr, cy + rr)
                c.drawArc(r2, -45f, 90f, false, stroke)
            }
        } else {
            for (i in 1..2) {
                val rr = r * 0.25f * i
                r2.set(cx - rr, cy - rr, cx + rr, cy + rr)
                c.drawArc(r2, 200f, 140f, false, stroke)
                c.drawArc(r2, 20f, 140f, false, stroke)
            }
            fill.color = col
            c.drawCircle(cx, cy, 2.2f * d, fill)
        }
    }

    private fun check(c: Canvas, cx: Float, cy: Float, s: Float, color: Int) {
        stroke.color = color; stroke.strokeWidth = max(1.3f * d, s * 0.4f)
        path.reset(); path.moveTo(cx - s, cy); path.lineTo(cx - s * 0.25f, cy + s * 0.7f); path.lineTo(cx + s, cy - s * 0.7f)
        c.drawPath(path, stroke)
    }

    private fun settingsHeader(c: Canvas, s: RectF, title: String) {
        @Suppress("NAME_SHADOWING") val title = I18n.t(title)
        text.textAlign = Paint.Align.LEFT
        text.typeface = bold; text.color = screenInk
        fit(title, s.width() * 0.82f, 11.5f * d)
        c.drawText(title, s.left + s.width() * 0.1f, s.top + s.height() * 0.15f, text)
        text.textAlign = Paint.Align.CENTER
    }

    private fun rowY(s: RectF, i: Int) = s.top + s.height() * (0.27f + i * 0.13f)

    private fun settingsRow(c: Canvas, s: RectF, i: Int, label: String, highlight: Boolean = false, switchOn: Float = -1f) {
        @Suppress("NAME_SHADOWING") val label = I18n.t(label)
        val cy = rowY(s, i)
        r2.set(s.left + s.width() * 0.06f, cy - s.height() * 0.055f, s.right - s.width() * 0.06f, cy + s.height() * 0.055f)
        fill.color = if (highlight) alpha(gold, 0.16f) else alpha(Color.WHITE, 0.05f)
        c.drawRoundRect(r2, 8 * d, 8 * d, fill)
        if (highlight) {
            stroke.color = alpha(gold, 0.6f); stroke.strokeWidth = 1 * d
            c.drawRoundRect(r2, 8 * d, 8 * d, stroke)
        }
        text.textAlign = Paint.Align.LEFT
        text.typeface = medium; text.textSize = 8.5f * d
        text.color = if (highlight) screenInk else alpha(screenInk, 0.6f)
        fit(label, r2.width() - 16 * d - (if (switchOn >= 0f) 30 * d else 0f), 8.5f * d)
        c.drawText(label, r2.left + 8 * d, cy + 3 * d, text)
        text.textAlign = Paint.Align.CENTER
        if (switchOn >= 0f) {
            val sw = 22 * d; val sh = 12 * d
            val x1 = r2.right - 7 * d
            r1.set(x1 - sw, cy - sh / 2, x1, cy + sh / 2)
            fill.color = blend(alpha(Color.WHITE, 0.25f), gold, switchOn)
            c.drawRoundRect(r1, sh / 2, sh / 2, fill)
            fill.color = Color.WHITE
            c.drawCircle(r1.left + sh / 2 + (sw - sh) * switchOn, cy, sh * 0.38f, fill)
        }
    }

    private fun toast(c: Canvas, s: RectF, label: String, a: Float) {
        if (a <= 0f) return
        @Suppress("NAME_SHADOWING") val label = I18n.t(label)
        text.typeface = medium
        fit(label, s.width() - 24 * d, 8.5f * d)
        val tw = text.measureText(label)
        val y = s.bottom - s.height() * 0.12f
        r2.set(s.centerX() - tw / 2 - 9 * d, y - 9 * d, s.centerX() + tw / 2 + 9 * d, y + 9 * d)
        fill.color = alpha(Color.rgb(0x3A, 0x35, 0x2E), a)
        c.drawRoundRect(r2, 9 * d, 9 * d, fill)
        text.color = alpha(screenInk, a)
        c.drawText(label, s.centerX(), y + 3 * d, text)
    }

    // ------------------------------------------------------------------ math

    private fun seg(t: Float, a: Float, b: Float) = ((t - a) / (b - a)).coerceIn(0f, 1f)
    private fun smooth(x: Float) = x * x * (3 - 2 * x)
    private fun easeOut(x: Float) = 1 - (1 - x) * (1 - x) * (1 - x)
    private fun easeInOut(x: Float) = if (x < 0.5f) 4 * x * x * x else 1 - (-2 * x + 2).let { it * it * it } / 2
    private fun easeBack(x: Float): Float {
        if (x <= 0f) return 0f
        val c1 = 1.70158f
        val c3 = c1 + 1
        return 1 + c3 * (x - 1) * (x - 1) * (x - 1) + c1 * (x - 1) * (x - 1)
    }
    private fun alpha(color: Int, a: Float) =
        Color.argb((Color.alpha(color) * a.coerceIn(0f, 1f)).toInt(), Color.red(color), Color.green(color), Color.blue(color))
    private fun blend(a: Int, b: Int, f: Float): Int {
        val x = f.coerceIn(0f, 1f)
        return Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * x).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * x).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * x).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * x).toInt(),
        )
    }
}
