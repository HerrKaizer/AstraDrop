package dev.astradrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import java.io.BufferedInputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap

/** Settings → Paired iPhones can wake AstraDrop. Off by default: the helper always runs (a little battery). */
object WakePref {
    fun on(ctx: Context) = ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).getBoolean("knock", false)
    fun set(ctx: Context, v: Boolean) {
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).edit().putBoolean("knock", v).apply()
        KnockService.sync(ctx)
    }
}

/**
 * While sharing is off, a paired iPhone or computer can still ask for it: this listener holds the
 * HTTPS port (the address the paired device keeps for this phone) and answers only that. A knock
 * (its id + secret, as "Send files" sends them) shows "<device> wants to send you files"; tapping it
 * starts sharing, the listener lets go of the port and the device's waiting page moves on by itself.
 * Nothing else is served: no files, no page, no sign the phone is here.
 *
 * It lives in AstraDrop's accessibility service when that is on (Android keeps it running, with no
 * notification, as SolCube does), otherwise in [KnockService] with its "Waiting for paired devices" notification.
 */
class Knocker(val ctx: Context) {
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    @Volatile private var server: ServerSocket? = null
    @Volatile private var starting = false
    private val busy = java.util.concurrent.atomic.AtomicInteger()

    fun listenSoon() { main.postDelayed({ listen() }, 500) }

