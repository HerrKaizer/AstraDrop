package dev.astradrop

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/**
 * First-run tour: what AstraDrop does across its three sections (iPhone, Android, Settings),
 * in six slides with live animations drawn in code (TourDemo).
 */
class TourActivity : Activity() {

    companion object {
        private const val KEY = "tour_seen"
        fun seen(ctx: Context) = ctx.getSharedPreferences("astradrop", MODE_PRIVATE).getBoolean(KEY, false)
        private fun setSeen(ctx: Context) = ctx.getSharedPreferences("astradrop", MODE_PRIVATE).edit().putBoolean(KEY, true).apply()
    }

    private class Slide(
        val badge: String,
        val icon: Int?,
        val title1: String,
        val title2: String,
        val demo: TourDemo.Kind,
        val text: String,
    )

    private val slides = listOf(
        Slide(
            "WELCOME",
            null,
            "One app for",
            "every device.",
            TourDemo.Kind.SECTIONS,
            "AstraDrop sends photos, videos, and files between this phone and your other devices — no cable, no cloud, no account. It has three tabs at the bottom: **iPhone** for iPhones, iPads, and computers, **Android** for Android phones and PCs with Quick Share, and **Settings**.",
        ),
        Slide(
            "IPHONE & COMPUTER",
            BottomNavPill.ICON_SHARE,
            "iPhone, iPad,",
            "and any browser.",
            TourDemo.Kind.TAP,
            "The other device doesn't need an app: AstraDrop opens a web page in its browser, where it can save your files and send you its own. Both need to be on the same Wi-Fi, or the other device joins this phone's **Hotspot**.\n\nTo open the page on an **iPhone**, hold it against the back of this phone (**NFC**) or scan the **QR code** with its Camera. On a **computer**, tap **Connect** under Computer, type the address into its browser, and enter the one-time code.",
        ),
        Slide(
            "PAIRED DEVICES",
            BottomNavPill.ICON_SHARE,
            "Pair once,",
            "skip the tap.",
            TourDemo.Kind.PAIRED,
            "On AstraDrop's web page, tap **Set up** and allow notifications (on an iPhone, first add the page to the Home Screen; on a computer, just allow them in the browser). The device then gets its own tile in AstraDrop: tap it, and the device gets a notification that opens your files — no NFC, QR code, or address needed.\n\nWith **Paired devices can wake AstraDrop** on in Settings, they can also ask to send you files while sharing is off.",
        ),
        Slide(
            "ANDROID",
            BottomNavPill.ICON_ANDROID,
            "Quick Share",
            "for Android & PC.",
            TourDemo.Kind.QUICKSHARE,
            "The **Android** tab uses Quick Share, which is built into Android phones and available for Windows PCs. It works over **Wi-Fi and Bluetooth**, so no QR code or link is needed. Tap a nearby device to send.\n\nWhen someone sends you files, you accept each time — or tap **Accept all for 10 min** to take everything without asking.",
        ),
        Slide(
            "BOTH WAYS",
            null,
            "Pick once,",
            "send both ways.",
            TourDemo.Kind.SHARED_QUEUE,
            "Files you pick wait in your **Sending** list, ready for both the iPhone and Android tabs. Files sent to you show up under **Received** and are saved to your **Gallery**, in an AstraDrop folder.\n\nBig photos and videos can be **compressed** into smaller copies: tap **Compress** in your Sending list here, or the other person taps **Compress** on the web page before saving.",
        ),
        Slide(
            "SETTINGS",
            BottomNavPill.ICON_SETTINGS,
            "Autopilot:",
            "less tapping.",
            TourDemo.Kind.AUTO,
            "**Autopilot** saves you taps: it turns NFC on while AstraDrop is open and off when you close it, and turns your hotspot on with one tap. It needs a one-time setup of about two minutes.\n\nOther **Settings**: light or dark theme, compression, converting RAW photos to JPEG, an access PIN, and where received files are saved.",
        ),
    )

