package dev.astradrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.drawable.Icon
import android.net.Uri
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * SolCube's update check: twice a day ([Jobs.UPDATES]) asks GitHub for the latest AstraDrop
 * release. When it's newer than this build, [notifyUpdate] posts a notification ("Remind me later" /
 * "Download now") and MainActivity shows the release notes once.
 */
object Updates {
    const val RELEASES = "https://github.com/HerrKaizer/AstraDrop/releases"
    private const val API = "https://api.github.com/repos/HerrKaizer/AstraDrop/releases/latest"
    private const val EVERY = 12 * 60 * 60 * 1000L
    private const val REMIND_DELAY_MS = 24 * 60 * 60 * 1000L
    private const val CHANNEL = "updates"
    private const val NOTIF_ID = 4242
    const val ACTION_REMIND_LATER = "dev.astradrop.UPDATE_REMIND_LATER"
    /** On MainActivity's intent: show the update pop-up. */
    const val EXTRA_SHOW = "show_update"
    /** With [EXTRA_SHOW]: start downloading and installing at once ("Update now" on the notification). */
    const val EXTRA_INSTALL = "install_update"
    const val ACTION_INSTALL_STATUS = "dev.astradrop.UPDATE_INSTALL_STATUS"

    // ---- in-app update: download the release's APK, check it, hand it to Android's installer

    enum class Fail { NETWORK, CORRUPT, WRONG_APP, CANCELLED }

    @Volatile private var cancelled = false
    @Volatile var downloading = false; private set

    fun cancelDownload() { cancelled = true }

