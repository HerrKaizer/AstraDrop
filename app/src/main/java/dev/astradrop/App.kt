package dev.astradrop

import android.app.Application
import android.content.res.Configuration

/** Starts loading the wallpaper as soon as the process exists, before the screen is built. */
class App : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashLog.install(this)
        I18n.init(this)
        GlassBackdrop.preload(this)
        Jobs.updates(this)
        Devices.dropQsTrusted(this)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        I18n.refresh(this)
    }
}

/**
 * The last crash, kept on disk for "Copy diagnostics" / "Report a problem" (testers on other phones
 * can't send a logcat). Then Android's own handler runs as before.
 */
object CrashLog {
    private const val FILE = "last_crash.txt"

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            runCatching {
                val ver = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
                val time = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm:ss", java.util.Locale.US).format(java.util.Date())
                val trace = android.util.Log.getStackTraceString(e).lines().take(40).joinToString("\n")
                java.io.File(app.filesDir, FILE).writeText("$time · AstraDrop $ver · thread ${t.name}\n$trace")
            }
            previous?.uncaughtException(t, e)
        }
    }

    fun last(ctx: android.content.Context): String? =
        runCatching { java.io.File(ctx.filesDir, FILE).takeIf { it.exists() }?.readText() }.getOrNull()
}
