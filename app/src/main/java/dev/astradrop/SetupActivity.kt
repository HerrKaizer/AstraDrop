package dev.astradrop

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import dev.astradrop.engine.Engine
import dev.astradrop.engine.PairingService

/**
 * Autopilot's one-time setup, one step per screen. Each step ticks itself off as soon as Android
 * reports it done (checked whenever the user comes back, and every second while on screen), so
 * the user never has to say "I did it". Pairing shows what's happening live.
 */
class SetupActivity : Activity() {

    private enum class Step { INTRO, DEV, DEBUG, NOTIFY, PAIR, AUTOSTART, DONE }

    private val prefs get() = getSharedPreferences("astradrop", MODE_PRIVATE)

    private fun notifAllowed(): Boolean {
        val nm = getSystemService(android.app.NotificationManager::class.java)
        if (!nm.areNotificationsEnabled()) return false
        val ch = nm.getNotificationChannel(PairingService.CH_CODE)
        return ch == null || ch.importance != android.app.NotificationManager.IMPORTANCE_NONE
    }

    private fun askNotifications() {
        val pr = prefs
        val askedBefore = pr.getBoolean("setup_notif_asked", false)
        if (android.os.Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED &&
            (!askedBefore || shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS))) {
            pr.edit().putBoolean("setup_notif_asked", true).putBoolean("notif_asked", true).apply()
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 11)
        } else Nav.appNotifications(this)   // denied for good, or switched off later: only Settings can fix it
    }

    @Deprecated("framework callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        refresh()
    }


    private lateinit var ui: Ui
    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()
    private val main = Handler(Looper.getMainLooper())
    private val interp = PathInterpolator(0.2f, 0f, 0f, 1f)
    private lateinit var host: FrameLayout
    private lateinit var counter: TextView
    private lateinit var closeBtn: View
    private var shown: Step? = null
    private var started = false
    private var status: TextView? = null
    private var statusDot: View? = null
    private var primary: TextView? = null
    private var secondary: TextView? = null
    private val listener: () -> Unit = { refresh() }
    private val tick = object : Runnable {
        override fun run() { refresh(); main.postDelayed(this, 1000) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        I18n.refresh(this)
        setTheme(if (Look.isDark(this)) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        Look.lockPhonePortrait(this)
        ui = Ui(this)
        ui.styleBars(this)
        started = savedInstanceState?.getBoolean("started") ?: Engine.devOptionsOn(this)
        setContentView(build())
        refresh()
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putBoolean("started", started)
    }

    override fun onResume() {
        super.onResume()
        PairingService.addListener(listener)
        AutoNfc.addListener(listener)
        refresh()
        main.postDelayed(tick, 1000)
    }

    override fun onPause() {
        main.removeCallbacks(tick)
        PairingService.removeListener(listener)
        AutoNfc.removeListener(listener)
        super.onPause()
    }

    private fun step(): Step = when {
        // skins that block starting after a restart: one more page, shown once (no API tells if it's allowed)
        Engine.isPaired(this) && Engine.devOptionsOn(this) ->
            if (Skin.needsAutostart() && !prefs.getBoolean("autostart_seen", false)) Step.AUTOSTART else Step.DONE
        !started -> Step.INTRO
        !Engine.devOptionsOn(this) -> Step.DEV
        !Engine.wirelessDebuggingOn(this) -> Step.DEBUG
        !notifAllowed() -> Step.NOTIFY
        else -> Step.PAIR
    }

    private fun refresh() {
        val s = step()
        if (s != shown) {
            val dir = if (shown == null || s.ordinal >= shown!!.ordinal) 1 else -1
            show(s, dir, animate = shown != null)
            if (s == Step.DONE || s == Step.AUTOSTART) { if (!AutoNfc.enabled(this)) AutoNfc.setEnabled(this, true) else AutoNfc.ensureEngine(this) }
        }
        renderStatus(s)
    }

    // ------------------------------------------------------------------ layout

    private fun build(): View {
        val p = ui.p
        val root = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        root.addView(GlassBackdrop(this), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; minimumHeight = 36.dp }
        closeBtn = ui.label("✕", 15f, p.fg, 640).apply {
            contentDescription = I18n.t("Close")
            gravity = Gravity.CENTER
            background = ui.outline(18.dp, level = 0)
            foreground = ui.ripple(18.dp)
            setOnClickListener { finish() }
        }
        top.addView(closeBtn, LinearLayout.LayoutParams(36.dp, 36.dp).apply { rightMargin = 12.dp })
        top.addView(ui.label("Autopilot setup", 19f, p.fg, 680).apply { letterSpacing = -0.01f; maxLines = 2 },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { rightMargin = 8.dp })
        counter = ui.label("", 11.5f, p.sub, 560).apply {
            setPadding(10.dp, 4.dp, 10.dp, 4.dp)
            background = ui.glass(12.dp, level = 1)
        }
        top.addView(counter)
        col.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 18.dp })
        host = FrameLayout(this).apply { clipChildren = false; clipToPadding = false }
        col.addView(host, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        root.setOnApplyWindowInsetsListener { _, insets ->
            val sys = insets.getInsets(WindowInsets.Type.systemBars())
            val side = 18.dp + Look.sideExtra(this, 560)
            col.setPadding(side, sys.top + 12.dp, side, sys.bottom + 18.dp)
            insets
        }
        return root
    }

    private class Content(
        val title1: String, val title2: String, val text: String, val demo: TourDemo.Kind?,
        val primary: String, val onPrimary: () -> Unit,
        val secondary: String? = null, val onSecondary: (() -> Unit)? = null,
        val extraHint: String? = null,
    )


    private fun autostartSeen() = prefs.edit().putBoolean("autostart_seen", true).apply()

    private fun content(s: Step): Content = when (s) {
        Step.INTRO -> Content("Less tapping,", "every time.",
            "Autopilot switches **NFC** on when you open AstraDrop and off when you close it, turns on your **hotspot** with one tap, and allows the **permissions** AstraDrop needs without asking you.\n\nAndroid only lets apps do that through SolEngine, a small helper that runs over Wireless debugging, a developer feature built into the phone. You set it up once (about two minutes). Nothing leaves your phone.",
            TourDemo.Kind.AUTO, "Start", { started = true; refresh() }, "Not now", { finish() })
        Step.DEV -> Content("Step 1:", "turn on Developer options.",
            Skin.buildNumberText(),
            TourDemo.Kind.DEV, "Open About phone", { Nav.aboutPhone(this) })
        Step.DEBUG -> Content("Step 2:", "turn on Wireless debugging.",
            "In Developer options, switch on **Wireless debugging** and tap **Allow** for this Wi-Fi. Then come back here.",
            TourDemo.Kind.WIRELESS, "Open Wireless debugging", { Nav.wirelessDebugging(this) },
            "Open Wi-Fi settings", { Nav.wifi(this) },
            extraHint = Skin.debugHint())
        Step.NOTIFY -> Content("Step 3:", "allow notifications.",
            "The pairing code goes into a **notification** from AstraDrop, so it needs to be allowed to show one. Tap **Allow notifications**, then **Allow**.",
            TourDemo.Kind.PAIR, "Allow notifications", { askNotifications() })
        Step.PAIR -> Content("Step 4:", "pair AstraDrop.",
            "Tap **Start pairing**, then **Pair device with pairing code** on the page that opens. Then **pull down the notification shade**, tap **Enter code** on AstraDrop's notification and type the six digits you see. You don't need to come back.",
            TourDemo.Kind.PAIR, "Start pairing", { PairingService.start(this); Nav.wirelessDebugging(this) })
        Step.AUTOSTART -> Content("Last step:", "let it start by itself.",
            I18n.t(Skin.autostartText()) + "\n\n" + I18n.t("Find AstraDrop in the list, switch it on, then come back here."),
            null, "Open the setting", { autostartSeen(); Nav.autostart(this) }, "Skip", { autostartSeen(); refresh() })
        Step.DONE -> Content("All set.", "Autopilot is on.",
            "**Auto NFC:** on while AstraDrop is open, off when you close it.\n**Auto hotspot:** tap **Hotspot** on the main screen. It goes off when sharing stops.\n**Auto permissions:** allowed for you, and Wireless debugging comes back on by itself.\n\nEach part can be switched off in Settings → Autopilot.",
            TourDemo.Kind.AUTO, "Done", { finish() })
    }

    private fun show(s: Step, dir: Int, animate: Boolean) {
        shown = s
        val n = when (s) { Step.DEV -> 1; Step.DEBUG -> 2; Step.NOTIFY -> 3; Step.PAIR -> 4; else -> 0 }
        counter.text = if (n > 0) I18n.t("Step %d of 4").format(n) else I18n.t("One-time")
        // the done screen has one way out: its Done button
        counter.visibility = if (s == Step.DONE) View.GONE else View.VISIBLE
        closeBtn.visibility = counter.visibility
        val c = content(s)
        val p = ui.p
        val v = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            addView(ui.label(c.title1, 26f, p.fg, 680).apply { letterSpacing = -0.02f })
            addView(ui.label(c.title2, 26f, if (ui.dark) p.accent else p.link, 680).apply { letterSpacing = -0.02f },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 12.dp })
            addView(LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(16.dp, 14.dp, 16.dp, 14.dp)
                background = ui.glass(22.dp, level = 0)
                val bodyText = I18n.t(c.text) + (c.extraHint?.let { "\n\n" + I18n.t(it) } ?: "")
                addView(ui.body(bold(bodyText), 15f))
                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, 12.dp, 0, 0)
                }
                statusDot = View(context)
                row.addView(statusDot, LinearLayout.LayoutParams(9.dp, 9.dp).apply { rightMargin = 9.dp })
                status = ui.body("", 14f, p.link)
                row.addView(status, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(row)
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 12.dp })
            if (c.demo != null) addView(FrameLayout(context).apply {
                minimumHeight = 140.dp
                background = ui.glass(24.dp, level = 0)
                setPadding(7.dp, 7.dp, 7.dp, 7.dp)
                addView(TourDemo(context, c.demo, p).apply {
                    clipToOutline = true
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(v: View, o: android.graphics.Outline) { o.setRoundRect(0, 0, v.width, v.height, 18.dp.toFloat()) }
                    }
                }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            }, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f).apply { bottomMargin = 14.dp })
            else addView(View(context), LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            secondary = c.secondary?.let { t ->
                ui.button(t, filled = false, size = 15f, radius = 26, level = 0) { c.onSecondary?.invoke() }.also { btn ->
                    btn.maxLines = 2
                    btn.minimumHeight = 50.dp
                    btn.setPadding(18.dp, 10.dp, 18.dp, 10.dp)
                    addView(btn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 10.dp })
                }
            }
            primary = ui.button(c.primary, filled = true, size = 16f, radius = 26, level = 0) { c.onPrimary() }.also { btn ->
                btn.maxLines = 2
                btn.minimumHeight = 52.dp
                btn.setPadding(18.dp, 10.dp, 18.dp, 10.dp)
                addView(btn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }
        val wrap = android.widget.ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            clipChildren = false
            clipToPadding = false
            addView(v, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val out = host.getChildAt(0)
        host.removeAllViews()
        host.addView(wrap, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        if (animate && out != null) {
            wrap.alpha = 0f
            wrap.translationX = (dir * 46.dp).toFloat()
            wrap.animate().alpha(1f).translationX(0f).setDuration(280L).setInterpolator(interp).start()
        }
    }

    /** Live status under the step's text: what Android reports right now. */
    private fun renderStatus(s: Step) {
        val st = status ?: return
        val p = ui.p
        val phase = PairingService.phase
        var color = p.link
        val text = when (s) {
            Step.INTRO -> ""
            Step.DEV -> "Waiting for Developer options…"
            Step.DEBUG -> if (!Engine.isOnWifi(this)) {
                color = p.warn
                "Connect this phone to Wi-Fi first: Android only allows Wireless debugging on Wi-Fi."
            } else "Waiting for Wireless debugging…"
            Step.NOTIFY -> "Waiting for notifications…"
            Step.PAIR -> when (phase) {
                PairingService.Phase.WAITING -> "Waiting for “Pair device with pairing code”…"
                PairingService.Phase.CODE -> "Now pull down the notification shade and type the code into AstraDrop's notification."
                PairingService.Phase.WORKING -> "Pairing…"
                PairingService.Phase.ERROR -> { color = p.warn; PairingService.error.ifEmpty { "Something went wrong. Tap Start pairing to try again." } }
                else -> "Ready when you are."
            }
            Step.AUTOSTART -> ""
            Step.DONE -> when {
                AutoNfc.engineUp -> { color = p.ok; "Running" }
                AutoNfc.lastStart == Engine.Start.NO_WIFI -> { color = p.warn; "Starts the next time this phone is on Wi-Fi." }
                AutoNfc.lastStart == Engine.Start.FAILED || AutoNfc.lastStart == Engine.Start.WD_OFF ->
                    { color = p.warn; "Paired, but it didn't start yet. It tries again when you open AstraDrop." }
                else -> "Starting…"
            }
        }
        val shownText = I18n.t(text)
        if (st.text.toString() != shownText) st.text = shownText
        st.setTextColor(color)
        statusDot?.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(color)
        }
        (st.parent as View).visibility = if (text.isEmpty()) View.GONE else View.VISIBLE
        if (s == Step.DEBUG) secondary?.visibility = if (Engine.isOnWifi(this)) View.GONE else View.VISIBLE
        if (s == Step.PAIR) primary?.text = I18n.t(if (phase == PairingService.Phase.ERROR) "Try again" else "Start pairing")
    }

    private fun bold(raw: String): CharSequence {
        val sb = android.text.SpannableStringBuilder()
        var i = 0
        while (i < raw.length) {
            if (raw.startsWith("**", i)) {
                val end = raw.indexOf("**", i + 2)
                if (end > i) {
                    val st = sb.length
                    sb.append(raw.substring(i + 2, end))
                    sb.setSpan(android.text.style.ForegroundColorSpan(ui.p.fg), st, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    sb.setSpan(android.text.style.TypefaceSpan(Look.font(this, 640)), st, sb.length, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    i = end + 2
                    continue
                }
            }
            sb.append(raw[i]); i++
        }
        return sb
    }
}
