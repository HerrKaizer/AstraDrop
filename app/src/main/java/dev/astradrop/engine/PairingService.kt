package dev.astradrop.engine

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import dev.astradrop.MainActivity
import dev.astradrop.R
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * Runs only while the user pairs AstraDrop with Wireless debugging. Watches for this phone's
 * "Pair device with pairing code" dialog (mDNS) and pops a notification with a code box, so the
 * 6 digits can be typed without leaving Settings. Then starts the engine.
 */
class PairingService : Service() {

    enum class Phase { IDLE, WAITING, CODE, WORKING, DONE, ERROR }

    companion object {
        private const val CH_QUIET = "pair_status"
        const val CH_CODE = "pair_code"
        private const val ID_CODE = 32
        private const val KEY = "code"
        private const val TIMEOUT_MS = 600_000L
        private const val ACTION_CODE = "dev.astradrop.PAIR_CODE"

        @Volatile var phase = Phase.IDLE; private set
        @Volatile var error = ""; private set
        private val listeners = CopyOnWriteArraySet<() -> Unit>()
        private val main = Handler(Looper.getMainLooper())

        fun addListener(l: () -> Unit) { listeners.add(l) }
        fun removeListener(l: () -> Unit) { listeners.remove(l) }
        private fun publish(p: Phase, e: String = "") {
            phase = p; error = e
            main.post { listeners.forEach { it() } }
        }

        fun start(ctx: Context) {
            runCatching { ctx.startForegroundService(Intent(ctx, PairingService::class.java)) }
        }

        /** Both channels; the code one is HIGH so it can pop up (setup links to its settings page). */
        fun ensureChannels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            runCatching { nm.deleteNotificationChannel(CH_QUIET) }   // old separate "Waiting…" notification: gone
            nm.createNotificationChannel(NotificationChannel(CH_CODE, dev.astradrop.I18n.t("Pairing code"), NotificationManager.IMPORTANCE_HIGH))
        }

        fun stop(ctx: Context) { ctx.stopService(Intent(ctx, PairingService::class.java)) }