    private lateinit var ui: Ui
    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
    private val interp = PathInterpolator(0.2f, 0f, 0f, 1f)
    private lateinit var host: FrameLayout
    private lateinit var counter: TextView
    private lateinit var backBtn: TextView
    private lateinit var nextBtn: TextView
    private lateinit var setupBtn: TextView
    private val dots = mutableListOf<View>()
    private var current: View? = null
    private var index = 0
    /** The screen's side margin: a slide reaches into it, so its cards' shadows aren't cut at the sides. */
    private var sidePad = 18
    /**
     * How far the stage reaches down behind the dots and buttons, to the screen's bottom edge: a
     * slide's cards pass behind them instead of being cut off above them. The slide keeps it as
     * bottom padding, so its end can still scroll up clear of the buttons.
     */
    private var under = 0
    /** Where the header ends: the slide starts below it, and what scrolls up past it shows blurred. */
    private var stageTop = 0
    private lateinit var blur: HeaderBlur
    private val backCallback = android.window.OnBackInvokedCallback {
        if (index > 0) show(index - 1, -1) else finishTour(setup = false)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        I18n.refresh(this)
        setTheme(if (Look.isDark(this)) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        Look.lockPhonePortrait(this)
        ui = Ui(this)
        ui.styleBars(this)
        index = savedInstanceState?.getInt("index", 0) ?: 0
        setContentView(build())
        show(index, 1, animate = false)
        onBackInvokedDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback)
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putInt("index", index)
    }

    private fun finishTour(setup: Boolean) {
        setSeen(this)
        if (setup) startActivity(Intent(this, SetupActivity::class.java))
        finish()
    }

