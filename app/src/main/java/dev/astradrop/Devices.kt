package dev.astradrop

import android.content.Context
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

object PinPref {
    fun pin(ctx: Context): String = try {
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).getString("access_pin", "").orEmpty()
    } catch (_: Exception) { "" }

    fun set(ctx: Context, raw: String) {
        val clean = raw.filter { it.isDigit() }.take(8)
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).edit()
            .putString("access_pin", if (clean.length >= 4) clean else "").apply()
    }

    fun enabled(ctx: Context) = pin(ctx).length >= 4
}

object TrustPref {
    fun on(ctx: Context): Boolean = try {
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).getBoolean("trust_devices", false)
    } catch (_: Exception) { false }

    fun set(ctx: Context, v: Boolean) =
        ctx.getSharedPreferences("astradrop", Context.MODE_PRIVATE).edit().putBoolean("trust_devices", v).apply()
}

/**
 * The phones that have opened the page, each with its own secret (kept in a cookie).
 *
 * The link handed over by a tap or the QR code carries a one-time ticket (`?k=`). The first
 * browser that opens it swaps the ticket for a cookie, and the ticket is used up: the next tap
 * or code carries a new one. So a link seen over someone's shoulder, copied, or left in a
 * browser's history opens nothing; only the phone that was handed it gets in.
 */
object Devices {
    private const val CONNECTED_MS = 15_000L
    private const val HANDOFF_MS = 10 * 60_000L
    private const val TICKET_TTL_MS = 15 * 60_000L
    private const val MAX_EXTRA_TICKETS = 64
    private const val PIN_WINDOW_MS = 30_000L
    private const val PIN_MAX_TRIES = 5

    enum class PinStatus { OK, WRONG, LOCKED }
    data class PinResult(val status: PinStatus, val dev: Device? = null)

    class Device(val id: String, val secret: String, val kind: String, val no: Int, @Volatile var approved: Boolean, val trusted: Boolean = false) {
        @Volatile var ip: String? = null
        @Volatile var lastSeen = 0L
        /** Shared files this device has fetched in full (opened, saved or in a downloaded archive). */
        val got: MutableSet<String> = ConcurrentHashMap.newKeySet()
        /** Texts sent from this specific web device during the session. */
        val webTexts = CopyOnWriteArrayList<SharedText>()
        private val nextWebTextId = AtomicInteger(1)
        /** The set of files it was last told "you have them all" about (so it's said once). */
        @Volatile var doneFor = ""

        /** Its model ("Galaxy S25", "iPhone 15 / 16"), from the page or typed by the user; null = unknown. */
        @Volatile var model: String? = null
        /** The user renamed it: what the page reports no longer replaces [model]. */
        @Volatile var renamed = false
        /** Its own Compress (true) / Original (false) pick per shared file; absent = the phone's choice. */
        val choice = ConcurrentHashMap<String, Boolean>()

        private fun base(): String = model ?: kind

        /** Numbered only while another device has the same name: "iPhone 15 / 16 2". */
        private fun dupNo(): Int {
            val same = list.filter { it.base() == base() }
            return if (same.size > 1) same.indexOf(this) + 1 else if (model == null) no else 1
        }

        /** "Galaxy S25", or "iPhone" (in the app's language) while the model isn't known. */
        fun label(): String {
            val n = dupNo()
            return (model ?: I18n.t(kind)) + if (n > 1) " $n" else ""
        }

        /** Source tag stored in history (kind names are translated when shown, models aren't). */
        fun historyFrom(): String {
            val n = dupNo()
            return if (n > 1) "${base()}#$n" else base()
        }

        fun addWebText(text: String): SharedText? {
            val t = text.trim().take(ShareState.MAX_TEXT)
            if (t.isEmpty()) return null
            val st = SharedText("w" + nextWebTextId.getAndIncrement(), t)
            webTexts.add(0, st)
            while (webTexts.size > 30) webTexts.removeAt(webTexts.lastIndex)
            return st
        }
    }

