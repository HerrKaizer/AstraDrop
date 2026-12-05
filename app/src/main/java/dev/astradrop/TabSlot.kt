package dev.astradrop

import android.content.Context
import android.graphics.Canvas
import android.view.Choreographer
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * One place on the page that iPhone, Android and Settings share: it holds each tab's card for that
 * place (or none) and shows the active tab's. The cards are the real, live views.
 *
 * Everything that changes the place's size runs on springs (critically damped, about half a
 * second, no bounce), so the cards below always glide instead of jumping:
 *  - a tab switch moves each card's weight towards 1 (shown) or 0 (hidden): the old content fades
 *    out while the new fades in, and a card with no counterpart folds open or shut, across as well
 *    as down;
 *  - a card changing height on its own (Start/Stop, devices found) moves its shown height along.
 * Glass places draw one live pane of their own (the cards' panes are taken off), so it stretches
 * with the place instead of two panes crossfading.
 */
class TabSlot(ctx: Context, private val pane: LiquidGlass?) : ViewGroup(ctx), Choreographer.FrameCallback {
    private val forTab = arrayOfNulls<View>(TABS)
    private val cards = ArrayList<View>()
    // per card: weight (shown-ness) and shown height (margins included), each a spring
    private var weight = FloatArray(0)
    private var weightV = FloatArray(0)
    private var weightTo = FloatArray(0)
    private var tall = FloatArray(0)
    private var tallV = FloatArray(0)
    private var tallTo = FloatArray(0)
    private val blurOf = HashMap<View, Float>()

    /** Two counterpart controls, one in each tab's card. */
    private class Morph(val a: View, val b: View)
    private val morphs = ArrayList<Morph>()
    private val ra = android.graphics.Rect()
    private val rb = android.graphics.Rect()
    private val old = android.graphics.Rect()

    /**
     * While the cards holding [a] and [b] swap, their glass leaves them and glides between the two
     * places, [a]'s colours crossfading into [b]'s: the button stays,
     * only its words change.
     */
    fun morph(a: View, b: View) {
        morphs += Morph(a, b)
        setWillNotDraw(false)
    }

    private fun cardOf(v: View): Int {
        var c: View? = v
        while (c != null && c.parent !== this) c = c.parent as? View
        return if (c == null) -1 else cards.indexOf(c)
    }

    private val lift = HashMap<View, Float>()

    private fun ownGlass(v: View, off: Boolean) {
        val g = v.background as? LiquidGlass ?: return
        if (g.suppressed == off) return
        g.suppressed = off
        // a raised disc keeps casting its shadow while its glass is away, and that shadow lands on
        // top of the gliding glass (drawn below the cards): a grey disc mid-switch. Lower it meanwhile.
        if (off) { if (v.elevation != 0f) { lift[v] = v.elevation; v.elevation = 0f } }
        else lift.remove(v)?.let { if (v.elevation == 0f) v.elevation = it }
        v.invalidate()
    }

    /** Draws each swapping pair's gliding glass (their own glass hidden meanwhile). */
    private fun drawMorphs(canvas: Canvas) {
        for (m in morphs) {
            val ia = cardOf(m.a); val ib = cardOf(m.b)
            val wa = if (ia >= 0) weight[ia].coerceIn(0f, 1f) else 0f
            val wb = if (ib >= 0) weight[ib].coerceIn(0f, 1f) else 0f
            // only while the two cards trade places: a card leaving for a tab without its counterpart
            // (Settings) fades its controls with it, no glass left behind on the other page
            val live = ticking && wa > 0.002f && wb > 0.002f && wa < 0.999f && wb < 0.999f &&
                m.a.visibility == VISIBLE && m.b.visibility == VISIBLE && m.a.width > 0 && m.b.width > 0
            ownGlass(m.a, live); ownGlass(m.b, live)
            if (!live) continue
            ra.set(0, 0, m.a.width, m.a.height); offsetDescendantRectToMyCoords(m.a, ra)
            rb.set(0, 0, m.b.width, m.b.height); offsetDescendantRectToMyCoords(m.b, rb)
            val t = wb / (wa + wb)
            fun lerp(x: Int, y: Int) = (x + (y - x) * t).roundToInt()
            val l = lerp(ra.left, rb.left); val tp = lerp(ra.top, rb.top)
            val r = lerp(ra.right, rb.right); val bt = lerp(ra.bottom, rb.bottom)
            // each view's own glass, drawn where the glide is: placed relative to its view, so it
            // still refracts what is really behind that spot
            // [a]'s glass at full strength, [b]'s laid over it as it arrives: a true crossfade of
            // their colours and rims, never paler in the middle
            fun paint(v: View, at: android.graphics.Rect, alpha: Float) {
                val g = v.background as? LiquidGlass ?: return
                if (alpha <= 0.004f) return
                old.set(g.bounds)
                g.suppressed = false
                g.setBounds(l - at.left, tp - at.top, r - at.left, bt - at.top)
                val save = if (alpha < 0.996f) canvas.saveLayerAlpha(l - 48f, tp - 48f, r + 48f, bt + 48f, (alpha * 255).roundToInt()) else canvas.save()
                canvas.translate(at.left.toFloat(), at.top.toFloat())
                g.draw(canvas)
                canvas.restoreToCount(save)
                g.bounds = old
                g.suppressed = true
            }
            // both leaving at once (a quick second switch): fade with them
            val both = (wa + wb).coerceAtMost(1f)
            paint(m.a, ra, both * m.a.alpha.coerceIn(0f, 1f))
            paint(m.b, rb, both * t * m.b.alpha.coerceIn(0f, 1f))
        }
    }

    private var paneTop = 0f
    private var paneBottom = 0f
    private var presence = 1f
    private var ticking = false
    private var lastFrame = 0L

    /** Called every frame while anything here moves (the pill's backdrop follows). */
    var onFrame: (() -> Unit)? = null

    /** True while a tab switch is still settling here: no taps on cards on their way in or out. */
    var switching = false
        private set

    init {
        clipChildren = false
        clipToPadding = false
        pane?.callback = this
        setWillNotDraw(pane == null)
    }

    /** Puts [card] (already built, with its margins) here for [tabs]; the same card may serve several. */
    fun hold(card: View?, vararg tabs: Int) {
        if (card == null) return
        if (card !in cards) {
            (card.parent as? ViewGroup)?.removeView(card)
            // the place's pane stands in for the card's own
            if (pane != null) surfaceOf(card).background = null
            val lp = card.layoutParams as? MarginLayoutParams ?: MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
            addView(card, lp)
            cards += card
            weight += 0f; weightV += 0f; weightTo += 0f
            tall += Float.NaN; tallV += 0f; tallTo += Float.NaN
        }
        tabs.forEach { forTab[it] = card }
    }

    /** Aims at [tab]'s card; with [animate] false it's there at once. */
    fun aim(tab: Int, animate: Boolean) {
        val want = forTab.getOrNull(tab)
        for (i in cards.indices) {
            weightTo[i] = if (cards[i] === want) 1f else 0f
            if (!animate) { weight[i] = weightTo[i]; weightV[i] = 0f }
        }
        switching = animate && cards.indices.any { abs(weight[it] - weightTo[it]) > EPS }
        if (switching) {
            // both cards draw while they swap
            cards.forEach { if (it.visibility == INVISIBLE) it.visibility = VISIBLE }
            tick()
        } else {
            settleWeights()
        }
        applyLook()
        requestLayout()
    }

    /** The height this place is heading for (the aimed card at its own height). */
    fun goalHeight(): Float = cards.indices.sumOf { i -> val t = tallTo[i]; if (t.isNaN()) 0.0 else (weightTo[i] * t).toDouble() }.toFloat()

    private fun tick() {
        if (ticking) return
        ticking = true
        lastFrame = 0L
        Choreographer.getInstance().postFrameCallback(this)
    }

    override fun doFrame(now: Long) {
        if (!ticking) return
        val dt = if (lastFrame == 0L) 1f / 120f else ((now - lastFrame) / 1e9f).coerceIn(0.001f, 0.05f)
        lastFrame = now
        val c = 2f * sqrt(STIFFNESS)
        var left = dt
        while (left > 0f) {
            val h = minOf(left, 1f / 240f)
            for (i in cards.indices) {
                weightV[i] += (-STIFFNESS * (weight[i] - weightTo[i]) - c * weightV[i]) * h
                weight[i] += weightV[i] * h
                if (!tall[i].isNaN()) {
                    tallV[i] += (-STIFFNESS * (tall[i] - tallTo[i]) - c * tallV[i]) * h
                    tall[i] += tallV[i] * h
                }
            }
            left -= h
        }
        val weightsMoving = cards.indices.any { abs(weight[it] - weightTo[it]) > EPS || abs(weightV[it]) > EPS * 10 }
        val tallMoving = cards.indices.any { !tall[it].isNaN() && (abs(tall[it] - tallTo[it]) > 0.5f || abs(tallV[it]) > 5f) }
        if (!weightsMoving && switching) { switching = false; settleWeights() }
        if (!weightsMoving) settleWeights()
        if (!tallMoving) for (i in cards.indices) { tall[i] = tallTo[i]; tallV[i] = 0f }
        ticking = weightsMoving || tallMoving
        applyLook()
        requestLayout()
        invalidate()
        if (!ticking) morphs.forEach { ownGlass(it.a, false); ownGlass(it.b, false) }
        onFrame?.invoke()
        if (ticking) Choreographer.getInstance().postFrameCallback(this)
    }

    private fun settleWeights() {
        for (i in cards.indices) {
            weight[i] = weightTo[i]; weightV[i] = 0f
            val c = cards[i]
            // hidden cards stay measured but take no touches and aren't read out
            if (c.visibility != GONE) c.visibility = if (weightTo[i] > 0f) VISIBLE else INVISIBLE
        }
    }

    /**
     * How much room card [i] takes. A lone card folding shut speeds up through its second half
     * (the spring's slow tail left a thin sliver hanging for a moment) and is gone a touch early.
     */
    private fun shown(i: Int): Float {
        val w = weight[i].coerceIn(0f, 1f)
        if (cards.indices.any { weightTo[it] > 0f }) return w
        val f = ramp(0.07f, 1f, w)
        return f * f * (1.6f - 0.6f * f)
    }

    private fun applyLook() {
        // how much of any card is here: 1 while two swap, 0 → 1 as a lone card folds open
        presence = cards.indices.sumOf { shown(it).toDouble() }.toFloat().coerceIn(0f, 1f)
        val s = FOLD + (1f - FOLD) * presence
        for (i in cards.indices) {
            val w = weight[i].coerceIn(0f, 1f)
            val c = cards[i]
            // a morph rather than a cut: both overlap, each blurred the further out it is, so the old
            // words melt into the new ones
            val f = if (weightTo[i] > 0f) ramp(0.12f, 0.9f, w) else ramp(0.1f, 0.85f, w)
            c.alpha = f * f * (3f - 2f * f)
            // Lite: fade without an offscreen copy of the card each frame
            c.forceHasOverlappingRendering(!Lite.on)
            // softens across the whole swap (eased), lighter than a smear
            val blur = (1f - w) * (1f - w) * (3f - 2f * (1f - w)) * BLUR_DP * resources.displayMetrics.density
            // Lite (slow GPU): no blur, a crossfade and scale only; re-blurring whole cards every frame is what drops it to 40-60 fps
            val want = blur >= 0.5f && w > 0f && !Lite.on
            if (want) {
                if (abs(blur - (blurOf[c] ?: -1f)) >= 0.25f) {
                    c.setRenderEffect(android.graphics.RenderEffect.createBlurEffect(blur, blur, android.graphics.Shader.TileMode.DECAL))
                    blurOf[c] = blur
                }
            } else if (blurOf.remove(c) != null) {
                c.setRenderEffect(null)
            }
            c.pivotX = c.width / 2f
            c.pivotY = 0f
            c.scaleX = s
            c.scaleY = s
        }
    }

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        var h = 0f
        var top = 0f
        var bottom = 0f
        for (i in cards.indices) {
            val c = cards[i]
            val lp = c.layoutParams as MarginLayoutParams
            var want = 0f
            if (c.visibility != GONE) {
                val cw = MeasureSpec.makeMeasureSpec(max(0, w - lp.leftMargin - lp.rightMargin), MeasureSpec.EXACTLY)
                c.measure(cw, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
                want = (lp.topMargin + c.measuredHeight + lp.bottomMargin).toFloat()
            }
            if (tall[i].isNaN() || !isLaidOut) {
                tall[i] = want; tallTo[i] = want; tallV[i] = 0f
            } else if (want != tallTo[i]) {
                // its own height changed: glide there
                tallTo[i] = want
                tick()
            }
            val k = shown(i)
            h += k * tall[i]
            top += k * lp.topMargin
            bottom += k * lp.bottomMargin
        }
        paneTop = top
        paneBottom = h - bottom
        setMeasuredDimension(w, h.roundToInt())
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        for (c in cards) {
            if (c.visibility == GONE) continue
            val lp = c.layoutParams as MarginLayoutParams
            c.layout(lp.leftMargin, lp.topMargin, lp.leftMargin + c.measuredWidth, lp.topMargin + c.measuredHeight)
            c.pivotX = c.measuredWidth / 2f
        }
    }

    /** Where the pane is now: narrower as a lone card folds, as tall as the place minus margins. */
    private fun paneLeft() = width * (1f - (FOLD + (1f - FOLD) * presence)) / 2f

    override fun onDraw(canvas: Canvas) {
        val p = pane
        if (p != null && paneBottom - paneTop >= 1f && presence > 0.001f) {
            val inset = paneLeft()
            p.setBounds(inset.roundToInt(), paneTop.roundToInt(), (width - inset).roundToInt(), paneBottom.roundToInt())
            p.draw(canvas)
        }
        if (morphs.isNotEmpty()) drawMorphs(canvas)
    }

    override fun drawChild(canvas: Canvas, child: View, drawingTime: Long): Boolean {
        if (!ticking) return super.drawChild(canvas, child, drawingTime)
        // while it changes, a card shows only inside the pane (or the place) as it is right now
        canvas.save()
        if (pane != null) {
            val inset = paneLeft()
            canvas.clipRect(inset, paneTop, width - inset, paneBottom)
        } else {
            canvas.clipRect(0, 0, width, height)
        }
        val r = super.drawChild(canvas, child, drawingTime)
        canvas.restore()
        return r
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (ticking) Choreographer.getInstance().removeFrameCallback(this)
        ticking = false
    }

    override fun verifyDrawable(who: android.graphics.drawable.Drawable) = who === pane || super.verifyDrawable(who)

    override fun onInterceptTouchEvent(ev: MotionEvent) = switching

    @Suppress("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent) = switching

    override fun checkLayoutParams(p: LayoutParams?) = p is MarginLayoutParams
    override fun generateDefaultLayoutParams() = MarginLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    override fun generateLayoutParams(p: LayoutParams?) = MarginLayoutParams(p)
    override fun generateLayoutParams(attrs: android.util.AttributeSet?) = MarginLayoutParams(context, attrs)

    companion object {
        const val TABS = 3
        /** Spring stiffness: about 0.35 s to settle (0.7× the first time: 170 / 0.7²). */
        private const val STIFFNESS = 347f
        /** How blurred a card is when it is fully out, in dp: the swap reads as one text melting into the next. */
        private const val BLUR_DP = 9f
        private const val EPS = 0.002f
        /** A lone card folds to this fraction of its width as it shuts (and opens from it). */
        private const val FOLD = 0.6f

        fun ramp(s: Float, e: Float, f: Float) = ((f - s) / (e - s)).coerceIn(0f, 1f)

        /** The glass pane of a card: itself, or a wrapper's first child (Nearby devices). */
        fun surfaceOf(card: View): View =
            if (card.background is LiquidGlass) card
            else (card as? ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0)?.takeIf { it.background is LiquidGlass } ?: card
    }
}