    /** Opens the port unless sharing has it (the sharing server answers knocks itself then). */
    fun listen() {
        if (server != null || starting || ShareState.running) return
        starting = true
        Thread({
            try {
                val ssl = TlsCert.context(ctx.applicationContext) ?: return@Thread
                if (ShareState.running || KnockService.host !== this) return@Thread
                val s = ssl.serverSocketFactory.createServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(KnockService.PORT)) }
                server = s
                android.util.Log.i("AstraDrop", "knock: listening")
                while (!s.isClosed) {
                    val c = try { s.accept() } catch (_: IOException) { break }
                    if (busy.incrementAndGet() > 4) { busy.decrementAndGet(); runCatching { c.close() }; continue }
                    Thread({ try { handle(c) } finally { busy.decrementAndGet() } }, "astradrop-knock-c").apply { isDaemon = true }.start()
                }
            } catch (e: Exception) {
                android.util.Log.w("AstraDrop", "knock: listen failed", e)
            } finally {
                starting = false
            }
        }, "astradrop-knock").apply { isDaemon = true }.start()
    }

    fun close() {
        val s = server ?: return
        server = null
        runCatching { s.close() }
        android.util.Log.i("AstraDrop", "knock: port released")
    }

    private fun handle(sock: Socket) = sock.use {
        try {
            sock.soTimeout = 10_000
            val input = BufferedInputStream(sock.getInputStream())
            val line = readLine(input) ?: return
            while (true) { val h = readLine(input) ?: return; if (h.isEmpty()) break }
            val target = line.split(' ').getOrNull(1) ?: return
            val path = target.substringBefore('?')
            val query = target.substringAfter('?', "").split('&').filter { '=' in it }.associate {
                URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8")
            }
            val out = sock.getOutputStream()
            when (path) {
                // 202, not the sharing server's 204: the waiting page tells them apart
                "/ping" -> reply(out, 202, "text/plain", "", listOf("Access-Control-Allow-Origin" to WebPush.SITE.substringBefore("/AstraDrop").trimEnd('/')))
                "/ps" -> {
                    val peer = PushPeers.bySecret(ctx, query["i"].orEmpty(), query["s"].orEmpty())
                    if (peer == null) { reply(out, 403, "text/plain", "Forbidden"); return }
                    knocked(peer)
                    reply(out, 200, "text/html; charset=utf-8", waitingPage(peer))
                }
                "/icon.png" -> {
                    val png = HttpServer.iconBytes(ctx)
                    if (png == null) reply(out, 404, "text/plain", "") else replyBytes(out, "image/png", png)
                }
                "/pu" -> {
                    PushPeers.unpair(ctx, query["i"].orEmpty(), query["s"].orEmpty())
                    reply(out, 200, "text/plain", "")
                }
                else -> reply(out, 404, "text/plain", "Not found")
            }
        } catch (_: Exception) {}
    }

    private fun readLine(input: BufferedInputStream): String? {
        val b = StringBuilder()
        while (b.length < 8192) {
            val c = input.read()
            if (c < 0) return if (b.isEmpty()) null else b.toString()
            if (c == '\n'.code) return b.toString().trimEnd('\r')
            b.append(c.toChar())
        }
        return null
    }

    private fun replyBytes(out: java.io.OutputStream, type: String, bytes: ByteArray) {
        out.write("HTTP/1.1 200 OK\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: public, max-age=86400\r\nConnection: close\r\n\r\n".toByteArray())
        out.write(bytes); out.flush()
    }

    private fun reply(out: java.io.OutputStream, code: Int, type: String, body: String, extra: List<Pair<String, String>> = emptyList()) {
        val bytes = body.toByteArray()
        val reason = mapOf(200 to "OK", 202 to "Accepted", 403 to "Forbidden", 404 to "Not Found")[code] ?: "OK"
        val head = StringBuilder("HTTP/1.1 $code $reason\r\nContent-Type: $type\r\nContent-Length: ${bytes.size}\r\nCache-Control: no-store\r\nConnection: close\r\n")
        extra.forEach { (k, v) -> head.append("$k: $v\r\n") }
        head.append("\r\n")
        out.write(head.toString().toByteArray()); out.write(bytes); out.flush()
    }

    /** "<iPhone> wants to send you files": at most once every 20 s per iPhone (the page may be reloaded). */
    private fun knocked(peer: PushPeers.Peer) {
        val now = android.os.SystemClock.elapsedRealtime()
        val last = lastKnock[peer.id]
        if (last != null && now - last < 20_000) return
        lastKnock[peer.id] = now
        val open = PendingIntent.getActivity(ctx, 7, Intent(ctx, MainActivity::class.java).setAction(MainActivity.ACTION_WAKE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(ctx, KnockService.CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(I18n.t("%s wants to send you files").format(peer.name))
            .setContentText(I18n.t("Tap to start sharing."))
            .setContentIntent(open)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_MESSAGE)
            .build()
        ctx.getSystemService(NotificationManager::class.java).notify(NOTIF_KNOCK, n)
    }

    /** Waits for sharing to start (the port answers 204 then), and goes on to the upload page. */
    private fun waitingPage(peer: PushPeers.Peer): String {
        fun w(s: String) = esc(I18n.tr(peer.lang, s))
        val phone = esc(DeviceNamePref.effective(ctx))
        return HttpServer.simplePage(esc(peer.lang),
            """<h2 class="msg"><span class="wd"></span>${w("Asked %s to start AstraDrop").replace("%s", phone)}</h2>
<p class="sub">${w("Tap the notification on it. This page goes on by itself.")}</p>""",
            css = ".wd{display:inline-block;width:9px;height:9px;border-radius:50%;background:var(--link);margin:0 10px 2px 2px;vertical-align:middle;animation:wd 1.4s ease-in-out infinite}" +
                "@keyframes wd{50%{opacity:.25}}@media (prefers-reduced-motion:reduce){.wd{animation:none}}",
            script = "<script>(function t(){fetch('/ping',{cache:'no-store'}).then(function(r){if(r.status===204)location.replace(location.href);else setTimeout(t,1500)},function(){setTimeout(t,1500)})})()</script>")
    }

    private companion object {
        const val NOTIF_KNOCK = 0x30001
        val lastKnock = ConcurrentHashMap<String, Long>()
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    }
}

/** The fallback home of [Knocker] when the accessibility service is off: a foreground service with its notification. */
class KnockService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        channels(this)
        // started as a foreground service, so it must go foreground even to stop at once (else Android ends AstraDrop)
        startForeground(NOTIF_ID, standby(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (!wanted(this) || usesA11y(this)) {
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY
        }
        running = true
        if (host?.ctx !== this) { host?.close(); host = Knocker(this) }
        host?.listen()
        return START_STICKY
    }

    override fun onDestroy() {
        running = false
        if (host?.ctx === this) { host?.close(); host = null }
        super.onDestroy()
    }

    private fun standby(): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL_STANDBY)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(I18n.t("Waiting for paired devices"))
            .setContentText(I18n.t("A paired iPhone or computer can ask to send you files."))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        /** The HTTPS port: the address paired devices keep for this phone (same as ServerService's). */
        const val PORT = 8766
        private const val NOTIF_ID = 0x30000
        private const val CHANNEL_STANDBY = "standby"
        const val CHANNEL_EVENTS = "events"
        /** The listener now running, in the accessibility service or in this service. */
        @Volatile var host: Knocker? = null
        @Volatile private var running = false

        /** On, HTTPS on, and a paired device that can knock (paired since 2.24, so it has a secret). */
        fun wanted(ctx: Context) = WakePref.on(ctx) && TlsPref.on(ctx) && PushPeers.all(ctx).any { it.secret.isNotEmpty() }

        /** Autopilot keeps the listener in the accessibility service: no notification, ever. */
        fun usesA11y(ctx: Context) = AstraDropA11y.instance != null || (AutoNfc.setUp(ctx) && Island.a11yEnabled(ctx))

        /** Starts or stops the listener to match the setting. Safe to call often, from anywhere it's allowed. */
        fun sync(ctx: Context) {
            tellEngine(ctx)
            runCatching {
                channels(ctx)
                val a11y = AstraDropA11y.instance
                when {
                    !wanted(ctx) -> {
                        host?.close(); host = null
                        if (running) ctx.stopService(Intent(ctx, KnockService::class.java))
                    }
                    // no notification needed: the accessibility service keeps AstraDrop running
                    a11y != null -> {
                        if (host?.ctx !== a11y) { host?.close(); host = Knocker(a11y) }
                        host?.listen()
                        if (running) ctx.stopService(Intent(ctx, KnockService::class.java))
                    }
                    // Autopilot, with the accessibility service switched on but not bound (still starting,
                    // or marked crashed after a swipe from recents): listen from the app itself, no
                    // notification. The service takes over when it binds, and if AstraDrop is killed the
                    // engine rebinds the service, which starts AstraDrop again.
                    usesA11y(ctx) -> {
                        val app = ctx.applicationContext
                        if (host == null || host?.ctx is KnockService) { host?.close(); host = Knocker(app) }
                        host?.listen()
                        if (running) ctx.stopService(Intent(ctx, KnockService::class.java))
                    }
                    else -> ctx.startForegroundService(Intent(ctx, KnockService::class.java))
                }
            }.onFailure { android.util.Log.w("AstraDrop", "knock: sync failed", it) }
        }

        @Volatile private var told: Boolean? = null

        /**
         * Lets AstraDrop's SolEngine (when it runs) bring the listener back after vivo kills AstraDrop
         * on a swipe from recents, and keep Android's background limits off it.
         */
        private fun tellEngine(ctx: Context) {
            val app = ctx.applicationContext
            Thread {
                val w = runCatching { wanted(app) }.getOrDefault(false)
                if (told != w && dev.astradrop.engine.Engine.cmd(app, "KEEP " + (if (w) 1 else 0)) != null) told = w
            }.start()
        }

        /** The accessibility service went away: hand the listener to the service (with its notification). */
        fun a11yGone(a11y: Context) {
            if (host?.ctx === a11y) { host?.close(); host = null }
            sync(a11y.applicationContext)
        }

        /** Sharing is starting: give it the port (call before it binds). */
        fun release() { host?.close() }

        /** Sharing stopped: listen again. */
        fun resume() { host?.listenSoon() }

        private fun channels(ctx: Context) {
            val nm = ctx.getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL_STANDBY, I18n.t("Waiting for paired devices"), NotificationManager.IMPORTANCE_MIN))
            nm.createNotificationChannel(NotificationChannel(CHANNEL_EVENTS, I18n.t("Texts and finished transfers"), NotificationManager.IMPORTANCE_HIGH))
        }
    }
}
