package dev.astradrop

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build

/**
 * What differs between Android skins, in one place: where Build number is, which extra developer
 * switches SolEngine needs, and each skin's own "start by itself" page (none of this has an API).
 * Detected from the skins' own system properties first, the brand second (Redmi/POCO run HyperOS,
 * newer OnePlus run ColorOS underneath).
 * Sources: the skins' support pages, Shizuku's setup guide, AutoStarter, dontkillmyapp.com.
 */
object Skin {
    /** TRANSSION = Tecno (HiOS), Infinix (XOS), itel. MOTOROLA and NOTHING are close to stock: standard paths. */
    enum class Kind { VIVO, XIAOMI, SAMSUNG, COLOROS, HUAWEI, HONOR, TRANSSION, MOTOROLA, NOTHING, OTHER }

    private fun prop(k: String): String = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java).invoke(null, k) as String
    }.getOrDefault("")

    val kind: Kind by lazy {
        val b = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        when {
            prop("ro.vivo.os.version").isNotEmpty() || "vivo" in b || "iqoo" in b -> Kind.VIVO
            prop("ro.mi.os.version.name").isNotEmpty() || prop("ro.miui.ui.version.name").isNotEmpty() ||
                "xiaomi" in b || "redmi" in b || "poco" in b -> Kind.XIAOMI
            prop("ro.build.version.oneui").isNotEmpty() || "samsung" in b -> Kind.SAMSUNG
            prop("ro.build.version.oplusrom").isNotEmpty() || prop("ro.build.version.opporom").isNotEmpty() ||
                "oppo" in b || "oneplus" in b || "realme" in b -> Kind.COLOROS
            prop("ro.build.version.magic").isNotEmpty() || "honor" in b -> Kind.HONOR
            "huawei" in b -> Kind.HUAWEI
            "tecno" in b || "infinix" in b || "itel" in b || "transsion" in b -> Kind.TRANSSION
            "motorola" in b || "moto" in b || "lenovo" in b -> Kind.MOTOROLA
            "nothing" in b || "cmf" in b -> Kind.NOTHING
            else -> Kind.OTHER
        }
    }

    /** Setup step 1: where the seven taps go on this phone. */
    fun buildNumberText(): String = when (kind) {
        Kind.XIAOMI -> "Open About phone and tap **OS version** (MIUI version on older phones) seven times, until it says you're a developer. Developer options is then under Additional settings. Then come back here."
        Kind.SAMSUNG -> "Open About phone → **Software information** and tap **Build number** seven times, then enter your PIN. Then come back here."
        Kind.COLOROS -> "Open About device → **Version** and tap **Build number** seven times, until it says you're a developer. Then come back here."
        Kind.VIVO -> "Open About phone and tap **Software version** (or Build number) seven times, until it says you're a developer. Then come back here."
        else -> "Open About phone and tap **Build number** seven times, until it says you're a developer. On some phones it's under Software information or Version. Then come back here."
    }

    /** Setup step 2: the extra switch this skin needs before SolEngine may change settings. */
    fun debugHint(): String? = when (kind) {
        Kind.XIAOMI -> "Tip for Xiaomi/HyperOS: also turn on **USB debugging (Security settings)** in Developer options. It needs a SIM card and a signed-in Xiaomi account."
        Kind.COLOROS -> "Tip for Oppo/OnePlus/Realme: also turn on **Disable permission monitoring** in Developer options."
        Kind.SAMSUNG -> "Tip for Samsung: if Wireless debugging won't turn on, switch off **Auto Blocker** in Settings → Security and privacy."
        else -> null
    }

    /** Skins that stop apps from starting by themselves after a restart unless allowed by hand. */
    fun needsAutostart() = kind in setOf(Kind.XIAOMI, Kind.COLOROS, Kind.VIVO, Kind.HUAWEI, Kind.HONOR, Kind.TRANSSION)

    fun autostartText(): String = when (kind) {
        Kind.XIAOMI -> "Xiaomi phones also need **Autostart** for AstraDrop, so Autopilot comes back by itself after a restart."
        Kind.COLOROS -> "Oppo, OnePlus and Realme phones also need **Auto launch** for AstraDrop, so Autopilot comes back by itself after a restart."
        Kind.VIVO -> "vivo phones also need **Background startup** for AstraDrop, so Autopilot comes back by itself after a restart."
        Kind.TRANSSION -> "Tecno, Infinix and itel phones also need **Auto-start** for AstraDrop (in Phone Master), so Autopilot comes back by itself after a restart."
        else -> "This phone also needs AstraDrop allowed to **start by itself** (App launch), so Autopilot comes back after a restart."
    }

    /** The skin's own autostart page, most specific first; app info as the last resort. */
    fun autostartIntents(ctx: Context): List<Intent> {
        fun c(pkg: String, cls: String) = Intent().setComponent(ComponentName(pkg, cls))
        val own = when (kind) {
            Kind.XIAOMI -> listOf(c("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"))
            Kind.COLOROS -> listOf(
                c("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
                c("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
                c("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
                c("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
                c("com.oplus.safecenter", "com.oplus.safecenter.startupapp.StartupAppListActivity"),
                c("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            )
            Kind.VIVO -> listOf(
                c("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
                c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
                c("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
            )
            // Honor after leaving Huawei: com.hihonor.* first, the Huawei names on older builds
            Kind.HONOR -> listOf(
                c("com.hihonor.systemmanager", "com.hihonor.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                c("com.hihonor.systemmanager", "com.hihonor.systemmanager.appcontrol.activity.StartupAppControlActivity"),
                c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            )
            Kind.TRANSSION -> listOf(c("com.transsion.phonemaster", "com.cyin.himgr.autostart.AutoStartActivity"))
            Kind.HUAWEI -> listOf(
                c("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
                c("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            )
            else -> emptyList()
        }
        return own + Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            android.net.Uri.fromParts("package", ctx.packageName, null))
    }

    /** Sharing phone's NFC tag: some skins route taps to a SIM wallet instead of apps. */
    fun tapHint(): String? = when (kind) {
        Kind.XIAOMI -> "On Xiaomi phones, set NFC → **Secure element position** to **HCE Wallet**, or taps can't reach AstraDrop."
        else -> null
    }

    /** For diagnostics. */
    fun describe() = kind.name.lowercase()
}