        internal fun submit(ctx: Context, code: String) {
            runCatching { ctx.startForegroundService(Intent(ctx, PairingService::class.java).setAction(ACTION_CODE).putExtra(KEY, code)) }
        }
    }

    private val worker = Executors.newSingleThreadExecutor()
    private var nsd: NsdManager? = null
    private var disc: NsdManager.DiscoveryListener? = null
    @Volatile private var pairPort = 0
    private var prompted = 0
    /** A code typed before the pairing dialog was found; used as soon as it is. */
    @Volatile private var early = ""
    @Volatile private var pairedOk = false
    private var foregrounded = false
    private val timeout = Runnable { stopSelf() }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannels(this)
        nsd = getSystemService(NsdManager::class.java)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!foregrounded) {
            // ONE notification for the whole pairing: it starts silent (no pop-up while still in AstraDrop)
            // and alerts once the pairing dialog is open.
            startForeground(ID_CODE, codeNote("Pairing code",
                "Tap “Enter code” and type the 6 digits shown on screen.", silent = true), ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            foregrounded = true
        }
        if (intent?.action == ACTION_CODE) {
            onCode(intent.getStringExtra(KEY).orEmpty())
            return START_NOT_STICKY
        }
        publish(Phase.WAITING)
        discover()
        main.removeCallbacks(timeout)
        main.postDelayed(timeout, TIMEOUT_MS)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        foregrounded = false
        main.removeCallbacks(timeout)
        disc?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        worker.shutdownNow()
        getSystemService(NotificationManager::class.java).cancel(ID_CODE)
        if (phase != Phase.DONE) publish(Phase.IDLE)
        super.onDestroy()
    }

    private fun discover() {
        if (disc != null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String, e: Int) {}
            override fun onStopDiscoveryFailed(t: String, e: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceLost(s: NsdServiceInfo) {}
            override fun onServiceFound(s: NsdServiceInfo) { worker.execute { resolve(s) } }
        }
        disc = l
        runCatching { nsd?.discoverServices(LocalAdb.TLS_PAIRING, NsdManager.PROTOCOL_DNS_SD, l) }
    }

    private fun resolve(info: NsdServiceInfo) {
        val mgr = nsd ?: return
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: NsdServiceInfo? = null
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) { latch.countDown() }
            override fun onServiceUpdated(s: NsdServiceInfo) { out = s; latch.countDown() }
            override fun onServiceLost() {}
            override fun onServiceInfoCallbackUnregistered() {}
        }
        val registered = runCatching {
            mgr.registerServiceInfoCallback(info, java.util.concurrent.Executor { it.run() }, cb)
            true
        }.getOrDefault(false)
        if (!registered) return
        try {
            latch.await(5, java.util.concurrent.TimeUnit.SECONDS)
        } finally {
            runCatching { mgr.unregisterServiceInfoCallback(cb) }
        }
        val s = out ?: return
        if (!LocalAdb.isOwn(s)) return   // another phone on the same Wi-Fi
        // the dialog keeps being announced for a while after pairing: never ask for a code again then
        if (pairedOk || phase == Phase.WORKING || phase == Phase.DONE) return
        pairPort = s.port
        if (prompted != s.port) {
            prompted = s.port
            publish(Phase.CODE)
            main.removeCallbacks(timeout)
            main.postDelayed(timeout, TIMEOUT_MS)
            val pending = early
            early = ""
            if (pending.isNotEmpty()) main.post { onCode(pending) }
            else askCode("Type the pairing code", "Tap “Enter code” and type the 6 digits shown on screen.")
        }
    }

    private fun onCode(raw: String) {
        val code = raw.filter { it.isDigit() }
        if (code.length != 6) { askCode("Enter all 6 digits", "Tap “Enter code” and type the 6 digits shown on screen."); return }
        if (pairPort <= 0) {
            early = code
            nm().notify(ID_CODE, codeNote("Pairing code",
                "Tap “Enter code” and type the 6 digits shown on screen.", silent = true))
            return
        }
        val nm = nm()
        worker.execute {
            publish(Phase.WORKING)
            nm.notify(ID_CODE, codeNote("Setting up…", "Almost done.", silent = true, input = false))
            if (Engine.pair(this, pairPort, code).isFailure) {
                publish(Phase.ERROR, "That code didn't work. Try again.")
                askCode("That code didn't work", "Tap “Enter code” to try again.")
                return@execute
            }
            pairedOk = true
            main.post { disc?.let { runCatching { nsd?.stopServiceDiscovery(it) } }; disc = null }
            // Setup sees the pairing too and starts the engine itself; whichever wins, it's up.
            val up = Engine.running(this) || Engine.launch(this, -1).isSuccess ||
                run { Thread.sleep(1500); Engine.running(this) }
            if (!up) {
                publish(Phase.ERROR, "Paired, but couldn't start. Open AstraDrop and tap Try again.")
                nm.notify(ID_CODE, codeNote("Couldn't finish", "Open AstraDrop and tap Try again.", input = false))
                return@execute
            }
            publish(Phase.DONE)
            val open = PendingIntent.getActivity(this, 2, Intent(this, dev.astradrop.SetupActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
            stopForeground(STOP_FOREGROUND_REMOVE)
            foregrounded = false
            nm.notify(ID_CODE, Notification.Builder(this, CH_CODE)
                .setSmallIcon(R.drawable.ic_notif_pair)
                .setContentTitle(dev.astradrop.I18n.t("Auto mode is ready"))
                .setContentText(dev.astradrop.I18n.t("Tap to go back to AstraDrop."))
                .setContentIntent(open).setAutoCancel(true).build())
            main.post { stopSelf() }
        }
    }

    private fun nm() = getSystemService(NotificationManager::class.java)

    /** Asks for the code: an update of the one notification that alerts (pops up / sounds) again. */
    private fun askCode(title: String, text: String) = nm().notify(ID_CODE, codeNote(title, text))

    /** The pairing notification; [input] adds the "Enter code" reply box. */
    private fun codeNote(title: String, text: String, silent: Boolean = false, input: Boolean = true): Notification {
        // NO content intent: tapping the notification must not leave Settings (it closes the pairing dialog)
        val pi = PendingIntent.getBroadcast(this, 1, Intent(this, PairingReplyReceiver::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
        val action = Notification.Action.Builder(
            android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_notif_pair), dev.astradrop.I18n.t("Enter code"), pi)
            .addRemoteInput(RemoteInput.Builder(KEY).setLabel(dev.astradrop.I18n.t("6-digit code")).setAllowFreeFormInput(true).build())
            // no "Okay / What code?" chips: Android suggests replies for anything with a reply box
            .setAllowGeneratedReplies(false)
            .build()
        val b = Notification.Builder(this, CH_CODE)
            .setSmallIcon(R.drawable.ic_notif_pair)
            .setContentTitle(dev.astradrop.I18n.t(title)).setContentText(dev.astradrop.I18n.t(text))
            .setCategory(Notification.CATEGORY_STATUS)
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .apply { if (silent) setGroup("pair_silent").setGroupAlertBehavior(Notification.GROUP_ALERT_SUMMARY) }   // framework way to post without alerting
            .addExtras(android.os.Bundle().apply { putBoolean("custom_always_expand", true) })
            .setTimeoutAfter(TIMEOUT_MS)
        if (input) b.addAction(action)
        return b.build()
    }
}

/** The code typed into the notification. */
class PairingReplyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val code = RemoteInput.getResultsFromIntent(intent)?.getCharSequence("code")?.toString() ?: return
        PairingService.submit(ctx.applicationContext, code)
    }
}
