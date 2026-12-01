package dev.astradrop

import android.content.Context

/**
 * A readable model name for a device that opened the page.
 *
 * Android browsers give a model code ("SM-S931B", "V2547A"): the user agent has it on older
 * Chrome and on other browsers, newer Chrome only tells it to the HTTPS copy of the page (client
 * hints). The code is looked up in [DeviceDb]. Safari never tells the model at all, only the
 * screen size, so iPhones get the size class (see IPHONES).
 */
object DeviceNames {

    /**
     * Screen in CSS pixels (short x long side) @ pixel ratio → the most Safari lets us know. Each
     * size is shared by several models and regular and Pro models share sizes. Only sizes where
     * EVERY iPhone with that screen has the same name get one; everything else is just "iPhone".
     * (Display Zoom only makes the reported size smaller, so a zoomed phone falls back to "iPhone".)
     */
    private val IPHONES = mapOf(
        "414x736@3" to "iPhone Plus",    // 8 Plus, 7 Plus, 6s Plus: all Plus
        "420x912@3" to "iPhone Air",     // only the Air
        "440x956@3" to "iPhone Pro Max", // 18 Pro Max, 17 Pro Max, 16 Pro Max: all Pro Max
        "466x678@3" to "iPhone Duo",     // folded (no other iPhone has this size)
        "626x890@3" to "iPhone Duo",     // unfolded
        // not certain → "iPhone": 320x568 (SE 1, 5s), 375x667 (SE 2/3, 8, 7, 6s), 375x812 (mini, X, XS,
        // 11 Pro), 414x896@2 (11, XR), 414x896@3 (11 Pro Max, XS Max), 390x844 (12–14, 16e, 12/13 Pro),
        // 428x926 (14 Plus, 12/13 Pro Max), 393x852 (14 Pro, 15, 15 Pro, 16), 430x932 (Plus and Pro Max),
        // 402x874 (16 Pro, 17, 17 Pro)
    )

    private fun key(w: Int, h: Int, ratio: Float) = "${minOf(w, h)}x${maxOf(w, h)}@${Math.round(ratio)}"

    /**
     * Model token in an Android user agent: "Android 14; SM-S931B Build/…", vivo/Xiaomi browsers'
     * "Android 16; zh-CN; V2547A Build/…", or "Android 14; Pixel 9)". Null when hidden ("K").
     */
    fun modelFromUa(ua: String?): String? {
        if (ua == null || !ua.contains("Android")) return null
        val model = Regex(";\\s*([^;()]+?)\\s+Build/").find(ua)?.groupValues?.get(1)?.trim()
            ?: Regex("Android [\\d.]+;(?:\\s*U;)?\\s*([^;)]+)\\)").find(ua)?.groupValues?.get(1)?.trim()
            ?: return null
        return model.takeIf { it.length > 1 && it != "K" && !it.startsWith("wv") && !Regex("^[a-z]{2}[-_][A-Za-z]{2}$").matches(it) }
    }

    /** The model code's marketing name from [lookup] (the database), else the code itself. */
    fun androidName(model: String, lookup: (String) -> String? = { null }): String {
        val m = model.trim()
        return lookup(m) ?: m.take(40)
    }

    fun iphoneName(w: Int, h: Int, ratio: Float): String? =
        if (w <= 0 || h <= 0) null else IPHONES[key(w, h, ratio)]

    /**
     * Best name for a device from what its page reports: [kind] from the first request's user
     * agent, [model] from client hints, and the screen. Null when nothing better than [kind].
     */
    fun resolve(
        kind: String, ua: String?, model: String?, w: Int, h: Int, ratio: Float, touch: Boolean,
        lookup: (String) -> String? = { null },
    ): String? = when {
        kind == "iPhone" -> iphoneName(w, h, ratio)
        // iPadOS Safari says it's a Mac; so does the unfolded iPhone Duo, which is 3x where iPads are 2x
        kind == "Mac" && touch -> iphoneName(w, h, ratio) ?: "iPad"
        kind == "Android phone" -> (model?.takeIf { it.isNotBlank() } ?: modelFromUa(ua))?.let { androidName(it, lookup) }
        else -> null
    }
}

/**
 * Android model codes → names, from assets/devices.tsv ("CODE\tName" per line, codes upper
 * case; the APK compresses it). Loaded the first time a device needs it. Kept as plain .tsv:
 * the build unpacks a .gz asset and drops the extension, so a .gz name would never be found.
 */
object DeviceDb {
    @Volatile private var map: Map<String, String>? = null

    fun lookup(ctx: Context, code: String): String? {
        val m = map ?: synchronized(this) { map ?: load(ctx).also { map = it } }
        val c = code.trim().uppercase()
        // exact code, then without a region suffix ("SM-S931B/DS", "SM-S931U1" → "SM-S931")
        return m[c] ?: m[c.substringBefore('/')] ?: Regex("^(SM-[A-Z]\\d{3})").find(c)?.let { m[it.groupValues[1]] }
    }

    private fun load(ctx: Context): Map<String, String> = try {
        val out = HashMap<String, String>(65536)
        ctx.assets.open("devices.tsv").bufferedReader().forEachLine { line ->
            val tab = line.indexOf('\t')
            if (tab > 0) out[line.substring(0, tab)] = line.substring(tab + 1)
        }
        out
    } catch (_: Exception) {
        emptyMap()
    }
}