    private val list = CopyOnWriteArrayList<Device>()
    /** Per-tap/copy one-time tickets so multiple iPhones can tap rapidly without invalidating each other. */
    private val extraTickets = ConcurrentHashMap<String, Long>()
    /** One-time tickets that move an already-joined device to the HTTPS copy of the page. */
    private val handoffs = ConcurrentHashMap<String, Pair<Device, Long>>()
    private val pinFails = ConcurrentHashMap<String, Pair<Int, Long>>()
    @Volatile private var trustedLoaded = false

    /** The ticket in the link that the next tap or QR scan hands over. */
    @Volatile var ticket: String = LinkCode.new(); private set

    fun all(): List<Device> = list.toList()
    fun connected(): List<Device> {
        val now = SystemClock.elapsedRealtime()
        val transferring = Visits.transfers().mapNotNull { it.dev?.id }.toHashSet()
        return list.filter { it.approved && ((it.lastSeen > 0 && now - it.lastSeen < CONNECTED_MS) || it.id in transferring) }
    }
    fun pending(): List<Device> = list.filter { !it.approved }

    fun bySecret(secret: String?): Device? =
        if (secret.isNullOrEmpty()) null else list.firstOrNull { LinkCode.matches(secret, it.secret) }

    /** Issues an independent one-time ticket (e.g. for Copy link) without rotating the live QR ticket. */
    fun issueTicket(): String {
        val now = SystemClock.elapsedRealtime()
        extraTickets.entries.removeIf { now - it.value > TICKET_TTL_MS }
        while (extraTickets.size >= MAX_EXTRA_TICKETS) {
            val oldest = extraTickets.entries.minByOrNull { it.value }?.key ?: break
            extraTickets.remove(oldest)
        }
        return LinkCode.new().also { extraTickets[it] = now }
    }

    /** Moves the current live ticket into the valid pool and rotates [ticket] so rapid NFC taps all work. */
    fun rotateIntoPool() {
        synchronized(this) {
            val now = SystemClock.elapsedRealtime()
            extraTickets.entries.removeIf { now - it.value > TICKET_TTL_MS }
            while (extraTickets.size >= MAX_EXTRA_TICKETS) {
                val oldest = extraTickets.entries.minByOrNull { it.value }?.key ?: break
                extraTickets.remove(oldest)
            }
            extraTickets[ticket] = now
            ticket = LinkCode.new()
        }
        ShareState.notifyChanged()
    }

    /**
     * Uses up [given] if it is the current ticket, a pooled tap ticket, or a handoff ticket, and
     * returns the device it lets in: [current] when that browser already has a cookie, otherwise
     * a new device (waiting for approval when [ask] is on). Null when invalid or already used.
     */
    fun join(given: String, userAgent: String?, current: Device?, ask: Boolean): Device? {
        synchronized(this) {
            if (LinkCode.matches(given, ticket)) {
                ticket = LinkCode.new()
                val dev = current ?: newDevice(userAgent, ask).also { list.add(it) }
                ShareState.notifyChanged()
                return dev
            }
            val extraKey = extraTickets.keys.firstOrNull { LinkCode.matches(given, it) }
            if (extraKey != null) {
                val issuedAt = extraTickets.remove(extraKey)
                if (issuedAt != null && SystemClock.elapsedRealtime() - issuedAt <= TICKET_TTL_MS) {
                    val dev = current ?: newDevice(userAgent, ask).also { list.add(it) }
                    ShareState.notifyChanged()
                    return dev
                }
            }
            return redeemHandoff(given)
        }
    }

    /** A one-time ticket for [dev] to open the page's HTTPS copy (a separate site, so no cookie there yet). */
    fun handoff(dev: Device): String {
        val now = SystemClock.elapsedRealtime()
        handoffs.entries.removeIf { now - it.value.second > HANDOFF_MS }
        handoffs.entries.firstOrNull { it.value.first === dev }?.let { return it.key }
        val t = LinkCode.new()
        handoffs[t] = dev to now
        return t
    }

