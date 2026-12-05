package dev.astradrop

import android.app.Activity
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/** SolCube's controls for AstraDrop's screens: glass panes, gold buttons, outlined buttons, labels. */
class Ui(val ctx: Context) {
    val p = Look.palette(ctx)
    val dark = Look.isDark(ctx)
    val density = ctx.resources.displayMetrics.density
    val Int.dp: Int get() = (this * density).toInt()

    val regular get() = Look.font(ctx, 400)
    val medium get() = Look.font(ctx, 560)
    val bold get() = Look.font(ctx, 680)

    /** Plain strings are English keys and come out in the app's language (see I18n); styled text is used as is. */
    fun label(t: CharSequence, size: Float, color: Int = p.fg, weight: Int = 400) = TextView(ctx).apply {
        text = if (t is String) I18n.t(t) else t
        textSize = size
        setTextColor(color)
        typeface = Look.font(ctx, weight)
    }

    fun body(t: CharSequence, size: Float = 14.5f, color: Int = p.sub) = label(t, size, color).apply {
        setLineSpacing(0f, 1.18f)
    }

    /** Liquid glass pane: level 0 on the wallpaper, 1 inside a card, 2 inside a small card. */
    fun glass(radius: Int, tint: Int? = null, level: Int = 1, stroke: Int = 0): Drawable =
        LiquidGlass(radius.toFloat(), dark, density, level = level, tint = tint, stroke = stroke)

    /** Gold glass by night (rim + halo), ink glass by day. */
    fun gold(radius: Int, level: Int = 1): Drawable =
        LiquidGlass(radius.toFloat(), dark, density, level = level, tint = p.fill, shine = p.fillShine,
            shadow = p.halo == 0, halo = p.halo, stroke = p.fillStroke)

    /** Outlined button glass: a visible tint and rim, so it reads as a button even in a pop-up. */
    fun outline(radius: Int, level: Int = 1): Drawable =
        LiquidGlass(radius.toFloat(), dark, density, level = level, tint = p.btn, stroke = p.btnStroke)

    /** Liquid glass text field background inside cards and pop-ups. */
    fun fieldGlass(radius: Int = 14): Drawable =
        glass(radius.dp, level = 1, stroke = p.btnStroke)

    fun ripple(radius: Int): Drawable = RippleDrawable(
        ColorStateList.valueOf(alpha(p.fg, 0.14f)), null,
        GradientDrawable().apply { cornerRadius = radius * ROUND; setColor(Color.WHITE) },
    )

    /**
     * SolCube's pill button. Filled = gold (the main action), else outlined. The ripple is the
     * foreground: as a background it would clip the gold halo to a box.
     */
    fun button(t: CharSequence, filled: Boolean, size: Float = 15f, radius: Int = 24, level: Int = 1, onClick: () -> Unit) =
        label(t, size, if (filled) p.onAccent else p.fg, 640).apply {
            gravity = Gravity.CENTER
            maxLines = 2
            setLineSpacing(0f, 1.08f)
            ellipsize = TextUtils.TruncateAt.END
            setPadding(16.dp, 0, 16.dp, 0)
            background = if (filled) gold(radius.dp, level) else outline(radius.dp, level)
            foreground = ripple(radius.dp)
            setOnClickListener { onClick() }
        }

    fun setFilled(v: TextView, filled: Boolean, radius: Int = 24, level: Int = 1) {
        v.setTextColor(if (filled) p.onAccent else p.fg)
        v.background = if (filled) gold(radius.dp, level) else outline(radius.dp, level)
    }

