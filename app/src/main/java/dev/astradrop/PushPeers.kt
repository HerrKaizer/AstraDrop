package dev.astradrop

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.util.concurrent.ConcurrentHashMap

/**
 * iPhones paired for "send without a tap": each added AstraDrop to its Home Screen ([WebPush.SITE])
 * and allowed notifications, which gave us a push address for it. Sending to one wakes it with a
 * notification that opens this phone's page with a fresh one-time link.
 *
 * Pairing: the download page links to the web app with [pairLink] (this phone's id, name, push key,
 * and a one-time code); once set up, the web app opens GET /pp on this phone with the code and the
 * push address, which [accept] stores.
 */
object PushPeers {
    /**
     * [secret] lets the iPhone's web app (which keeps it) reconnect and open this phone's page on its own;
     * [broken] = Apple said the subscription is gone (iOS drops one now and then): kept, so it can
     * reconnect with one tap instead of being set up again.
     */
    data class Peer(val id: String, val name: String, val sub: WebPush.Sub, val devId: String, val lang: String, val added: Long,
                    val secret: String = "", val broken: Boolean = false,
                    /** A computer's browser (it can't say "got it" back from the background, see [ack]). */
                    val pc: Boolean = false,
                    /** What its page said it is (iPhone, iPad, Mac, Windows PC…); "" for pairings before 3.0.2. */
                    val kind: String = "",
                    /** A computer shown as a laptop: its browser saw a battery or a MacBook screen, or the person said so. */
                    val laptop: Boolean = false)

    private class Pending(val devId: String, val name: String, val at: Long, val kind: String)

    private const val CODE_MS = 2 * 60 * 60_000L
    private val codes = ConcurrentHashMap<String, Pending>()
    @Volatile private var cache: List<Peer>? = null

    private fun app(ctx: Context): Context = runCatching { ctx.applicationContext }.getOrNull() ?: ctx

    private fun prefs(ctx: Context) = app(ctx).getSharedPreferences("web_push", Context.MODE_PRIVATE)
    private fun file(ctx: Context) = File(app(ctx).filesDir, "push_peers.json")

    /** This install's id in the web app (so several Android phones can pair with one iPhone). */
    fun appId(ctx: Context): String = synchronized(this) {
        prefs(ctx).getString("aid", null) ?: LinkCode.new().take(12).also { prefs(ctx).edit().putString("aid", it).apply() }
    }

    /** The VAPID key pair: made once; the iPhone's subscription is bound to its public half. */
    private fun keys(ctx: Context): Pair<ECPrivateKey, ByteArray> = synchronized(this) {
        val p = prefs(ctx)
        val priv = p.getString("vapid_priv", null)
        val pub = p.getString("vapid_pub", null)
        if (priv != null && pub != null) {
            runCatching { return WebPush.privateFromPkcs8(WebPush.unb64(priv)) to WebPush.unb64(pub) }
        }
        val kp = WebPush.newKeyPair()
        val raw = WebPush.rawPublic(kp.public as ECPublicKey)
        p.edit().putString("vapid_priv", WebPush.b64(kp.private.encoded)).putString("vapid_pub", WebPush.b64(raw)).apply()
        kp.private as ECPrivateKey to raw
    }

    fun all(ctx: Context): List<Peer> {
        cache?.let { return it }
        synchronized(this) {
            val out = runCatching {
                val f = file(ctx)
                if (!f.exists()) return@runCatching emptyList()
                val a = JSONArray(f.readText())
                (0 until a.length()).mapNotNull { a.optJSONObject(it) }.mapNotNull { o ->
                    val e = o.optString("endpoint")
                    if (!e.startsWith("https://")) return@mapNotNull null
                    Peer(o.optString("id"), o.optString("name", "iPhone"),
                        WebPush.Sub(e, o.optString("p256dh"), o.optString("auth")),
                        o.optString("dev"), o.optString("lang", "en"), o.optLong("added"),
                        o.optString("secret"), o.optBoolean("broken"), o.optBoolean("pc"),
                        o.optString("kind"), o.optBoolean("laptop"))
                }
            }.getOrDefault(emptyList())
            cache = out
            return out
        }
    }