    private fun redeemHandoff(given: String): Device? {
        val key = handoffs.keys.firstOrNull { LinkCode.matches(given, it) } ?: return null
        val (dev, at) = handoffs.remove(key) ?: return null
        if (SystemClock.elapsedRealtime() - at > HANDOFF_MS || dev !in list) return null
        return dev
    }

    fun joinByPin(ctx: Context, clientIp: String?, givenPin: String, userAgent: String?, ask: Boolean): PinResult {
        val ip = clientIp ?: "unknown"
        val now = SystemClock.elapsedRealtime()
        val rec = pinFails[ip]
        if (rec != null && now - rec.second < PIN_WINDOW_MS && rec.first >= PIN_MAX_TRIES) {
            return PinResult(PinStatus.LOCKED)
        }
        val real = PinPref.pin(ctx)
        if (real.length < 4 || !LinkCode.matches(givenPin.trim(), real)) {
            val count = if (rec != null && now - rec.second < PIN_WINDOW_MS) rec.first + 1 else 1
            pinFails[ip] = count to now
            return PinResult(if (count >= PIN_MAX_TRIES) PinStatus.LOCKED else PinStatus.WRONG)
        }
        pinFails.remove(ip)
        val dev = synchronized(this) {
            newDevice(userAgent, ask).also { list.add(it) }
        }
        if (dev.approved && TrustPref.on(ctx)) saveTrusted(ctx)
        ShareState.notifyChanged()
        return PinResult(PinStatus.OK, dev)
    }

    fun approve(id: String, ctx: Context? = null) {
        list.firstOrNull { it.id == id }?.approved = true
        if (ctx != null && TrustPref.on(ctx)) saveTrusted(ctx)
        ShareState.notifyChanged()
    }

    /** Throws the device out: its page stops working until it's handed the link again. */
    fun remove(id: String, ctx: Context? = null) {
        val gone = list.filter { it.id == id }
        list.removeAll { it.id == id }
        // its compressed copies go too, unless the phone or another device still uses them
        gone.flatMap { it.choice.keys }.toSet().forEach { Compressor.dropUnused(it) }
        handoffs.entries.removeIf { it.value.first.id == id }
        if (ctx != null && TrustPref.on(ctx)) untrust(ctx, id)
        ShareState.notifyChanged()
    }

    /** New link: everyone has to be handed it again (except persisted trusted devices when reloaded). */
    fun clear() {
        synchronized(this) {
            val ids = list.flatMap { it.choice.keys }.toSet()
            list.clear()
            ids.forEach { Compressor.dropUnused(it) }
            extraTickets.clear()
            handoffs.clear()
            ticket = LinkCode.new()
        }
    }

    private fun trustedFile(ctx: Context) = File(ctx.filesDir, "trusted.json")

    fun hasTrusted(ctx: Context): Boolean = runCatching {
        val f = trustedFile(ctx)
        f.exists() && JSONArray(f.readText()).length() > 0
    }.getOrDefault(false)

