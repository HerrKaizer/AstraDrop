package dev.astradrop

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Icon

/**
 * "Texts and finished transfers" notifications, shared by the iPhone/web server and Quick Share
 * (Quick Share can receive while ServerService was never started, so the channel is made here too).
 */
object Notices {
    const val CHANNEL_EVENTS = "events"
    private const val NOTIF_TEXT = 0x10000
    private const val NOTIF_QS_DONE = 0x30000

    fun ensureChannel(ctx: Context) {
        I18n.init(ctx)
        ctx.getSystemService(NotificationManager::class.java)?.createNotificationChannel(
            NotificationChannel(CHANNEL_EVENTS, I18n.t("Texts and finished transfers"), NotificationManager.IMPORTANCE_HIGH))
    }

    private fun allowed(ctx: Context) =
        ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

    private fun openApp(ctx: Context) =
        PendingIntent.getActivity(ctx, 0, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

    /** A received text from [from]: Copy, and Open when it has a link. */
    fun text(ctx: Context, text: String, from: String) {
        if (!allowed(ctx)) return
        ensureChannel(ctx)
        val id = NOTIF_TEXT + (text.hashCode() and 0xFFF)
        val copy = PendingIntent.getBroadcast(ctx, id, Intent(ctx, ActionReceiver::class.java)
            .setAction(ActionReceiver.COPY).putExtra(ActionReceiver.EXTRA_TEXT, text).putExtra(ActionReceiver.EXTRA_NOTIF, id),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = Notification.Builder(ctx, CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(I18n.t("Text from %s").format(from))
            .setContentText(text)
            .setStyle(Notification.BigTextStyle().bigText(text))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat), I18n.t("Copy"), copy).build())
        linkIn(text)?.let { link ->
            val open = PendingIntent.getActivity(ctx, id, Intent(Intent.ACTION_VIEW, android.net.Uri.parse(link)), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(Icon.createWithResource(ctx, R.drawable.ic_stat), I18n.t("Open"), open).build())
        }
        ctx.getSystemService(NotificationManager::class.java)?.notify(id, b.build())
    }

    /** A Quick Share receive finished while AstraDrop wasn't on screen. */
    fun qsReceived(ctx: Context, files: Int, from: String) {
        if (files <= 0 || ShareState.uiVisible || !allowed(ctx)) return
        ensureChannel(ctx)
        val n = Notification.Builder(ctx, CHANNEL_EVENTS)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(I18n.t("Received from %s").format(from))
            .setContentText(I18n.plural(files, "%d file", "%d files"))
            .setContentIntent(openApp(ctx))
            .setAutoCancel(true)
            .build()
        ctx.getSystemService(NotificationManager::class.java)?.notify(NOTIF_QS_DONE + (from.hashCode() and 0xFFF), n)
    }
}