    /**
     * Downloads [r]'s APK into the cache (off the main thread). [onProgress] gets (bytes, total).
     * Returns the checked file, or why it failed.
     */
    fun download(ctx: Context, r: Release, onProgress: (Long, Long) -> Unit): Pair<java.io.File?, Fail?> {
        val url = r.apkUrl ?: return null to Fail.NETWORK
        downloading = true
        cancelled = false
        val dir = java.io.File(ctx.cacheDir, "update").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() } // an older, half-finished or already used download
        val out = java.io.File(dir, "AstraDrop-${r.version}.apk")
        try {
            val md = java.security.MessageDigest.getInstance("SHA-256")
            val c = URL(url).openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = true
            c.setRequestProperty("User-Agent", "AstraDrop-app")
            try {
                if (c.responseCode != 200) return null to Fail.NETWORK
                val total = c.contentLengthLong.takeIf { it > 0 } ?: r.apkSize
                var done = 0L
                var lastTick = 0L
                c.inputStream.use { inp ->
                    out.outputStream().use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            if (cancelled) return null to Fail.CANCELLED
                            val n = inp.read(buf)
                            if (n < 0) break
                            o.write(buf, 0, n)
                            md.update(buf, 0, n)
                            done += n
                            val now = android.os.SystemClock.elapsedRealtime()
                            if (now - lastTick > 100) { lastTick = now; onProgress(done, total) }
                        }
                    }
                }
                onProgress(done, total)
                if (r.apkSize > 0 && done != r.apkSize) return null to Fail.NETWORK
            } finally { c.disconnect() }
            val sha = md.digest().joinToString("") { "%02x".format(it) }
            if (r.sha256 != null && !sha.equals(r.sha256, ignoreCase = true)) return null to Fail.CORRUPT
            // it must be AstraDrop and newer than this build (Android itself checks it's signed with the same key)
            val info = ctx.packageManager.getPackageArchiveInfo(out.path, 0) ?: return null to Fail.CORRUPT
            val mine = ctx.packageManager.getPackageInfo(ctx.packageName, 0)
            if (info.packageName != ctx.packageName || info.longVersionCode <= mine.longVersionCode) return null to Fail.WRONG_APP
            return out to null
        } catch (e: Exception) {
            Log.w("AstraDrop", "update download failed: $e")
            return null to (if (cancelled) Fail.CANCELLED else Fail.NETWORK)
        } finally {
            downloading = false
            if (cancelled) out.delete()
        }
    }

    /** Hands [apk] to Android's installer, which asks the user (and about "Install unknown apps" the first time). */
    fun install(ctx: Context, apk: java.io.File): Boolean = try {
        val pi = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        params.setSize(apk.length())
        val id = pi.createSession(params)
        pi.openSession(id).use { s ->
            apk.inputStream().use { inp ->
                s.openWrite("base.apk", 0, apk.length()).use { o -> inp.copyTo(o, 64 * 1024); s.fsync(o) }
            }
            val status = PendingIntent.getBroadcast(ctx, 44,
                Intent(ctx, UpdateActionReceiver::class.java).setAction(ACTION_INSTALL_STATUS),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)
            s.commit(status.intentSender)
        }
        true
    } catch (e: Exception) {
        Log.w("AstraDrop", "update install failed: $e")
        false
    }

    /** [apkUrl]/[apkSize]/[sha256]: the release's .apk asset, when it has one (then the app installs it itself). */
    data class Release(val version: String, val notes: String, val apkUrl: String? = null, val apkSize: Long = 0L, val sha256: String? = null)

    /** The last [check] couldn't reach GitHub. */
    @Volatile var lastFailed = false; private set

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("updates", Context.MODE_PRIVATE)

    fun current(ctx: Context): String =
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull() ?: "0"

    /** 2.11.10 > 2.11.9, 2.1.3 > 2.1. */
    fun newer(a: String, b: String): Boolean {
        val x = a.trim().removePrefix("v").split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val y = b.trim().removePrefix("v").split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(x.size, y.size)) {
            val d = x.getOrElse(i) { 0 } - y.getOrElse(i) { 0 }
            if (d != 0) return d > 0
        }
        return false
    }

    /** The newest known release if it's newer than this build. */
    fun available(ctx: Context): Release? {
        val p = prefs(ctx)
        val v = p.getString("version", null) ?: return null
        if (!newer(v, current(ctx))) return null
        return Release(v, p.getString("notes", "") ?: "",
            p.getString("apk_url", null)?.ifEmpty { null }, p.getLong("apk_size", 0L), p.getString("apk_sha", null)?.ifEmpty { null })
    }

    /** Asks GitHub if half a day has passed since the last check (or [force]). Network: off the main thread. */
    fun check(ctx: Context, force: Boolean = false): Release? {
        val p = prefs(ctx)
        val now = System.currentTimeMillis()
        if (!force && now - p.getLong("checked", 0) < EVERY) return available(ctx)
        lastFailed = true
        try {
            val c = URL(API).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 10_000
            c.setRequestProperty("Accept", "application/vnd.github+json")
            c.setRequestProperty("User-Agent", "AstraDrop-app")
            try {
                val code = c.responseCode
                if (code != 200) { Log.w("AstraDrop", "update check: HTTP $code"); return available(ctx) }
                val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
                // the .apk attached to the release (GitHub gives its sha256 as "digest": "sha256:…")
                var apk: JSONObject? = null
                j.optJSONArray("assets")?.let { a ->
                    for (i in 0 until a.length()) {
                        val o = a.optJSONObject(i) ?: continue
                        if (o.optString("name").endsWith(".apk", ignoreCase = true)) { apk = o; break }
                    }
                }
                p.edit()
                    .putString("apk_url", apk?.optString("browser_download_url").orEmpty())
                    .putLong("apk_size", apk?.optLong("size") ?: 0L)
                    .putString("apk_sha", apk?.optString("digest")?.takeIf { it.startsWith("sha256:") }?.removePrefix("sha256:").orEmpty())
                    .putLong("checked", now)
                    .putString("version", j.optString("tag_name").removePrefix("v"))
                    .putString("notes", j.optString("body"))
                    .apply()
                lastFailed = false
            } finally { c.disconnect() }
        } catch (e: Exception) {
            Log.w("AstraDrop", "update check failed: $e")
        }
        return available(ctx)
    }

    /** Release notes of [version] (tag v[version]); "" if it has none, null if GitHub can't say. Off the main thread. */
    fun notesFor(version: String): String? = runCatching {
        val c = URL("https://api.github.com/repos/HerrKaizer/AstraDrop/releases/tags/v$version").openConnection() as HttpURLConnection
        c.connectTimeout = 10_000
        c.readTimeout = 10_000
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "AstraDrop-app")
        try {
            when (c.responseCode) {
                200 -> JSONObject(c.inputStream.bufferedReader().use { it.readText() }).optString("body")
                404 -> ""   // no release for this build (a test build): nothing to show, don't ask again
                else -> null
            }
        } finally { c.disconnect() }
    }.getOrNull()

    /** True once per release version (unless snoozed with "Remind me later"). */
    fun shouldNotify(ctx: Context, r: Release): Boolean {
        val p = prefs(ctx)
        if (System.currentTimeMillis() < p.getLong("remind_after", 0L)) return false
        if (p.getString("notified", null) == r.version) return false
        p.edit().putString("notified", r.version).remove("remind_after").apply()
        return true
    }

    /** True the first time it's asked for a given version (so the pop-up opens once by itself). */
    fun firstShow(ctx: Context, r: Release): Boolean {
        val p = prefs(ctx)
        if (p.getString("shown", null) == r.version) return false
        p.edit().putString("shown", r.version).apply()
        return true
    }

    fun remindLater(ctx: Context) {
        cancelNotification(ctx)
        prefs(ctx).edit().putLong("remind_after", System.currentTimeMillis() + REMIND_DELAY_MS).remove("notified").apply()
    }

    fun cancelNotification(ctx: Context) {
        runCatching { ctx.getSystemService(NotificationManager::class.java)?.cancel(NOTIF_ID) }
    }

    fun openReleases(ctx: Context) {
        runCatching {
            ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun notifyUpdate(ctx: Context, r: Release) {
        if (ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        I18n.init(ctx)
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        nm.createNotificationChannel(NotificationChannel(CHANNEL, I18n.t("Updates"), NotificationManager.IMPORTANCE_DEFAULT))
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val openPi = PendingIntent.getActivity(ctx, 41,
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_SHOW, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        val downloadPi = if (r.apkUrl != null) PendingIntent.getActivity(ctx, 42,
            Intent(ctx, MainActivity::class.java).putExtra(EXTRA_SHOW, true).putExtra(EXTRA_INSTALL, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), flags)
        else PendingIntent.getActivity(ctx, 42, Intent(Intent.ACTION_VIEW, Uri.parse(RELEASES)), flags)
        val remindPi = PendingIntent.getBroadcast(ctx, 43,
            Intent(ctx, UpdateActionReceiver::class.java).setAction(ACTION_REMIND_LATER), flags)
        val n = Notification.Builder(ctx, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(I18n.t("New update available"))
            .setContentText("AstraDrop ${r.version}")
            .setAutoCancel(true)
            .setContentIntent(openPi)
            .addAction(Notification.Action.Builder(null as Icon?, I18n.t("Remind me later"), remindPi).build())
            .addAction(Notification.Action.Builder(null as Icon?,
                if (r.apkUrl != null) I18n.t("Update now") else I18n.t("Download now"), downloadPi).build())
            .build()
        nm.notify(NOTIF_ID, n)
    }

    /** GitHub markdown → plain text for the pop-up. */
    fun plain(md: String) = md.lines().joinToString("\n") { l ->
        l.replace(Regex("^#+\\s*"), "")
            .replace(Regex("^\\s*[-*]\\s+"), "• ")
            .replace("**", "").replace("`", "")
            .replace(Regex("\\[([^]]*)]\\([^)]*\\)"), "$1")
    }.trim()
}

/** "Remind me later" on the update notification. */
class UpdateActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            Updates.ACTION_REMIND_LATER -> Updates.remindLater(context.applicationContext)
            Updates.ACTION_INSTALL_STATUS -> when (val st = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
                // Android's own "Update this app?" screen
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    val confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java) ?: return
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
                PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> {} // done, or the user said no
                else -> {
                    Log.w("AstraDrop", "update install status $st: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                    I18n.init(context)
                    android.widget.Toast.makeText(context, I18n.t("Couldn't install the update. Opening GitHub instead."),
                        android.widget.Toast.LENGTH_LONG).show()
                    Updates.openReleases(context)
                }
            }
        }
    }
}