    private fun untrust(ctx: Context, id: String) {
        synchronized(this) {
            try {
                val f = trustedFile(ctx)
                if (!f.exists()) return
                val old = JSONArray(f.readText())
                val arr = JSONArray()
                for (i in 0 until old.length()) {
                    val o = old.optJSONObject(i) ?: continue
                    if (o.optString("id") != id) arr.put(o)
                }
                val tmp = File(f.path + ".tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(f)
            } catch (_: Exception) {
            }
        }
    }

    fun saveTrusted(ctx: Context) {
        if (!TrustPref.on(ctx)) return
        synchronized(this) {
            try {
                val merged = LinkedHashMap<String, JSONObject>()
                val f = trustedFile(ctx)
                if (f.exists()) {
                    runCatching {
                        val old = JSONArray(f.readText())
                        for (i in 0 until old.length()) {
                            val o = old.optJSONObject(i) ?: continue
                            val id = o.optString("id")
                            if (id.isNotEmpty()) merged[id] = o
                        }
                    }
                }
                for (d in list) {
                    if (!d.approved) continue
                    merged[d.id] = JSONObject().apply {
                        put("id", d.id)
                        put("secret", d.secret)
                        put("kind", d.kind)
                        put("no", d.no)
                        d.model?.let { put("model", it) }
                        put("renamed", d.renamed)
                    }
                }
                val arr = JSONArray()
                for (o in merged.values) arr.put(o)
                val tmp = File(f.path + ".tmp")
                tmp.writeText(arr.toString())
                tmp.renameTo(f)
            } catch (_: Exception) {
            }
        }
    }

    fun loadTrusted(ctx: Context) {
        if (!TrustPref.on(ctx)) return
        synchronized(this) {
            if (trustedLoaded) return
            trustedLoaded = true
            try {
                val f = trustedFile(ctx)
                if (!f.exists()) return
                val arr = JSONArray(f.readText())
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val id = o.optString("id")
                    val sec = o.optString("secret")
                    val kind = o.optString("kind", "iPhone")
                    val no = o.optInt("no", 1)
                    if (id.isEmpty() || sec.isEmpty()) continue
                    if (list.none { it.id == id }) list.add(Device(id, sec, kind, no, approved = true, trusted = true).apply {
                        model = o.optString("model").ifEmpty { null }
                        renamed = o.optBoolean("renamed")
                    })
                }
            } catch (_: Exception) {
            }
        }
    }

    fun forgetTrusted(ctx: Context) {
        synchronized(this) {
            trustedLoaded = false
            runCatching { trustedFile(ctx).delete() }
        }
    }

    /** "iPhone", then "iPhone 2" for a second one, and so on. */
    private fun newDevice(userAgent: String?, ask: Boolean): Device {
        val kind = when {
            userAgent == null -> "iPhone"
            userAgent.contains("iPad") -> "iPad"
            userAgent.contains("iPhone") -> "iPhone"
            userAgent.contains("Macintosh") -> "Mac"
            userAgent.contains("Android") -> "Android phone"
            else -> "Device"
        }
        val no = (list.filter { it.kind == kind }.maxOfOrNull { it.no } ?: 0) + 1
        return Device(LinkCode.new(), LinkCode.new(), kind, no, approved = !ask).apply {
            model = DeviceNames.resolve(kind, userAgent, null, 0, 0, 0f, false)
        }
    }

    /** The page reported its screen (and, on Android over HTTPS, its model code): name it from that. */
    fun hello(ctx: Context, dev: Device, ua: String?, model: String?, w: Int, h: Int, ratio: Float, touch: Boolean) {
        if (dev.renamed) return
        val name = DeviceNames.resolve(dev.kind, ua, model, w, h, ratio, touch) { DeviceDb.lookup(ctx, it) } ?: return
        if (name == dev.model) return
        dev.model = name
        if (dev.approved && TrustPref.on(ctx)) saveTrusted(ctx)
        ShareState.notifyChanged()
    }

    /** The user typed a name for [dev] on the phone (blank = back to the detected one next time). */
    fun rename(ctx: Context, dev: Device, name: String) {
        val clean = name.trim().take(40)
        dev.model = clean.ifEmpty { null }
        dev.renamed = clean.isNotEmpty()
        if (dev.approved && TrustPref.on(ctx)) saveTrusted(ctx)
        ShareState.notifyChanged()
    }

    /** How many of the shared files [dev] has, out of how many. */
    fun progress(dev: Device): Pair<Int, Int> {
        val ids = ShareState.items.map { it.id }
        return ids.count { it in dev.got } to ids.size
    }

    /** "2 devices" or the one device's name: who has the page open right now. */
    fun connectedLabel(): String {
        val c = connected()
        return if (c.size == 1) c[0].label() else I18n.plural(c.size, "%d device", "%d devices")
    }
}