    /** Big card on the wallpaper. */
    fun card(pad: Int = 18) = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        background = glass(24.dp, level = 0)
        setPadding(pad.dp, pad.dp, pad.dp, pad.dp)
    }

    fun alpha(color: Int, a: Float) =
        Color.argb((Color.alpha(color) * a.coerceIn(0f, 1f)).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    @Suppress("DEPRECATION")
    fun styleBars(a: Activity) {
        val w = a.window
        w.statusBarColor = Color.TRANSPARENT
        w.navigationBarColor = Color.TRANSPARENT
        w.isNavigationBarContrastEnforced = false
        w.decorView.setBackgroundColor(p.base)
        w.setDecorFitsSystemWindows(false)
        val f = WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
        w.insetsController?.setSystemBarsAppearance(if (dark) 0 else f, f)
    }

    /**
     * A pop-up in SolCube's style: liquid glass over the blurred screen behind it, title, text,
     * optional content, and one or two buttons (the positive one gold). Resizes dynamically to fit
     * content across all languages.
     */
    fun dialog(
        title: CharSequence,
        message: CharSequence? = null,
        content: View? = null,
        positive: String? = null,
        negative: String? = null,
        onNegative: (() -> Unit)? = null,
        onPositive: (() -> Unit)? = null,
    ): Dialog {
        val d = PopDialog(ctx)
        val blur = Build.VERSION.SDK_INT >= 31 &&
            ctx.getSystemService(WindowManager::class.java).isCrossWindowBlurEnabled
        val cardW = minOf(ctx.resources.displayMetrics.widthPixels - 32.dp, 420.dp)
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(22.dp, 22.dp, 22.dp, 18.dp)
            background = LiquidGlass(30.dp.toFloat(), dark, density, level = 0, tint = LiquidGlass.popupTint(dark), shadow = true)
        }
        root.addView(label(title, 21f, p.fg, 680).apply { letterSpacing = -0.01f },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 8.dp })
        val inner = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; clipChildren = true; clipToPadding = true }
        message?.let { inner.addView(body(it, 15f, alpha(p.fg, if (dark) 0.84f else 0.80f))) }
        content?.let {
            inner.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (message != null) topMargin = 14.dp })
        }
        val maxScrollH = (ctx.resources.displayMetrics.heightPixels * 0.62f).toInt()
        val scrollWrap = FrameLayout(ctx).apply {
            clipChildren = true
            clipToPadding = true
            addView(MaxHeightScrollView(ctx, maxScrollH).apply {
                isVerticalScrollBarEnabled = false
                clipChildren = true
                clipToPadding = true
                clipToOutline = true
                outlineProvider = android.view.ViewOutlineProvider.BOUNDS
                addView(inner)
            }, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        root.addView(scrollWrap, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        if (positive != null || negative != null) {
            val pos = positive?.let { I18n.t(it) }
            val neg = negative?.let { I18n.t(it) }
            val posBtn = pos?.let {
                button(android.text.SpannableString(it), true, 14.5f, 22) { d.dismiss(); onPositive?.invoke() }.apply {
                    minimumHeight = 46.dp; setPadding(14.dp, 10.dp, 14.dp, 10.dp)
                }
            }
            val negBtn = neg?.let {
                button(android.text.SpannableString(it), false, 14.5f, 22) { d.dismiss(); onNegative?.invoke() }.apply {
                    minimumHeight = 46.dp; setPadding(14.dp, 10.dp, 14.dp, 10.dp)
                }
            }
            val half = (cardW - 44.dp - 10.dp) / 2f - 28.dp
            val stack = posBtn != null && negBtn != null &&
                (posBtn.paint.measureText(pos) > half || negBtn.paint.measureText(neg) > half)
            val row = LinearLayout(ctx).apply {
                orientation = if (stack) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
                clipChildren = false
                clipToPadding = false
            }
            fun lp(first: Boolean) = if (stack) LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (!first) topMargin = 10.dp }
                else LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (!first) leftMargin = 10.dp }
            if (stack) {
                row.addView(posBtn, lp(true)); row.addView(negBtn, lp(false))
            } else {
                negBtn?.let { row.addView(it, lp(true)) }
                posBtn?.let { row.addView(it, lp(negBtn == null)) }
            }
            root.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 18.dp })
        }
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.setContentView(FrameLayout(ctx).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(14.dp, 10.dp, 14.dp, 18.dp)
            addView(root, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        })
        d.window?.apply {
            setBackgroundDrawable(GradientDrawable().apply { setColor(Color.TRANSPARENT) })
            setLayout(minOf(ctx.resources.displayMetrics.widthPixels - 4.dp, cardW + 28.dp), WRAP_CONTENT)
            if (blur) addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
            // the card, the dim and the blur behind move together (ours), not the system's window fade
            setWindowAnimations(0)
            OverlayBackdrop.attach(decorView, ctx, strongBlur = true)
        }
        d.setup(root, if (dark) 0.45f else 0.25f, if (blur) 22.dp else 0)
        d.show()
        return d
    }

    /** A list to pick one from (the current one ticked); [onPick] gets its index. */
    fun choose(
        title: String,
        options: List<String>,
        selected: Int,
        subtitles: List<String>? = null,
        onPick: (Int) -> Unit,
    ): Dialog {
        val list = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 4.dp, 0, 4.dp)
            background = glass(20.dp, level = 1, stroke = p.btnStroke)
        }
        var dlg: Dialog? = null
        options.forEachIndexed { i, o ->
            if (i > 0) list.addView(View(ctx).apply { setBackgroundColor(alpha(p.fg, 0.08f)) },
                LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { leftMargin = 14.dp; rightMargin = 14.dp })
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14.dp, 12.dp, 14.dp, 12.dp)
                foreground = ripple(14.dp)
                setOnClickListener { dlg?.dismiss(); onPick(i) }
            }
            val sub = subtitles?.getOrNull(i)
            if (sub.isNullOrEmpty()) {
                row.addView(label(o, 15.5f, p.fg, if (i == selected) 640 else 440), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            } else {
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                col.addView(label(o, 15.5f, p.fg, if (i == selected) 640 else 440))
                col.addView(label(sub, 12.5f, p.sub).apply {
                    setPadding(0, 2.dp, 0, 0)
                    setLineSpacing(0f, 1.15f)
                })
                row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = 8.dp })
            }
            if (i == selected) row.addView(label("✓", 15f, p.link, 700))
            list.addView(row)
        }
        dlg = dialog(title, content = list, negative = "Cancel")
        return dlg
    }
}