    private fun build(): View {
        val p = ui.p
        val root = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        root.addView(GlassBackdrop(this), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }

        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 8.dp.toFloat()) }
            }
        }, LinearLayout.LayoutParams(28.dp, 28.dp).apply { rightMargin = 9.dp })
        top.addView(ui.label("AstraDrop", 20f, p.fg, 680).apply { letterSpacing = -0.02f })
        counter = ui.label("", 11.5f, p.sub, 560).apply {
            setPadding(9.dp, 3.dp, 9.dp, 3.dp)
            background = ui.glass(11.dp, level = 1)
        }
        top.addView(counter, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
        top.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        top.addView(ui.label("Skip", 13f, p.sub, 640).apply {
            setPadding(13.dp, 6.dp, 13.dp, 6.dp)
            background = ui.glass(15.dp, level = 1)
            foreground = ui.ripple(15.dp)
            setOnClickListener { confirmSkip() }
        })
        col.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 14.dp })

        // The stage is its own layer under this column, the whole screen: the column keeps an empty
        // gap for it, and its header, dots and buttons draw on top. The slide is cut off at the
        // header; a blurred copy of it shows behind the header instead, so text scrolls away softly.
        host = FrameLayout(this)
        root.addView(host, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        blur = HeaderBlur()
        root.addView(blur, FrameLayout.LayoutParams(MATCH_PARENT, 0))
        val gap = View(this)
        col.addView(gap, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        gap.addOnLayoutChangeListener { v, _, t, _, b, _, _, _, _ ->
            val u = (root.height - b).coerceAtLeast(0)
            if (t != stageTop || u != under) v.post {
                under = u
                stageTop = t
                host.clipBounds = android.graphics.Rect(-100_000, t, 100_000, 100_000)
                blur.layoutParams = (blur.layoutParams as FrameLayout.LayoutParams).apply { height = t + blurFade.dp }
                for (i in 0 until host.childCount) fitSlide(host.getChildAt(i))
                blur.sync()
            }
        }

        val dotsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
        dots.clear()
        for (i in slides.indices) {
            val dot = View(this).apply {
                background = GradientDrawable().apply { cornerRadius = 3.dp.toFloat() }
                setOnClickListener { if (i != index) show(i, if (i > index) 1 else -1) }
            }
            dots += dot
            dotsRow.addView(dot, LinearLayout.LayoutParams(7.dp, 6.dp).apply { if (i > 0) leftMargin = 6.dp })
        }
        col.addView(dotsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp; bottomMargin = 14.dp })

        // The last slide's main action: a big gold button that breathes, resizing dynamically for any language.
        setupBtn = ui.button(setupLabel(), filled = true, size = 17f, radius = 30, level = 0) { finishTour(setup = true) }.apply {
            maxLines = 3
            minimumHeight = 68.dp
            setPadding(20.dp, 12.dp, 20.dp, 12.dp)
            setLineSpacing(2.dp.toFloat(), 1f)
        }
        col.addView(setupBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 10.dp })
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        // a drawn arrow: rounded strokes, centred in the pill, the same weight as the Next label
        backBtn = object : TextView(this) {
            val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                style = android.graphics.Paint.Style.STROKE
                strokeCap = android.graphics.Paint.Cap.ROUND
                strokeJoin = android.graphics.Paint.Join.ROUND
                strokeWidth = 2.2f * resources.displayMetrics.density
                color = p.fg
            }
            val path = android.graphics.Path()
            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val d = resources.displayMetrics.density
                val cx = width / 2f; val cy = height / 2f
                val s = 8f * d
                path.reset()
                path.moveTo(cx + s, cy); path.lineTo(cx - s, cy)
                path.moveTo(cx - s + 6.5f * d, cy - 6.5f * d); path.lineTo(cx - s, cy); path.lineTo(cx - s + 6.5f * d, cy + 6.5f * d)
                canvas.drawPath(path, pen)
            }
        }.apply {
            contentDescription = I18n.t("Back")
            gravity = Gravity.CENTER
            background = ui.outline(26.dp, level = 0)
            foreground = ui.ripple(26.dp)
            setOnClickListener { if (index > 0) show(index - 1, -1) }
        }
        row.addView(backBtn, LinearLayout.LayoutParams(56.dp, 52.dp).apply { rightMargin = 10.dp })
        nextBtn = ui.button("Next", filled = true, size = 16f, radius = 26, level = 0) {
            if (index < slides.lastIndex) show(index + 1, 1) else finishTour(setup = false)
        }.apply {
            minimumHeight = 52.dp
            setPadding(18.dp, 10.dp, 18.dp, 10.dp)
        }
        row.addView(nextBtn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        col.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val sys = insets.getInsets(WindowInsets.Type.systemBars())
            val side = 18.dp + Look.sideExtra(this, 560)
            col.setPadding(side, sys.top + 12.dp, side, sys.bottom + 18.dp)
            if (side != sidePad) {
                sidePad = side
                for (i in 0 until host.childCount) fitSlide(host.getChildAt(i))
            }
            insets
        }
        return root
    }

    private fun slideView(i: Int): View {
        val s = slides[i]
        val p = ui.p
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            val badgeIcon = s.icon
            val badgePill = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(10.dp, 4.dp, 10.dp, 4.dp)
                background = ui.glass(12.dp, ui.alpha(p.link, 0.16f), level = 1, stroke = ui.alpha(p.link, 0.5f))
            }
            if (badgeIcon != null) {
                val iw = if (badgeIcon == BottomNavPill.ICON_SHARE) 24.dp else 14.dp
                val ih = 14.dp
                badgePill.addView(object : View(context) {
                    private val strokeP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.STROKE
                        strokeCap = Paint.Cap.ROUND
                        strokeJoin = Paint.Join.ROUND
                        color = p.link
                    }
                    private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        style = Paint.Style.FILL
                        color = p.link
                    }
                    private val p1 = Path()
                    private val p2 = Path()
                    private val rect = RectF()
                    override fun onDraw(canvas: Canvas) {
                        BottomNavPill.drawTabIcon(
                            canvas,
                            badgeIcon,
                            width * 0.5f,
                            height * 0.5f,
                            height.toFloat(),
                            resources.displayMetrics.density,
                            strokeP,
                            fillP,
                            p1,
                            p2,
                            rect,
                        )
                    }
                }, LinearLayout.LayoutParams(iw, ih).apply { rightMargin = 6.dp })
                badgePill.addView(ui.label(s.badge, 11.5f, p.link, 640).apply { letterSpacing = 0.06f })
            } else {
                badgePill.addView(ui.label("•  " + I18n.t(s.badge), 11.5f, p.link, 640).apply { letterSpacing = 0.06f })
            }
            addView(badgePill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = 8.dp })
            // the title sits on the backdrop photo: in dark mode its light pampas grass is as bright as the
            // text, so a soft dark halo keeps it readable
            val halo: (android.widget.TextView) -> Unit = { if (ui.dark) it.setShadowLayer(10.dp.toFloat(), 0f, 1.dp.toFloat(), android.graphics.Color.argb(230, 0, 0, 0)) }
            addView(ui.label(s.title1, 26f, p.fg, 680).apply { letterSpacing = -0.02f; halo(this) })
            addView(ui.label(s.title2, 26f, if (ui.dark) p.accent else p.link, 680).apply { letterSpacing = -0.02f; halo(this) },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 12.dp })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                background = ui.glass(24.dp, level = 0)
                addView(ui.body(rich(I18n.t(s.text)), 15f))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 12.dp })
            addView(FrameLayout(context).apply {
                minimumHeight = 170.dp
                background = ui.glass(24.dp, level = 0)
                setPadding(7.dp, 7.dp, 7.dp, 7.dp)
                addView(TourDemo(context, s.demo, p).apply {
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 18.dp.toFloat()) }
                    }
                }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        }
        return android.widget.ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            clipToPadding = false
            setOnScrollChangeListener { _, _, _, _, _ -> blur.sync() }
            addView(inner, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    /** The stage is the whole screen; the slide keeps the header, the side margins and the buttons as padding. */
    private fun fitSlide(v: View) {
        v.setPadding(sidePad, stageTop, sidePad, under)
    }

    /** How far the header blur reaches past the header, fading out (dp). */
    private val blurFade = 28

    /**
     * Behind the header: what of the slide has scrolled up under it, blurred and frosted, so the
     * header stays readable. Below the header it fades out over the sharp slide, so text passes
     * under the header softly instead of being cut. It shows only once the slide is scrolled.
     */
    inner class HeaderBlur : View(this@TourActivity) {
        init { alpha = 0f }

        override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
            super.onSizeChanged(w, h, ow, oh)
            if (w <= 0 || h <= 0) return
            val r = 16.dp.toFloat()
            val f = blurFade.dp.toFloat()
            // opaque over the header, then fading to nothing over the first bit of the slide
            val mask = android.graphics.LinearGradient(0f, h - f, 0f, h.toFloat(),
                android.graphics.Color.BLACK, android.graphics.Color.TRANSPARENT, android.graphics.Shader.TileMode.CLAMP)
            setRenderEffect(android.graphics.RenderEffect.createBlendModeEffect(
                android.graphics.RenderEffect.createBlurEffect(r, r, android.graphics.Shader.TileMode.CLAMP),
                android.graphics.RenderEffect.createShaderEffect(mask),
                android.graphics.BlendMode.DST_IN))
        }

        /** Fades in over the first bit of scrolling, and redraws. */
        fun sync() {
            val y = current?.scrollY ?: 0
            alpha = (y / (32f * resources.displayMetrics.density)).coerceIn(0f, 1f)
            // the sharp slide fades out where it meets the header instead of being cut there, so it
            // blends into the blur. Unscrolled nothing is under the header and nothing fades.
            val f = minOf(y, blurFade.dp).toFloat()
            host.setRenderEffect(if (f < 1f) null else android.graphics.RenderEffect.createBlendModeEffect(
                android.graphics.RenderEffect.createOffsetEffect(0f, 0f),
                android.graphics.RenderEffect.createShaderEffect(android.graphics.LinearGradient(0f, stageTop.toFloat(), 0f, stageTop + f,
                    android.graphics.Color.TRANSPARENT, android.graphics.Color.BLACK, android.graphics.Shader.TileMode.CLAMP)),
                android.graphics.BlendMode.DST_IN))
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val c = current ?: return
            if (c.scrollY <= 0) return
            canvas.save()
            canvas.translate(c.left.toFloat(), (c.top - c.scrollY).toFloat())
            c.draw(canvas)
            canvas.restore()
            // frosted, so blurred text stays a soft shade and the header reads cleanly on it
            canvas.drawColor(ui.alpha(ui.p.base, 0.6f))
        }
    }

    /** "Set up Autopilot" with a smaller "Recommended · about 2 minutes" line under it. */
    private fun setupLabel(): CharSequence {
        val sb = SpannableStringBuilder(I18n.t("Set up Autopilot"))
        val st = sb.length
        sb.append("\n").append(I18n.t("Recommended · about 2 minutes"))
        sb.setSpan(android.text.style.RelativeSizeSpan(0.72f), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(ForegroundColorSpan(ui.alpha(ui.p.onAccent, 0.78f)), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        return sb
    }

    private var breath: android.animation.ValueAnimator? = null

    /** Slow scale pulse on the setup button while the last slide is up. */
    private fun breathe(on: Boolean) {
        breath?.cancel(); breath = null
        setupBtn.scaleX = 1f; setupBtn.scaleY = 1f
        if (!on) return
        breath = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400L
            startDelay = 500L
            repeatCount = android.animation.ValueAnimator.INFINITE
            repeatMode = android.animation.ValueAnimator.REVERSE
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { val k = 1f + 0.035f * (it.animatedValue as Float); setupBtn.scaleX = k; setupBtn.scaleY = k }
            start()
        }
    }

    override fun onDestroy() {
        runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(backCallback) }
        breath?.cancel()
        super.onDestroy()
    }

    /** **bold** spans in the text colour. */
    private fun rich(raw: String): CharSequence {
        val sb = SpannableStringBuilder()
        var i = 0
        while (i < raw.length) {
            if (raw.startsWith("**", i)) {
                val end = raw.indexOf("**", i + 2)
                if (end > i) {
                    val st = sb.length
                    sb.append(raw.substring(i + 2, end))
                    sb.setSpan(ForegroundColorSpan(ui.p.fg), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(android.text.style.TypefaceSpan(Look.font(this, 640)), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                }
            }
            sb.append(raw[i]); i++
        }
        return sb
    }

    /** Skipping skips the Autopilot setup too, so it asks first. */
    private fun confirmSkip() {
        ui.dialog(I18n.t("Skip the tour?"), I18n.t("You can replay it anytime from Settings."),
            positive = "Skip", negative = "Cancel", onPositive = { finishTour(setup = false) })
    }

    private fun show(target: Int, dir: Int, animate: Boolean = true) {
        index = target.coerceIn(0, slides.lastIndex)
        counter.text = "${index + 1} / ${slides.size}"
        backBtn.visibility = if (index > 0) View.VISIBLE else View.GONE
        val last = index == slides.lastIndex
        nextBtn.text = I18n.t(if (last) "Maybe later" else "Next")
        ui.setFilled(nextBtn, !last, radius = 26, level = 0)
        setupBtn.visibility = if (last) View.VISIBLE else View.GONE
        breathe(last)
        for (i in dots.indices) {
            val act = i == index
            (dots[i].background as GradientDrawable).setColor(if (act) ui.p.fill else ui.alpha(ui.p.sub, 0.34f))
            dots[i].layoutParams = (dots[i].layoutParams as LinearLayout.LayoutParams).apply { width = if (act) 20.dp else 7.dp }
        }
        val out = current
        for (i in host.childCount - 1 downTo 0) {
            val c = host.getChildAt(i)
            c.animate().cancel()
            if (c !== out) host.removeViewAt(i)
        }
        val inc = slideView(index)
        current = inc
        host.addView(inc)
        fitSlide(inc)
        blur.sync()
        if (!animate || out == null) { out?.let { host.removeView(it) }; return }
        inc.alpha = 0f
        inc.translationX = (dir * 46.dp).toFloat()
        // one after the other: the old slide is nearly gone before the new one shows, so their
        // texts never sit on top of each other
        inc.animate().alpha(1f).translationX(0f).setStartDelay(110L).setDuration(260L).setInterpolator(interp).start()
        out.animate().alpha(0f).translationX((-dir * 46.dp).toFloat()).setDuration(150L).setInterpolator(interp)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { host.removeView(out) }
            }).start()
    }
}
