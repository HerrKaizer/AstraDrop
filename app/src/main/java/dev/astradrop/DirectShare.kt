package dev.astradrop

import android.content.Context
import android.content.Intent
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.Icon
import org.json.JSONArray
import org.json.JSONObject

/**
 * Direct Share: AstraDrop's own row in Android's share sheet. One target for the iPhone/web page,
 * plus the Quick Share devices you sent to most recently, so sharing to them is one tap.
 * (They also show on a long press of the app icon; from there they open the right tab.)
 */
object DirectShare {
    const val CATEGORY = "dev.astradrop.category.SHARE_TARGET"
    const val WEB = "web"
    private const val QS = "qs:"
    private const val PUSH = "push:"
    private const val MAX_PEERS = 4
    /** Set on the shortcut's own intent (launcher), the share sheet gives [Intent.EXTRA_SHORTCUT_ID] instead. */
    const val EXTRA_TARGET = "direct_target"

    sealed class Target {
        object Web : Target()
        data class Peer(val name: String) : Target()
        /** A paired iPhone ([PushPeers]): it gets a notification. */
        data class Push(val id: String) : Target()
    }

    fun parse(id: String?): Target? = when {
        id == null -> null
        id == WEB -> Target.Web
        id.startsWith(PUSH) -> id.removePrefix(PUSH).takeIf { it.isNotBlank() }?.let { Target.Push(it) }
        id.startsWith(QS) -> id.removePrefix(QS).takeIf { it.isNotBlank() }?.let { Target.Peer(it) }
        else -> null
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("direct_share", Context.MODE_PRIVATE)

    private fun recent(ctx: Context): List<Pair<String, Int>> = runCatching {
        val a = JSONArray(prefs(ctx).getString("peers", "[]"))
        (0 until a.length()).mapNotNull { a.optJSONObject(it) }.map { it.optString("name") to it.optInt("type") }
            .filter { it.first.isNotBlank() }
    }.getOrDefault(emptyList())

    /** A send to [name] started: it moves to the front of the share sheet row. Off the main thread is fine. */
    fun remember(ctx: Context, name: String, deviceType: Int) {
        val app = ctx.applicationContext
        val list = (listOf(name to deviceType) + recent(app).filter { !it.first.equals(name, ignoreCase = true) }).take(MAX_PEERS)
        prefs(app).edit().putString("peers", JSONArray().apply {
            list.forEach { (n, t) -> put(JSONObject().put("name", n).put("type", t)) }
        }.toString()).apply()
        publish(app)
        runCatching { app.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(QS + name) }
    }

    fun usedPush(ctx: Context, id: String) {
        runCatching { ctx.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(PUSH + id) }
    }

    fun usedWeb(ctx: Context) {
        runCatching { ctx.getSystemService(ShortcutManager::class.java)?.reportShortcutUsed(WEB) }
    }

    /** (Re)publishes the targets; cheap, call on start and after the language changes. */
    fun publish(ctx: Context) {
        val app = ctx.applicationContext
        val sm = app.getSystemService(ShortcutManager::class.java) ?: return
        I18n.init(app)
        val gold = 0xFFC9A227.toInt()
        val list = mutableListOf<ShortcutInfo>()
        list += build(app, WEB, I18n.t("iPhone"), I18n.t("iPhone or any browser"),
            Icon.createWithResource(app, R.mipmap.ic_launcher), 0)
        // paired iPhones first: they are the ones that need no tap at all
        PushPeers.all(app).forEach { p ->
            list += build(app, PUSH + p.id, p.name, p.name, avatar(p.name, gold), list.size)
        }
        recent(app).forEach { (name, _) ->
            list += build(app, QS + name, name, name, avatar(name, gold), list.size)
        }
        val max = runCatching { sm.maxShortcutCountPerActivity }.getOrDefault(4).coerceAtLeast(1)
        runCatching { sm.dynamicShortcuts = list.take(max) }
    }

    private fun build(ctx: Context, id: String, short: String, long: String, icon: Icon, rank: Int): ShortcutInfo =
        ShortcutInfo.Builder(ctx, id)
            .setShortLabel(short.take(24))
            .setLongLabel(long.take(48))
            .setIcon(icon)
            .setRank(rank)
            .setLongLived(true)
            .setCategories(setOf(CATEGORY))
            .setIntent(Intent(Intent.ACTION_MAIN).setClass(ctx, MainActivity::class.java)
                .putExtra(EXTRA_TARGET, id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            .build()

    /** A round gold avatar with the device name's first letter (adaptive icon: art inside the middle 72 of 108). */
    private fun avatar(name: String, color: Int): Icon {
        val s = 216
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(color)
        val letter = name.trim().firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "•"
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = 0xFF1C1606.toInt()
            textSize = s * 0.30f
            typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        c.drawText(letter, s / 2f, s / 2f - (p.ascent() + p.descent()) / 2f, p)
        return Icon.createWithAdaptiveBitmap(b)
    }
}