/**
 * A pop-up that comes in and goes out: the card springs up from a little smaller and lower with a
 * slight overshoot as the screen behind dims and blurs, and on any close (a button, Back, a tap
 * outside, code) it shrinks and fades away before the window goes.
 */
class PopDialog(ctx: Context) : Dialog(ctx) {
    private var card: View? = null
    private var dim = 0f
    private var blurPx = 0
    private var closing = false
    private var backdrop: android.animation.ValueAnimator? = null

    fun setup(card: View, dim: Float, blurPx: Int) {
        this.card = card; this.dim = dim; this.blurPx = blurPx
    }

    /** Dim and blur behind at [f] of full (0..1). */
    private fun behind(f: Float) {
        val w = window ?: return
        w.attributes = w.attributes.apply {
            dimAmount = dim * f
            if (blurPx > 0 && Build.VERSION.SDK_INT >= 31) blurBehindRadius = (blurPx * f).toInt()
        }
    }

    private fun fadeBehind(to: Float, ms: Long, onEnd: (() -> Unit)? = null) {
        backdrop?.cancel()
        val from = (window?.attributes?.dimAmount ?: 0f) / dim.coerceAtLeast(0.001f)
        backdrop = android.animation.ValueAnimator.ofFloat(from, to).apply {
            duration = ms
            interpolator = DecelerateInterpolator(1.5f)
            addUpdateListener { behind(it.animatedValue as Float) }
            if (onEnd != null) addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(a: android.animation.Animator) = onEnd()
            })
            start()
        }
    }

    override fun show() {
        closing = false
        behind(0f)
        super.show()
        val c = card ?: return
        val d = c.resources.displayMetrics.density
        c.alpha = 0f; c.scaleX = 0.86f; c.scaleY = 0.86f; c.translationY = 18f * d
        c.animate().alpha(1f).setDuration(180L).setInterpolator(DecelerateInterpolator(1.5f)).start()
        c.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(380L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.1f))
            .start()
        fadeBehind(1f, 260L)
    }

    override fun isShowing() = super.isShowing() && !closing

    private fun realDismiss() = super.dismiss()

    override fun dismiss() {
        if (closing) return
        val c = card
        val act = generateSequence(context) { (it as? android.content.ContextWrapper)?.baseContext }.take(12).filterIsInstance<Activity>().firstOrNull()
        if (c == null || !super.isShowing() || act == null || act.isFinishing || act.isDestroyed) {
            super.dismiss(); return
        }
        closing = true
        c.animate().cancel()
        c.animate().alpha(0f).scaleX(0.92f).scaleY(0.92f).translationY(6f * c.resources.displayMetrics.density)
            .setDuration(170L).setInterpolator(android.view.animation.AccelerateInterpolator(1.4f))
            .start()
        fadeBehind(0f, 190L) {
            runCatching { realDismiss() }
        }
    }
}

/**
 * A floating menu that grows out of the spot it was opened from (with a slight overshoot) and
 * shrinks back into it when closed. [card] is the menu's glass inside [content].
 */
