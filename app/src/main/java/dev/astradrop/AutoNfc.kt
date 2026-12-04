package dev.astradrop

import android.content.Context
import android.nfc.NfcAdapter
import android.os.Process
import dev.astradrop.engine.Engine
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Optional Autopilot (needs the engine, "SolEngine"), three parts the user can switch one by one:
 * - Auto NFC: on when sharing starts, back off when it stops or AstraDrop is closed.
 * - Auto hotspot: the Hotspot tile switches the phone's own hotspot on and reads its password;
 *   it goes back off when sharing stops (also by the idle timer) or AstraDrop closes.
 * - Auto permissions: notifications, background running, the NFC pill
 *   (Accessibility) and Wireless debugging coming back on, all without asking.
 * NFC and hotspot go back off only if AstraDrop was the one that turned them on. The engine also
 * watches AstraDrop's process, so both still go off if the system kills the app.
 */
object AutoNfc {
    private const val KEY = "auto_nfc"
    private val worker = Executors.newSingleThreadExecutor()   // in order: a quick stop-start must end with NFC on
    @Volatile private var weTurnedOn = false
    @Volatile private var weTurnedBt = false
    /** NFC is being switched on right now (the status card says so instead of asking). */
    @Volatile var switchingOn = false; private set
    @Volatile var lastStart: Engine.Start? = null; private set
    private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()

