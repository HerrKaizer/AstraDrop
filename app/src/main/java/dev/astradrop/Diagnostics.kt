package dev.astradrop

import android.content.Context
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.os.Build
import android.os.PowerManager
import dev.astradrop.engine.Engine
import java.net.Inet4Address
import java.net.NetworkInterface

/**
 * Settings → "Copy diagnostics": one block of text a tester pastes into a GitHub issue. What differs
 * between phones (skin and its version, network interface names, which engine steps worked) plus
 * SolEngine's recent events. Stays in English; no file names, links, network names or passwords.
 * Blocking (asks the engine): call off the main thread.
 */
object Diagnostics {
    fun collect(ctx: Context): String = buildString {
        val pm = ctx.packageManager
        val info = runCatching { pm.getPackageInfo(ctx.packageName, 0) }.getOrNull()
        fun yes(b: Boolean) = if (b) "yes" else "no"
        fun on(b: Boolean) = if (b) "on" else "off"

        appendLine("AstraDrop ${info?.versionName} (${info?.longVersionCode})")
        appendLine("${Build.MANUFACTURER} ${Build.MODEL} (${Build.DEVICE}) · Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("Build: ${Build.DISPLAY} · security patch ${Build.VERSION.SECURITY_PATCH}")
        appendLine("Skin: ${Skin.describe()}" + (skin()?.let { " · $it" } ?: ""))
        region()?.let { appendLine("Region: $it") }

        // NFC and tap
        val nfc = NfcAdapter.getDefaultAdapter(ctx)
        val hce = pm.hasSystemFeature("android.hardware.nfc.hce")
        appendLine()
        appendLine("NFC: ${if (nfc == null) "none" else on(nfc.isEnabled)} · HCE: ${yes(hce)}")
        if (nfc != null && hce) runCatching {
            val ce = CardEmulation.getInstance(nfc)
            appendLine("Tag service allowed for AID: ${yes(ce.categoryAllowsForegroundPreference(CardEmulation.CATEGORY_OTHER))}")
        }

        // Autopilot / SolEngine
        appendLine()
        val running = AutoNfc.setUp(ctx) && Engine.running(ctx)
        appendLine("Autopilot: ${on(AutoNfc.enabled(ctx))} · paired: ${yes(AutoNfc.setUp(ctx))} · SolEngine: ${if (running) "running" else "not running"}")
        appendLine("Last start: ${AutoNfc.lastStart ?: "-"}")
        appendLine("Parts: NFC ${on(AutoNfc.feature(ctx, AutoNfc.NFC))} · hotspot ${on(AutoNfc.feature(ctx, AutoNfc.HOTSPOT))}" +
            " · Fast hotspot ${on(AutoNfc.feature(ctx, AutoNfc.FAST5))} · permissions ${on(AutoNfc.feature(ctx, AutoNfc.PERMS))}")
        appendLine("Developer options: ${on(Engine.devOptionsOn(ctx))} · Wireless debugging: ${on(Engine.wirelessDebuggingOn(ctx))}" +
            " · on Wi-Fi: ${yes(Engine.isOnWifi(ctx))} · secure settings: ${yes(Engine.hasWss(ctx))}")
        appendLine("Accessibility (NFC pill): ${on(Island.a11yEnabled(ctx))}")

        // permissions
        val pw = ctx.getSystemService(PowerManager::class.java)
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        appendLine("Notifications: ${yes(nm?.areNotificationsEnabled() == true)} · battery unrestricted: ${yes(pw?.isIgnoringBatteryOptimizations(ctx.packageName) == true)}")

        // networks: interface names differ between brands (that's how the hotspot is recognised)
        appendLine()
        appendLine("Sharing: ${if (ShareState.running) "on" else "off"} · port ${ShareState.port} · HTTPS ${if (ShareState.tlsPort > 0) "on" else "off"}")
        runCatching {
            for (ni in NetworkInterface.getNetworkInterfaces().toList()) {
                if (!ni.isUp || ni.isLoopback) continue
                val v4 = ni.inetAddresses.toList().filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
                if (v4.isEmpty()) continue
                val kind = ShareState.localAddresses().firstOrNull { it.iface == ni.name }?.kind ?: "ignored"
                appendLine("  ${ni.name}: ${v4.joinToString()} → $kind")
            }
        }
        if (running) {
            Engine.cmd(ctx, "PROPS", 3000)?.takeIf { it.isNotBlank() }?.let { props ->
                appendLine()
                appendLine("Properties:")
                props.split('\u001e').forEach { appendLine("  $it") }
            }
            appendLine()
            appendLine("SolEngine events:")
            val log = Engine.cmd(ctx, "LOG", 3000)
            if (log.isNullOrBlank()) appendLine("  (none)")
            else log.split('\u001e').forEach { appendLine("  ${scrub(it)}") }
        }
        CrashLog.last(ctx)?.let {
            appendLine()
            appendLine("Last crash:")
            it.lines().forEach { l -> appendLine("  $l") }
        }
    }.trimEnd()

    /** Hotspot names and passwords never leave the phone in a report. */
    private fun scrub(line: String) = line
        .replace(Regex("(ssid|SSID|name|pass|password)[=:]\\s*\\S+"), "$1=…")

    /** CN vs global and the like: these change which Settings pages and packages exist. */
    private fun region(): String? {
        val keys = listOf("ro.product.mod_device", "ro.miui.region", "ro.vivo.product.overseas", "ro.csc.sales_code",
            "ro.product.system.name", "ro.oplus.image.my_region.type", "ro.build.oplus_nv_id", "ro.product.locale")
        return keys.mapNotNull { k -> sysProp(k).takeIf { it.isNotBlank() }?.let { "$k=$it" } }.joinToString(" · ").ifEmpty { null }
    }

    private fun sysProp(k: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String
    }.getOrDefault("")

    /** The skin and its version from the well-known system properties, if any. */
    private fun skin(): String? {
        val props = listOf(
            "ro.vivo.os.version" to "OriginOS/Funtouch",
            "ro.mi.os.version.name" to "HyperOS",
            "ro.miui.ui.version.name" to "MIUI",
            "ro.build.version.oneui" to "One UI",
            "ro.build.version.oplusrom" to "ColorOS/OxygenOS",
            "ro.build.version.opporom" to "ColorOS",
            "ro.build.version.realmeui" to "realme UI",
            "ro.build.version.emui" to "EMUI",
            "ro.build.version.magic" to "MagicOS",
            "ro.build.version.nothing" to "Nothing OS",
        )
        val get = runCatching { Class.forName("android.os.SystemProperties").getMethod("get", String::class.java) }.getOrNull() ?: return null
        val found = props.mapNotNull { (k, name) ->
            (runCatching { get.invoke(null, k) as String }.getOrNull())?.takeIf { it.isNotBlank() }?.let { "$name $it" }
        }
        return found.joinToString(" · ").ifEmpty { null }
    }
}