    private fun save(ctx: Context, list: List<Peer>) {
        synchronized(this) {
            val a = JSONArray()
            list.forEach { p ->
                a.put(JSONObject().put("id", p.id).put("name", p.name).put("endpoint", p.sub.endpoint)
                    .put("p256dh", p.sub.p256dh).put("auth", p.sub.auth).put("dev", p.devId)
                    .put("lang", p.lang).put("added", p.added).put("secret", p.secret).put("broken", p.broken).put("pc", p.pc).put("kind", p.kind).put("laptop", p.laptop))
            }
            val f = file(ctx)
            val tmp = File(f.path + ".tmp")
            tmp.writeText(a.toString())
            tmp.renameTo(f)
            cache = list
        }
        ShareState.notifyChanged()
        Thread { runCatching { DirectShare.publish(ctx) } }.start()
        KnockService.sync(ctx)
    }

    fun byId(ctx: Context, id: String): Peer? = all(ctx).firstOrNull { it.id == id }
    fun isPaired(ctx: Context, devId: String): Boolean = all(ctx).any { it.devId == devId && !it.broken }
    fun isBroken(ctx: Context, devId: String): Boolean = all(ctx).any { it.devId == devId && it.broken }

    /** The paired iPhone [id], if [secret] is its secret (constant-time). */
    fun bySecret(ctx: Context, id: String, secret: String): Peer? =
        all(ctx).firstOrNull { it.id == id && it.secret.isNotEmpty() && LinkCode.matches(secret, it.secret) }

    private fun validSub(endpoint: String, p256dh: String, auth: String): Boolean =
        endpoint.startsWith("https://") && endpoint.length <= 1000 &&
            runCatching { WebPush.publicFromRaw(WebPush.unb64(p256dh)); WebPush.unb64(auth).size >= 16 }.getOrDefault(false)

    /** The web app made a new subscription for a paired iPhone (its old one was dropped by iOS). */
    fun reconnect(ctx: Context, id: String, secret: String, endpoint: String, p256dh: String, auth: String): Peer? {
        val peer = bySecret(ctx, id, secret) ?: return null
        if (!validSub(endpoint, p256dh, auth)) return null
        val fresh = peer.copy(sub = WebPush.Sub(endpoint, p256dh, auth), broken = false)
        save(ctx, all(ctx).map { if (it.id == id) fresh else it })
        return fresh
    }

    /** Paired iPhone [id] opened the page as page device [devId] (a new one each time sharing restarts). */
    fun rebind(ctx: Context, id: String, devId: String) {
        val all = all(ctx)
        if (all.none { it.id == id && it.devId != devId }) return
        save(ctx, all.map { if (it.id == id) it.copy(devId = devId) else it })
    }

    fun remove(ctx: Context, id: String) =save(ctx, all(ctx).filter { it.id != id })

    fun setLaptop(ctx: Context, id: String, laptop: Boolean) =
        save(ctx, all(ctx).map { if (it.id == id) it.copy(laptop = laptop) else it })

    fun rename(ctx: Context, id: String, name: String) {
        val clean = name.trim().take(40).ifEmpty { return }
        save(ctx, all(ctx).map { if (it.id == id) it.copy(name = clean) else it })
    }

    /**
     * The web app's address with everything it needs in the #fragment (never sent to GitHub):
     * v=1, a=this phone's id, n=its name, k=push key, u=where to come back, c=one-time code.
     */
    fun pairLink(ctx: Context, dev: Devices.Device, base: String, lang: String): String {
        val now = SystemClock.elapsedRealtime()
        codes.entries.removeIf { now - it.value.at > CODE_MS }
        val code = codes.entries.firstOrNull { it.value.devId == dev.id }?.key
            ?: LinkCode.new().also { codes[it] = Pending(dev.id, dev.label(), now, dev.kind) }
        val j = JSONObject().put("v", 1).put("a", appId(ctx)).put("n", DeviceNamePref.effective(ctx))
            .put("k", WebPush.b64(keys(ctx).second)).put("u", base.trimEnd('/') + "/pp").put("c", code).put("l", lang)
        return WebPush.SITE + "#" + WebPush.b64(j.toString().toByteArray())
    }