    fun addListener(l: () -> Unit) { listeners.add(l) }
    fun removeListener(l: () -> Unit) { listeners.remove(l) }
    private fun changed() = android.os.Handler(android.os.Looper.getMainLooper()).post { listeners.forEach { it() } }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE)
    fun enabled(ctx: Context) = prefs(ctx).getBoolean(KEY, false)

    /** Autopilot's parts (all on by default once Autopilot itself is on). */
    const val NFC = "ap_nfc"
    const val HOTSPOT = "ap_hotspot"
    const val BT = "ap_bt"
    const val PERMS = "ap_perms"
    /** Beta, off by default: hotspot on 5 GHz even where the phone would pick 2.4 GHz (see AstraDaemon.startHotspot). */
    const val FAST5 = "ap_fast5"
    fun feature(ctx: Context, key: String) = prefs(ctx).getBoolean(key, key != FAST5)
    fun setFeature(ctx: Context, key: String, on: Boolean) {
        prefs(ctx).edit().putBoolean(key, on).apply()
        when (key) {
            NFC -> if (enabled(ctx) && ShareState.running) set(ctx, on, force = !on)
            BT -> if (!on && weTurnedBt) qsBt(ctx, false)
            PERMS -> if (on) { permsDone = false; ensureEngine(ctx) }
        }
        changed()
    }
    private fun active(ctx: Context, key: String) = enabled(ctx) && setUp(ctx) && feature(ctx, key)
    fun nfcAuto(ctx: Context) = active(ctx, NFC)
    fun hotspotAuto(ctx: Context) = active(ctx, HOTSPOT)
    fun btAuto(ctx: Context) = active(ctx, BT)
    fun permsAuto(ctx: Context) = active(ctx, PERMS)
    fun fastHotspot(ctx: Context) = hotspotAuto(ctx) && feature(ctx, FAST5)
    /** Granted this engine run already (once is enough until AstraDrop restarts). */
    @Volatile private var permsDone = false
    fun setEnabled(ctx: Context, on: Boolean) {
        prefs(ctx).edit().putBoolean(KEY, on).apply()
        if (on) {
            if (ShareState.running) set(ctx, true) else ensureEngine(ctx)
        } else {
            set(ctx, false, force = true)
            if (weTurnedBt) qsBt(ctx, false)
        }
    }

    /** Set up = paired once; whether the engine is up right now is [engineUp]. */
    fun setUp(ctx: Context) = Engine.isPaired(ctx)
    @Volatile var engineUp = false; private set

    /** Starts the engine in the background if Autopilot is on (e.g. when AstraDrop opens). */
    fun ensureEngine(ctx: Context) {
        if (!enabled(ctx) || !setUp(ctx)) return
        val app = ctx.applicationContext
        worker.execute { startEngine(app) }
    }

    /** Starts the engine and waits (the background job after a reboot); null if Autopilot is off. */
    fun startNow(ctx: Context): Engine.Start? {
        if (!enabled(ctx) || !setUp(ctx)) return null
        val app = ctx.applicationContext
        worker.submit { startEngine(app) }.get()
        return lastStart
    }

    private fun startEngine(app: Context): Boolean {
        val r = Engine.start(app)
        lastStart = r
        engineUp = r == Engine.Start.OK
        // Android only allows the start over Wi-Fi: done in the background once there is some
        if (r == Engine.Start.NO_WIFI) Jobs.engineOnWifi(app)
        if (engineUp && permsAuto(app)) {
            if (!Island.a11yEnabled(app) && !Island.enableA11ySelf(app)) Engine.cmd(app, "A11Y ${Island.A11Y}", 3_000)
            if (!permsDone) permsDone = Engine.cmd(app, "PERMS", 10_000) != null
        }
        changed()
        return engineUp
    }

    /** Sharing started ([on]) or stopped. */
    fun set(ctx: Context, on: Boolean, force: Boolean = false) {
        if (!force && !enabled(ctx) && !weTurnedOn && !weTurnedHotspot) return
        if (on && !nfcAuto(ctx)) return
        val app = ctx.applicationContext
        val adapter = NfcAdapter.getDefaultAdapter(app) ?: return
        if (on && !adapter.isEnabled) {
            switchingOn = true
        }
        worker.execute {
            if (on) {
                try {
                    if (!ShareState.running || !startEngine(app)) return@execute
                    if (!switchingOn && !adapter.isEnabled) {
                        switchingOn = true
                        changed()
                    }
                    val r = Engine.cmd(app, "NFC 1", 15_000)
                    if (r == "switched" || r == "same") {
                        weTurnedOn = true
                        Engine.cmd(app, "WATCH ${Process.myPid()}")
                        if (r == "switched") pill(app, "NFC on")
                    }
                } finally {
                    if (switchingOn) {
                        switchingOn = false
                        changed()
                    }
                }
            } else {
                if (!weTurnedBt) Engine.cmd(app, "UNWATCH")
                hotspotOffLocked(app)
                if (!weTurnedOn && !(force || nfcAuto(app))) return@execute
                weTurnedOn = false
                if (Engine.cmd(app, "NFC 0", 15_000) == "switched") pill(app, "NFC off")
            }
        }
    }

    /**
     * The Tap tile: NFC on or off right now, by hand. Switched on this way it still goes back
     * off when AstraDrop closes; switched off, AstraDrop leaves it off until the next start.
     */
    fun nfcNow(ctx: Context, on: Boolean) {
        val app = ctx.applicationContext
        worker.execute {
            if (!startEngine(app)) { changed(); return@execute }
            if (on) { switchingOn = true; changed() }
            val r = try { Engine.cmd(app, if (on) "NFC 1" else "NFC 0", 15_000) } finally { switchingOn = false; changed() }
            if (r == "switched") {
                weTurnedOn = on
                if (on) Engine.cmd(app, "WATCH ${Process.myPid()}")
                pill(app, if (on) "NFC on" else "NFC off")
            }
        }
    }

    /** Switches Wi-Fi on or off through the engine (`done` runs on the main thread). */
    fun wifiNow(ctx: Context, on: Boolean, done: (Boolean) -> Unit = {}) =
        toggleRadio(ctx, "WIFI", on, done)

    /** Switches Bluetooth on or off through the engine (`done` runs on the main thread). */
    fun btNow(ctx: Context, on: Boolean, done: (Boolean) -> Unit = {}) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        worker.execute {
            val wasOn = btIsOn(app)
            val ok = startEngine(app) && Engine.cmd(app, "BT ${if (on) 1 else 0}", 8_000) == "switched"
            if (ok) {
                weTurnedBt = on && (!wasOn || weTurnedBt)
                if (on) Engine.cmd(app, "WATCH ${Process.myPid()}")
            }
            main.post { done(ok); changed() }
        }
    }

    /**
     * Auto Bluetooth for the Quick Share tab: turns Bluetooth on if Autopilot Auto Bluetooth is
     * enabled and Bluetooth is currently off; turns it back off only if AstraDrop switched it on.
     */
    fun qsBt(ctx: Context, on: Boolean, done: (Boolean) -> Unit = {}) {
        if (on && !btAuto(ctx)) { done(false); return }
        if (!on && !weTurnedBt) { done(false); return }
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        worker.execute {
            if (on) {
                if (!btAuto(app) || !startEngine(app)) {
                    main.post { done(false); changed() }
                    return@execute
                }
                if (btIsOn(app)) {
                    if (weTurnedBt) Engine.cmd(app, "WATCH ${Process.myPid()}")
                    main.post { done(false) }
                    return@execute
                }
                val ok = Engine.cmd(app, "BT 1", 8_000) == "switched"
                if (ok) {
                    weTurnedBt = true
                    Engine.cmd(app, "WATCH ${Process.myPid()}")
                }
                main.post { done(ok); changed() }
            } else {
                if (!weTurnedBt) {
                    main.post { done(false) }
                    return@execute
                }
                weTurnedBt = false
                if (!weTurnedOn && !weTurnedHotspot) Engine.cmd(app, "UNWATCH")
                val ok = Engine.cmd(app, "BT 0", 8_000) == "switched"
                main.post { done(ok); changed() }
            }
        }
    }

    private fun btIsOn(ctx: Context): Boolean = runCatching {
        (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? android.bluetooth.BluetoothManager)?.adapter?.isEnabled == true
    }.getOrDefault(false)

    private fun toggleRadio(ctx: Context, cmd: String, on: Boolean, done: (Boolean) -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        worker.execute {
            val ok = startEngine(app) && Engine.cmd(app, "$cmd ${if (on) 1 else 0}", 8_000) == "switched"
            main.post { done(ok); changed() }
        }
    }

    /** The connected Wi-Fi's name through the engine (apps need location access for it). Off the main thread. */
    fun wifiName(ctx: Context): String? {
        if (!engineUp) return null
        val r = Engine.cmd(ctx.applicationContext, "WIFINAME", 2_000) ?: return null
        return runCatching { String(java.util.Base64.getDecoder().decode(r)) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    // ------------------------------------------------------------------ hotspot

    /** The phone's own hotspot: name, password (sec 0 = open) and whether it's on. */
    data class Hotspot(val on: Boolean, val sec: Int, val ssid: String, val pass: String)

    @Volatile private var weTurnedHotspot = false
    @Volatile var hotspotBusy = false; private set

    /** Reads the hotspot's name and password through the engine (null without it). Off the main thread. */
    fun hotspotInfo(ctx: Context): Hotspot? {
        val r = Engine.cmd(ctx.applicationContext, "HOTINFO", 4_000) ?: return null
        val a = r.split(" ")
        if (a.size < 4) return null
        val dec = java.util.Base64.getDecoder()
        return runCatching {
            Hotspot(a[0] == "on", a[1].toInt(), String(dec.decode(a[2])), String(dec.decode(a[3])))
        }.getOrNull()
    }

    /**
     * Switches the phone's own hotspot on through the engine; [done] gets its details on the main
     * thread, or null with a reason. It goes back off when sharing stops or AstraDrop closes.
     */
    fun hotspotOn(ctx: Context, done: (Hotspot?, String?) -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        hotspotBusy = true; changed()
        worker.execute {
            var info: Hotspot? = null
            var err: String? = null
            try {
                if (!startEngine(app)) { err = I18n.t("Autopilot isn't running right now"); return@execute }
                val r = Engine.cmd(app, if (fastHotspot(app)) "HOTSPOT 1 5" else "HOTSPOT 1", if (fastHotspot(app)) 45_000 else 15_000)
                when {
                    r?.startsWith("switched") == true -> {
                        weTurnedHotspot = true
                        Engine.cmd(app, "WATCH ${Process.myPid()}")
                    }
                    r?.startsWith("same") == true -> {}
                    else -> err = I18n.t("Android didn't turn the hotspot on") + (r?.removePrefix("failed")?.let { " ($it)" } ?: "")
                }
                if (err == null) info = hotspotInfo(app)
            } finally {
                hotspotBusy = false
                main.post { done(info, err); changed() }
            }
        }
    }

    /** Back to Wi-Fi: the hotspot goes off now, whoever switched it on. [done] runs on the main thread. */
    fun hotspotOff(ctx: Context, done: () -> Unit) {
        val app = ctx.applicationContext
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        worker.execute {
            weTurnedHotspot = false
            val r = if (startEngine(app)) Engine.cmd(app, "HOTSPOT 0", 10_000) else null
            if (r == "switched") pill(app, "Hotspot off")
            main.post { done(); changed() }
        }
    }

    private fun hotspotOffLocked(app: Context) {
        if (!weTurnedHotspot) return
        weTurnedHotspot = false
        Engine.cmd(app, "HOTSPOT 0", 10_000)
    }

    /**
     * AstraDrop is being closed: NFC off now (up to 4.5 s). Returns how long to keep the process
     * alive so the "NFC off" pill can finish (0 when nothing was switched or accessibility is off).
     */
    fun offBlocking(ctx: Context): Long {
        if (!weTurnedOn && !weTurnedHotspot && !weTurnedBt) return 0L
        val app = ctx.applicationContext
        return try {
            worker.submit<Long> {
                Engine.cmd(app, "UNWATCH")
                var keep = 0L
                if (weTurnedOn) {
                    weTurnedOn = false
                    if (Engine.cmd(app, "NFC 0", 4_000) == "switched" && pill(app, "NFC off")) keep = Island.SHOWN_MS
                }
                // the engine finishes switching the hotspot off on its own: just hand it the command
                if (weTurnedHotspot) { weTurnedHotspot = false; Engine.cmd(app, "HOTSPOT 0", 800) }
                if (weTurnedBt) { weTurnedBt = false; Engine.cmd(app, "BT 0", 800) }
                keep
            }.get(4500, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) { 0L }
    }

    /** Turns off NFC when the user leaves the app UI (keeping any active Wi-Fi transfer running). */
    fun nfcOffOnExit(ctx: Context) {
        if (!nfcAuto(ctx) && !weTurnedOn) return
        val app = ctx.applicationContext
        worker.execute {
            if (ShareState.uiVisible) return@execute
            weTurnedOn = false
            if (Engine.cmd(app, "NFC 0", 4_000) == "switched") pill(app, "NFC off")
        }
    }

    /** Turns off Auto NFC when switching away from the iPhone tab while the UI stays open. */
    fun nfcOffWhenLeavingIphoneTab(ctx: Context) {
        if (!nfcAuto(ctx) && !weTurnedOn) return
        val app = ctx.applicationContext
        worker.execute {
            if (!weTurnedOn && !nfcAuto(app)) return@execute
            weTurnedOn = false
            if (Engine.cmd(app, "NFC 0", 4_000) == "switched") pill(app, "NFC off")
        }
    }

    /** Turns off Auto Bluetooth we enabled when leaving Quick Share without an active transfer. */
    fun btOffOnExit(ctx: Context, hasActiveTransfer: () -> Boolean) {
        if (!weTurnedBt) return
        val app = ctx.applicationContext
        worker.execute {
            if (ShareState.uiVisible || hasActiveTransfer() || !weTurnedBt) return@execute
            weTurnedBt = false
            if (!weTurnedOn && !weTurnedHotspot) Engine.cmd(app, "UNWATCH")
            Engine.cmd(app, "BT 0", 4_000)
        }
    }

    /** Turns off NFC, hotspot, and Quick Share Bluetooth asynchronously without blocking the caller thread. */
    fun offAsync(ctx: Context, onDone: (() -> Unit)? = null) {
        val wantNfc = nfcAuto(ctx) || weTurnedOn
        val wantHot = weTurnedHotspot
        val wantBt = weTurnedBt
        if (!wantNfc && !wantHot && !wantBt) { onDone?.invoke(); return }
        val app = ctx.applicationContext
        worker.execute {
            var showedPill = false
            Engine.cmd(app, "UNWATCH")
            if (wantNfc) {
                weTurnedOn = false
                if (Engine.cmd(app, "NFC 0", 4_000) == "switched") showedPill = pill(app, "NFC off")
            }
            if (wantHot) {
                weTurnedHotspot = false
                Engine.cmd(app, "HOTSPOT 0", 2_000)
            }
            if (wantBt) {
                weTurnedBt = false
                Engine.cmd(app, "BT 0", 2_000)
            }
            if (onDone != null) {
                if (showedPill) try { Thread.sleep(minOf(Island.SHOWN_MS, 1800L)) } catch (_: InterruptedException) {}
                onDone()
            }
        }
    }

    /**
     * "NFC on / off" at the top of the screen via AstraDrop's accessibility service overlay.
     * Returns true if AstraDrop drew it.
     */
    private fun pill(ctx: Context, text: String): Boolean {
        if (AstraDropA11y.instance == null && !Island.a11yEnabled(ctx)) return false
        Island.show(ctx, I18n.t(text), true)
        return true
    }
}
