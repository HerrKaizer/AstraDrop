package dev.astradrop

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.util.Log
import dev.astradrop.engine.Engine

/**
 * Background work without a running service:
 * - [ENGINE]: SolEngine dies with every reboot and Android only lets it start again over Wi-Fi.
 *   This job waits for any Wi-Fi and starts it then, so Autopilot is ready again before the phone
 *   leaves home (where Auto hotspot is wanted most), without opening AstraDrop.
 * - [UPDATES]: twice a day asks GitHub for a newer release and posts a notification.
 */
class Jobs : JobService() {
    override fun onStartJob(params: JobParameters): Boolean {
        val app = applicationContext
        Thread({
            var again = false
            try {
                when (params.jobId) {
                    ENGINE -> {
                        val r = AutoNfc.startNow(app)
                        Log.i("AstraDrop", "engine job: $r")
                        again = r == Engine.Start.NO_WIFI || r == Engine.Start.FAILED
                    }
                    UPDATES -> Updates.check(app)?.let { if (Updates.shouldNotify(app, it)) Updates.notifyUpdate(app, it) }
                }
            } catch (t: Throwable) {
                Log.w("AstraDrop", "job ${params.jobId} failed", t)
            }
            jobFinished(params, again)
        }, "job").start()
        return true
    }

    override fun onStopJob(params: JobParameters) = params.jobId == ENGINE   // Wi-Fi went away: try again later

    companion object {
        const val ENGINE = 1
        const val UPDATES = 2

        private fun js(ctx: Context) = ctx.getSystemService(JobScheduler::class.java)

        /** Starts SolEngine as soon as this phone is on Wi-Fi (no-op if Autopilot is off or not set up). */
        fun engineOnWifi(ctx: Context) {
            if (!AutoNfc.enabled(ctx) || !AutoNfc.setUp(ctx)) return
            val js = js(ctx) ?: return
            if (js.getPendingJob(ENGINE) != null) return
            runCatching {
                js.schedule(JobInfo.Builder(ENGINE, ComponentName(ctx, Jobs::class.java))
                    .setRequiredNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build())
                    .setBackoffCriteria(60_000, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .setPersisted(true)
                    .build())
            }.onFailure { Log.w("AstraDrop", "engine job: $it") }
        }

        /** The twice-daily update check (kept once scheduled, also across reboots). */
        fun updates(ctx: Context) {
            val js = js(ctx) ?: return
            if (js.getPendingJob(UPDATES) != null) return
            runCatching {
                js.schedule(JobInfo.Builder(UPDATES, ComponentName(ctx, Jobs::class.java))
                    .setPeriodic(12 * 60 * 60 * 1000L, 2 * 60 * 60 * 1000L)
                    .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
                    .setPersisted(true)
                    .build())
            }.onFailure { Log.w("AstraDrop", "update job: $it") }
        }
    }
}

/** After a reboot: SolEngine is gone, so start it again the next time there's Wi-Fi. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Jobs.engineOnWifi(ctx)
        Jobs.updates(ctx)
        KnockService.sync(ctx)
    }
}