class PopMenu(content: View, private val card: View) :
    android.widget.PopupWindow(content, WRAP_CONTENT, WRAP_CONTENT, true) {
    private var closing = false

    init { animationStyle = 0 }

    /** Call right after showing; the pivot is where it grows from, in [card]'s own pixels. */
    fun popIn(pivotX: Float, pivotY: Float) {
        card.pivotX = pivotX; card.pivotY = pivotY
        card.alpha = 0f; card.scaleX = 0.55f; card.scaleY = 0.55f
        card.animate().alpha(1f).setDuration(140L).setInterpolator(DecelerateInterpolator(1.5f)).start()
        card.animate().scaleX(1f).scaleY(1f).setDuration(340L)
            .setInterpolator(android.view.animation.OvershootInterpolator(1.0f)).start()
    }

    override fun dismiss() {
        if (closing) return
        if (!isShowing) { super.dismiss(); return }
        closing = true
        card.animate().cancel()
        card.animate().alpha(0f).scaleX(0.7f).scaleY(0.7f).setDuration(160L)
            .setInterpolator(android.view.animation.AccelerateInterpolator(1.3f))
            .withEndAction { runCatching { realDismiss() } }.start()
    }

    /** Gone at once (the screen is going away). */
    fun dismissNow() {
        card.animate().cancel()
        closing = true
        runCatching { realDismiss() }
    }

    private fun realDismiss() = super.dismiss()
}

/** ScrollView that wraps its content cleanly and caps height at [maxHeightPx] so dialogs resize dynamically. */
class MaxHeightScrollView(ctx: Context, private val maxHeightPx: Int) : ScrollView(ctx) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val mode = MeasureSpec.getMode(heightMeasureSpec)
        val size = MeasureSpec.getSize(heightMeasureSpec)
        val cap = if (mode == MeasureSpec.UNSPECIFIED) maxHeightPx else minOf(maxHeightPx, size)
        super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
    }
}

/** Wrapping row for pills and action chips across any language length. */
class FlowRow(
    ctx: Context,
    private val hGap: Int,
    private val vGap: Int,
    private val centered: Boolean = false,
) : ViewGroup(ctx) {
    init {
        clipChildren = false
        clipToPadding = false
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val avail = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED) {
            Int.MAX_VALUE
        } else {
            (MeasureSpec.getSize(widthMeasureSpec) - paddingLeft - paddingRight).coerceAtLeast(1)
        }
        val cwSpec = if (avail == Int.MAX_VALUE) MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
        else MeasureSpec.makeMeasureSpec(avail, MeasureSpec.AT_MOST)
        val chSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)

        var rowW = 0
        var rowH = 0
        var maxRowW = 0
        var totalH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            c.measure(cwSpec, chSpec)
            val cw = c.measuredWidth
            val ch = c.measuredHeight
            val need = if (rowW == 0) cw else rowW + hGap + cw
            if (rowW > 0 && need > avail) {
                maxRowW = maxOf(maxRowW, rowW)
                totalH += rowH + vGap
                rowW = cw
                rowH = ch
            } else {
                rowW = need
                rowH = maxOf(rowH, ch)
            }
        }
        maxRowW = maxOf(maxRowW, rowW)
        totalH += rowH
        val w = if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.EXACTLY) {
            MeasureSpec.getSize(widthMeasureSpec)
        } else {
            (maxRowW + paddingLeft + paddingRight).coerceAtMost(
                if (MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.AT_MOST) MeasureSpec.getSize(widthMeasureSpec) else Int.MAX_VALUE
            )
        }
        val h = totalH + paddingTop + paddingBottom
        setMeasuredDimension(w, resolveSize(h, heightMeasureSpec))
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val avail = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
        val rows = ArrayList<Pair<Int, List<View>>>()
        var cur = ArrayList<View>()
        var rowW = 0
        var rowH = 0
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            if (c.visibility == GONE) continue
            val cw = c.measuredWidth
            val ch = c.measuredHeight
            val need = if (rowW == 0) cw else rowW + hGap + cw
            if (rowW > 0 && need > avail) {
                rows.add(rowW to cur)
                cur = ArrayList()
                rowW = cw
                rowH = ch
            } else {
                rowW = need
                rowH = maxOf(rowH, ch)
            }
            cur.add(c)
        }
        if (cur.isNotEmpty()) rows.add(rowW to cur)

        var y = paddingTop
        for ((rw, list) in rows) {
            val rh = list.maxOf { it.measuredHeight }
            var x = paddingLeft + if (centered) ((avail - rw) / 2).coerceAtLeast(0) else 0
            for (c in list) {
                val top = y + (rh - c.measuredHeight) / 2
                c.layout(x, top, x + c.measuredWidth, top + c.measuredHeight)
                x += c.measuredWidth + hGap
            }
            y += rh + vGap
        }
    }
}