    /** The web app came back with a push address for code [code]. Returns the iPhone's name, or null. */
    fun accept(ctx: Context, code: String, endpoint: String, p256dh: String, auth: String, lang: String, pc: Boolean = false, laptop: Boolean = false): Peer? {
        val key = codes.keys.firstOrNull { LinkCode.matches(code, it) } ?: return null
        val pend = codes[key] ?: return null
        if (SystemClock.elapsedRealtime() - pend.at > CODE_MS) { codes.remove(key); return null }
        if (!validSub(endpoint, p256dh, auth)) return null
        codes.remove(key)
        val old = all(ctx).filter { it.devId != pend.devId && it.sub.endpoint != endpoint }
        val prev = all(ctx).firstOrNull { it.devId == pend.devId || it.sub.endpoint == endpoint }
        val peer = Peer(prev?.id ?: LinkCode.new().take(12), prev?.name ?: pend.name,
            WebPush.Sub(endpoint, p256dh, auth), pend.devId, lang, System.currentTimeMillis(),
            prev?.secret?.takeIf { it.isNotEmpty() } ?: LinkCode.new(), false, pc, pend.kind, pc && laptop)
        save(ctx, listOf(peer) + old)
        return peer
    }

    /**
     * Wakes [peer] with a notification that opens [url]. Blocking network: off the main thread.
     * A dropped subscription marks the iPhone [Peer.broken] until it reconnects.
     */
    /** Notifications waiting for the iPhone to say it showed them (nonce → answered). */
    private val acks = java.util.concurrent.ConcurrentHashMap<String, Boolean>()

    /** The iPhone showed notification [nonce] (its worker calls /ack on this phone). */
    fun ack(nonce: String?) { if (!nonce.isNullOrEmpty()) acks.replace(nonce, false, true) }

    /** Waits up to [ms] for [nonce]'s answer. Blocking: off the main thread. */
    fun awaitAck(nonce: String, ms: Long): Boolean {
        val until = SystemClock.elapsedRealtime() + ms
        while (SystemClock.elapsedRealtime() < until) {
            if (acks[nonce] == true) break
            SystemClock.sleep(200)
        }
        return acks.remove(nonce) == true
    }

    /** The web app removed this phone: forget it here too. */
    fun unpair(ctx: Context, id: String, secret: String): Boolean {
        val peer = bySecret(ctx, id, secret) ?: return false
        remove(ctx, peer.id)
        return true
    }

    fun notify(ctx: Context, peer: Peer, url: String, files: Int, nonce: String = ""): WebPush.Result {
        val (priv, pub) = keys(ctx)
        val body = if (files > 0) I18n.pluralIn(peer.lang, files, "%d file is waiting. Tap to open.", "%d files are waiting. Tap to open.")
        else I18n.tr(peer.lang, "Something is waiting. Tap to open.")
        val payload = JSONObject().put("t", DeviceNamePref.effective(ctx)).put("b", body).put("u", url).put("a", appId(ctx)).put("l", peer.lang)
            .apply { if (nonce.isNotEmpty()) { put("n", nonce); acks[nonce] = false } }.toString()
        val r = WebPush.send(peer.sub, payload, priv, pub)
        if (r != WebPush.Result.OK && nonce.isNotEmpty()) acks.remove(nonce)   // nobody will wait for it
        if (r == WebPush.Result.GONE) save(ctx, all(ctx).map { if (it.id == peer.id) it.copy(broken = true) else it })
        return r
    }
}
