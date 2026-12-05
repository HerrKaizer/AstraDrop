package dev.astradrop

import android.Manifest
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.app.Activity
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.IntentFilter
import android.graphics.BlendMode
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import dev.astradrop.engine.Engine
import dev.astradrop.engine.PairingService
import dev.astradrop.quickshare.QsEngine
import dev.astradrop.quickshare.QsFrames
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.nfc.NfcAdapter
import android.nfc.cardemulation.CardEmulation
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.provider.Settings
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import java.util.Locale
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsetsController
import android.view.animation.DecelerateInterpolator
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter

class MainActivity : Activity() {

    private val fontRegular: Typeface get() = Look.font(this, 400)
    private val fontMedium: Typeface get() = Look.font(this, 560)
    private val fontBold: Typeface get() = Look.font(this, 680)

    private enum class State { READY, OFF, NO_NET, NO_NFC, NFC_OFF }

    private lateinit var p: Look.Palette
    private lateinit var ui: Ui
    private lateinit var thumbs: Thumbs
    private var nfc: NfcAdapter? = null
    private var userStopped = false
    private var addrs: List<LocalAddr> = emptyList()
    private val listener: () -> Unit = { render() }

    private lateinit var iconWrap: FrameLayout
    private lateinit var iconBg: View
    private lateinit var pulse: View
    private lateinit var icon: ImageView
    private lateinit var heroTitle: TextView
    private lateinit var heroSub: TextView
    private lateinit var primaryBtn: TextView
    private lateinit var tapWay: WayTile
    private lateinit var scanWay: WayTile
    private lateinit var wifiTile: WayTile
    private lateinit var hotTile: WayTile
    private lateinit var sendTitle: TextView
    private lateinit var sendGrid: LinearLayout
    private lateinit var sendHint: TextView
    private lateinit var clearBtn: TextView
    private lateinit var recvTitle: TextView
    private lateinit var recvGrid: LinearLayout
    private lateinit var recvHint: TextView
    private var pulseAnim: AnimatorSet? = null
    private lateinit var scrollView: ScrollView
    /** Shown section (0 iPhone, 1 Android, 2 Settings), each one's scroll position, and a way to switch from code. */
    private var activeTab = 0
    private var showTab: (Int) -> Unit = {}
    private val qsEngine by lazy { QsEngine(this) { renderAndroidTab(); renderRecvGrid() } }
    private var qsHeroTitle: TextView? = null
    private var qsHeroSub: TextView? = null
    private var qsIconBg: View? = null
    private var qsIcon: ImageView? = null
    private var qsIconTint: Int = 0
    private var qsWifiTile: WayTile? = null
    private var qsBtTile: WayTile? = null
    private var qsPrimaryBtn: TextView? = null
    private var qsActionsBox: LinearLayout? = null
    private var qsToggleBtn: TextView? = null
    private var qsWifiBusy = false
    private var qsBtBusy = false
    private var qsUserStopped = false
    private var qsPermBtn: TextView? = null
    private var qsTransferBox: LinearLayout? = null
    private var qsPeersCardView: LinearLayout? = null
    private var qsPeersScrim: View? = null
    private var qsPeersBox: LinearLayout? = null
    private var qsPeersHint: TextView? = null
    private var qsOfferDialog: android.app.Dialog? = null
    private var qsAcceptBtn: TextView? = null
    private val qsAcceptTick = Runnable { updateQsAcceptPill() }
    private var qsOfferId: Long = 0L
    private var qsLastPeersKey: String = ""
    private var qsLastTransferKey: String = ""
    private var pendingQsPeer: QsEngine.QsPeer? = null
    private lateinit var autoBtn: TextView
    private lateinit var autoNote: TextView
    private lateinit var autoText: TextView
    /** Autopilot's three parts: the whole row (dimmed while Autopilot is off) and its On/Off pill. */
    private val autoParts = mutableListOf<Triple<String, View, TextView>>()
    private var fastRow: Pair<View, TextView>? = null
    private lateinit var netHint: TextView
    private lateinit var stopBtn: TextView
    private lateinit var transferBox: LinearLayout
    private lateinit var compressBtn: TextView
    private val compressArrow by lazy { ArrowDrawable() }
    private val removeArrow by lazy { ArrowDrawable() }
    private var compressProgressText = ""
    private var sendActions: android.view.ViewGroup? = null
    private var compressMenu: PopMenu? = null
    private lateinit var compressBox: LinearLayout
    private lateinit var compressStatus: TextView
    private lateinit var compressBar: android.widget.ProgressBar
    private lateinit var compressCancelBtn: TextView
    private var navPill: BottomNavPill? = null
    private var selectFloatingBar: FloatingGlassBar? = null
    private var selAllBtn: TextView? = null
    private var selCompressBtn: TextView? = null
    private var selRestoreBtn: TextView? = null
    private var selRemoveBtn: TextView? = null
    private var selCloseBtn: TextView? = null
    private var askDialog: android.app.Dialog? = null
    private var askingDeviceId: String? = null
    private class SelectableTile(val id: String, val view: SquareFrame, val checkView: TextView?)
    private val sendSelectableTiles = mutableListOf<SelectableTile>()
    private var sendGridKey = ""
    private val compressTick = object : Runnable {
        override fun run() {
            updateCompressBox()
            if (Compressor.batchBusy) main.postDelayed(this, 350)
        }
    }
    private var compressSelecting = false
    private val compressSelected = LinkedHashSet<String>()
    private var backSelectCb: android.window.OnBackInvokedCallback? = null
    private var forgetTrustedBtn: TextView? = null
    private var leavingInternally = false
    private lateinit var devBox: LinearLayout
    private var devKey = ""
    /** Paired iPhones (send without a tap), under the Tap/Scan tiles. */
    private lateinit var pushBox: LinearLayout
    private var pushKey: String? = null
    private var historyAllBtn: TextView? = null
    private var historyClearBtn: TextView? = null
    /** Devices already asked about in a dialog here (so each is asked once). */
    private val asked = HashSet<String>()
    private var wifiName: String? = null
    private var devNetKey = ""
    private lateinit var rootFrame: FrameLayout
    private lateinit var tapRipple: TapRipple
    private var iconTint = 0
    private var iconKick: AnimatorSet? = null
    private val tapListener: () -> Unit = { triggerTapEffect(); watchTapConnects() }

    // A tap with no page request after it: the other device read the link but can't reach this
    // phone, nearly always because it's on another network. Said once in a while, not on every tap.
    private var tapWatch: Runnable? = null
    private var lastNoConnectHint = 0L

    private fun watchTapConnects() {
        val tapAt = android.os.SystemClock.elapsedRealtime()
        tapWatch?.let { main.removeCallbacks(it) }
        tapWatch = Runnable {
            val now = android.os.SystemClock.elapsedRealtime()
            if (isFinishing || isDestroyed || !ShareState.uiVisible || ShareState.lastHitMs >= tapAt) return@Runnable
            if (now - lastNoConnectHint < 120_000L) return@Runnable
            lastNoConnectHint = now
            val onWifi = addrs.any { it.kind == "Wi-Fi" } && ShareState.host == addrs.firstOrNull { it.kind == "Wi-Fi" }?.ip
            val how = when {
                onWifi && wifiName != null -> t("Connect it to the Wi-Fi “%s”, or use this phone's hotspot.").format(wifiName)
                onWifi -> t("Connect it to the same Wi-Fi as this phone, or use this phone's hotspot.")
                else -> t("Let it join this phone's hotspot: tap Hotspot for a code it can scan.")
            }
            ui.dialog(t("Not connected yet?"),
                t("The other device read the link but hasn't opened the page. If it says it can't connect, it isn't on the same network as this phone.") + "\n\n" + how,
                positive = "Hotspot", negative = "OK", onPositive = { onHotspotTile() })
        }.also { main.postDelayed(it, 15_000L) }
    }

    /** NFC, Wi-Fi or Bluetooth switched anywhere: update status tiles and hero right away. */
    private val nfcReceiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION,
                android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    refreshNetworks()
                    qsEngine.refreshWifiState()
                    syncQuickShareRunning()
                }
            }
            render()
        }
    }
    private val autoListener: () -> Unit = { syncQuickShareRunning(); render(); renderAuto() }
    private val main = android.os.Handler(android.os.Looper.getMainLooper())
    // networks come and go (hotspot on, Wi-Fi joined): look again every few seconds while on screen
    private val netTick = object : Runnable {
        override fun run() {
            val before = addrs
            refreshNetworks()
            if (before != addrs) { ShareState.notifyChanged() }
            // the Wi-Fi's name comes from the engine (apps need location access for it)
            if (AutoNfc.engineUp) Thread {
                val n = AutoNfc.wifiName(this@MainActivity)
                if (n != wifiName) main.post { wifiName = n; renderNetworks() }
            }.start()
            val curKey = "${Visits.connected()}:${Devices.connected().joinToString { it.id }}:${Devices.pending().size}:${Visits.transfers().size}"
            if (curKey != devNetKey) render()
            syncQuickShareRunning()
            main.postDelayed(this, 3000)
        }
    }

    // ================================================================== lifecycle

    /**
     * Deletes everything TapDrop keeps in its cache (converted DNGs, compressed
     * copies, in-memory thumbnails and previews). Only call when nothing is shared.
     */
    private fun clearCache() {
        ThumbStore.clear()
        Previews.clear()
        thumbs.clear()
        Thread { cacheDir.listFiles()?.forEach { if (it.name != "uploads" || !ShareState.running) it.deleteRecursively() } }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        I18n.refresh(this)
        setTheme(if (Look.isDark(this)) android.R.style.Theme_DeviceDefault_NoActionBar else android.R.style.Theme_DeviceDefault_Light_NoActionBar)
        super.onCreate(savedInstanceState)
        Look.lockPhonePortrait(this)
        Lite.load(this)
        if (savedInstanceState != null) {
            userStopped = savedInstanceState.getBoolean("userStopped", false)
            qsUserStopped = savedInstanceState.getBoolean("qsUserStopped", false)
            savedInstanceState.getStringArrayList("asked")?.let { asked.addAll(it) }
        } else {
            // a fresh open: sharing starts right away; Quick Share stays off until the person starts it
            userStopped = false
            qsUserStopped = true
        }
        ui = Ui(this)
        Compressor.allowPng = PngCompressPref.on(this)
        // a fresh start shares nothing yet, so anything cached is left over from last time
        if (ShareState.items.isEmpty()) Thread { cacheDir.listFiles()?.forEach { if (it.name != "uploads" || !ShareState.running) it.deleteRecursively() } }.start()
        p = ui.p
        thumbs = Thumbs(this)
        nfc = NfcAdapter.getDefaultAdapter(this)
        tapRipple = TapRipple(this)
        actionBar?.hide()
        styleSystemBars()
        rootFrame = buildUi()
        setContentView(rootFrame)
        // first run: the tour first, the notification permission once it's done (see onResume)
        if (savedInstanceState == null && !TourActivity.seen(this)) startActivity(Intent(this, TourActivity::class.java))
        handleShareIntent(intent)
        if (ShareState.items.isEmpty() && ShareState.texts.isEmpty()) {
            ShareState.loadQueue(this) { if (!userStopped) startServer(); render() }
        }
        AutoNfc.addListener(autoListener)
        PairingService.addListener(autoListener)
        // share-sheet targets (labels follow the app language, so refresh them each start)
        Thread({ DirectShare.publish(this) }, "direct-share").start()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("userStopped", userStopped)
        outState.putBoolean("qsUserStopped", qsUserStopped)
        outState.putStringArrayList("asked", ArrayList(asked))
    }

    override fun onDestroy() {
        main.removeCallbacks(compressTick)
        compressMenu?.dismissNow()
        compressMenu = null
        backSelectCb?.let {
            runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
            backSelectCb = null
        }
        iconKick?.cancel()
        tapRipple.release(rootFrame)
        qsOfferDialog?.dismiss()
        qsOfferDialog = null
        qsEngine.stop()
        AutoNfc.removeListener(autoListener)
        PairingService.removeListener(autoListener)
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShareIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        leavingInternally = false
        ShareState.uiVisible = true
        KnockService.sync(this)
        ShareState.addListener(listener)
        ShareState.addTapListener(tapListener)
        refreshNetworks()
        syncIphoneTabServices()
        val stateFilter = IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED).apply {
            addAction(android.net.wifi.WifiManager.WIFI_STATE_CHANGED_ACTION)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        registerReceiver(nfcReceiver, stateFilter, RECEIVER_EXPORTED)
        render()
        renderAuto()
        syncQuickShareRunning()
        renderAndroidTab()
        syncKeepScreenOn()
        AutoNfc.ensureEngine(this)
        askNotifications()
        // the update notification was tapped, else the twice-daily check (returns at once until due)
        if (intent?.getBooleanExtra(Updates.EXTRA_SHOW, false) == true) {
            intent.removeExtra(Updates.EXTRA_SHOW)
            val now = intent.getBooleanExtra(Updates.EXTRA_INSTALL, false)
            intent.removeExtra(Updates.EXTRA_INSTALL)
            Updates.available(this)?.let { if (now && it.apkUrl != null) downloadUpdate(it) else showUpdate(it) }
        } else { maybeWhatsNew(); checkUpdates(manual = false) }
        Visits.touch()
        main.postDelayed(netTick, 3000)
        if (Compressor.batchBusy) main.post(compressTick)
    }

    override fun onPause() {
        main.removeCallbacks(compressTick)
        compressMenu?.dismissNow()
        compressMenu = null
        ShareState.uiVisible = false
        Visits.touch()
        main.removeCallbacks(netTick)
        try { unregisterReceiver(nfcReceiver) } catch (_: Exception) {}
        setPreferredTag(false)
        ShareState.removeTapListener(tapListener)
        ShareState.removeListener(listener)
        tapRipple.cancel(rootFrame)
        setPulse(false)
        super.onPause()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations && !leavingInternally) {
            if (!qsEngine.hasActiveTransfer()) {
                qsOfferDialog?.dismiss()
                qsOfferDialog = null
                qsOfferId = 0L
            }
            qsEngine.stopDiscoveryKeepTransfer()
            if (AutoNfc.enabled(this)) AutoNfc.nfcOffOnExit(this)
            AutoNfc.btOffOnExit(this) { qsEngine.hasActiveTransfer() }
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_QS_PERMS) {
            syncQuickShareRunning()
            renderAndroidTab()
        }
    }

    @Deprecated("framework activity launch")
    override fun startActivityForResult(intent: Intent, requestCode: Int, options: Bundle?) {
        leavingInternally = true
        super.startActivityForResult(intent, requestCode, options)
    }

    /** Notifications keep sharing running in the background; asked once, after the tour. */
    private fun askNotifications() {
        if (Build.VERSION.SDK_INT < 33 || !TourActivity.seen(this)) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        val pr = getSharedPreferences("astradrop", MODE_PRIVATE)
        if (pr.getBoolean("notif_asked", false)) return
        pr.edit().putBoolean("notif_asked", true).apply()
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 10)
    }

    /** While TapDrop is on screen, our tag wins over other apps that emulate the same AID (e.g. Bada). */
    private fun setPreferredTag(on: Boolean) {
        val adapter = nfc ?: return
        try {
            val ce = CardEmulation.getInstance(adapter)
            if (on) ce.setPreferredService(this, ComponentName(this, NdefHceService::class.java))
            else ce.unsetPreferredService(this)
        } catch (_: Exception) {
        }
    }

    // ================================================================== incoming files

    private fun handleShareIntent(intent: Intent?) {
        intent ?: return
        when (intent.action) {
            // reopened from recents after Android killed AstraDrop: the old intent comes back, not a new tap
            ACTION_QUICK, ACTION_WAKE -> {
                val replay = intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0
                val wake = intent.action == ACTION_WAKE
                intent.action = Intent.ACTION_MAIN
                if (replay) return
                // a paired device asked: it's already on this network, so no hotspot (or its code)
                if (wake) { showTab(0); userStopped = false; startServer() } else quickStart()
                return
            }
        }
        // a Direct Share target picked in the share sheet, or the same shortcut from the launcher
        val target = DirectShare.parse(intent.getStringExtra(Intent.EXTRA_SHORTCUT_ID) ?: intent.getStringExtra(DirectShare.EXTRA_TARGET))
        intent.removeExtra(Intent.EXTRA_SHORTCUT_ID)
        intent.removeExtra(DirectShare.EXTRA_TARGET)
        if (target != null && intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) {
            openDirectTarget(target)
            return
        }
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> streamExtra(intent)?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> uris += streamListExtra(intent)
            else -> return
        }
        intent.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { if (it !in uris) uris += it } }
        if (target != null && target !is DirectShare.Target.Push) openDirectTarget(target)
        // text or a link shared from another app (no file with it)
        var sharedText: String? = null
        if (uris.isEmpty() && intent.action == Intent.ACTION_SEND) {
            sharedText = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
            sharedText?.let { addText(it) }
        } else {
            addUris(uris, persist = false)
        }
        intent.action = Intent.ACTION_MAIN
        // a paired iPhone: its page shows everything that is shared, so this goes out once added
        if (target is DirectShare.Target.Push) openDirectTarget(target)
        if (target is DirectShare.Target.Peer) {
            // only what was just shared goes to that device, not older files still in the list
            val st = sharedText?.trim()?.take(ShareState.MAX_TEXT)
            directPending = DirectPending(target.name,
                ShareState.items.filter { it.uri in uris || it.orig in uris }.map { it.id }.toSet(),
                ShareState.texts.filter { it.text == st }.map { it.id }.toSet())
            main.removeCallbacks(directTimeout)
            main.postDelayed(directTimeout, 25_000)
            tryDirectSend()
        }
    }

    private class DirectPending(val name: String, val items: Set<String>, val texts: Set<String>)
    private var directPending: DirectPending? = null
    private val directTimeout = Runnable {
        val d = directPending ?: return@Runnable
        directPending = null
        if (!isFinishing && !isDestroyed) toast(t("%s isn't nearby. Tap it when it shows up.").format(d.name))
    }

    /** Opens the tab for a Direct Share target and gets it going (sharing for the web, discovery for Quick Share). */
    private fun openDirectTarget(target: DirectShare.Target) {
        when (target) {
            DirectShare.Target.Web -> {
                DirectShare.usedWeb(this)
                quickStart()
            }
            is DirectShare.Target.Push -> {
                val peer = PushPeers.byId(this, target.id)
                if (peer != null) sendPush(peer) else quickStart()
            }
            is DirectShare.Target.Peer -> {
                showTab(1)
                if (qsUserStopped) toggleQuickShare() else syncQuickShareRunning()
            }
        }
    }

    /**
     * Wakes a paired iPhone: sharing starts if it isn't on, then the iPhone gets a notification
     * that opens this phone's page with a fresh one-time link.
     */
    private fun sendPush(peer: PushPeers.Peer) {
        if (peer.broken) {
            ui.dialog(t("Reconnect %s").format(peer.name), t("iOS stopped this iPhone's notifications. Open AstraDrop's page on it once (tap the phones or scan the code) and tap Reconnect there, or tap Reconnect in AstraDrop on its Home Screen."),
                positive = "OK")
            return
        }
        if (ShareState.items.isEmpty() && ShareState.texts.isEmpty()) {
            toast(t("Add files first, then tap %s.").format(peer.name))
            return
        }
        DirectShare.usedPush(this, peer.id)
        showTab(0)
        if (!ShareState.running) { userStopped = false; startServer() }
        toast(t("Sending to %s…").format(peer.name))
        val app = applicationContext
        val files = ShareState.items.size
        Thread {
            val until = android.os.SystemClock.elapsedRealtime() + 10_000
            while (!ShareState.pushReady() && android.os.SystemClock.elapsedRealtime() < until) android.os.SystemClock.sleep(200)
            val url = ShareState.pushUrl(peer)
            // an iPhone says when it showed it (Apple takes notifications for an iPhone that removed or
            // deleted the app, or is somewhere else); a computer's browser can't, but its push service refuses those
            val nonce = if (peer.pc || url?.startsWith("https://") != true) "" else LinkCode.new().take(16)
            val r = if (url == null) null else PushPeers.notify(app, peer, url, files, nonce)
            val heard = r == WebPush.Result.OK && (nonce.isEmpty() || PushPeers.awaitAck(nonce, 9_000))
            main.post {
                if (isFinishing || isDestroyed) return@post
                toast(when (r) {
                    null -> t("Connect to a network")
                    WebPush.Result.OK -> if (heard) t("%s got a notification").format(peer.name)
                        else t("Sent to %s, but it didn't answer. It may be on another network, or no longer paired.").format(peer.name)
                    WebPush.Result.GONE -> t("%s needs to reconnect. Tap its tile to see how.").format(peer.name)
                    WebPush.Result.FAILED -> t("Couldn't reach %s. Both phones need internet.").format(peer.name)
                })
            }
        }.start()
    }

    /** Paired iPhones as pills under Tap/Scan; rebuilt only when the list changes. */
    private fun renderPushPeers() {
        val peers = PushPeers.all(this)
        val key = peers.joinToString { it.id + ":" + it.name + ":" + it.broken + ":" + it.kind + ":" + it.laptop }
        if (key == pushKey) return
        pushKey = key
        pushBox.removeAllViews()
        pushBox.visibility = if (peers.isEmpty()) View.GONE else View.VISIBLE
        if (peers.isEmpty()) return
        // one wide tile per paired iPhone, in the same glass as Tap and Scan above
        for ((i, peer) in peers.withIndex()) {
            val tile = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(14.dp, 12.dp, 14.dp, 12.dp)
                background = ui.glass(18.dp, level = 1, stroke = p.btnStroke)
                foreground = ripple(null, 18.dp)
                contentDescription = t("Send to %s without a tap").format(peer.name)
                addView(GlyphView(peerGlyph(peer)).apply { color = p.link }, LinearLayout.LayoutParams(26.dp, 26.dp))
                addView(LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(label(peer.name, 15.5f, p.fg, bold = true).apply { maxLines = 1; ellipsize = android.text.TextUtils.TruncateAt.END })
                    addView((if (peer.broken) label("Reconnect needed", 12.5f, p.warn) else label("Send without a tap", 12.5f, p.sub)).apply { setPadding(0, 1.dp, 0, 0) })
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = 12.dp })
                setOnClickListener { sendPush(peer) }
                setOnLongClickListener { pushPeerMenu(peer); true }
            }
            pushBox.addView(tile, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (i > 0) topMargin = 10.dp })
        }
    }

    /** Long-press on a paired iPhone: rename it (only here, the iPhone keeps its own name) or forget it. */
    private fun pushPeerMenu(peer: PushPeers.Peer) {
        var menu: android.app.Dialog? = null
        // a computer's browser can't always tell: the person picks laptop or not
        val kindPill = if (!isComputer(peer)) null else smallPill(if (peer.laptop) "Show as computer" else "Show as laptop") {
            PushPeers.setLaptop(this, peer.id, !peer.laptop)
            menu?.dismiss()
            render()
        }
        menu = ui.dialog(peer.name, t("Send without a tap"), content = kindPill, positive = "Rename", negative = "Forget",
            onPositive = {
                val box = field(peer.name).apply { setText(peer.name); selectAll() }
                ui.dialog(t("Rename"), null, content = box, positive = "Save", negative = "Cancel",
                    onPositive = { PushPeers.rename(this, peer.id, box.text.toString()); render() })
            },
            onNegative = {
                ui.dialog(t("Forget %s?").format(peer.name), t("It stops getting notifications from this phone. To pair again, open the page on it and tap Set up."),
                    positive = "Forget", negative = "Cancel", onPositive = { PushPeers.remove(this, peer.id); render() })
            })
    }

    /** Sends a Direct Share pick once its device has been found (called whenever the Android tab updates). */
    private fun tryDirectSend() {
        val d = directPending ?: return
        if (qsUserStopped || !qsEngine.active || qsEngine.hasActiveTransfer()) return
        val peer = qsEngine.peers.firstOrNull { it.name.equals(d.name, ignoreCase = true) } ?: return
        directPending = null
        main.removeCallbacks(directTimeout)
        val items = ShareState.items.filter { it.id in d.items }
        val texts = ShareState.texts.filter { it.id in d.texts }
        if (items.isNotEmpty() || texts.isNotEmpty()) qsEngine.sendTo(peer, items, texts)
    }

    @Suppress("DEPRECATION")
    private fun streamExtra(i: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun streamListExtra(i: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else i.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)) ?: emptyList()

    private fun addUris(uris: List<Uri>, persist: Boolean, relPaths: Map<Uri, String> = emptyMap()) {
        var added = 0
        for (u in uris) {
            if (persist) {
                try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            }
            if (ShareState.add(contentResolver, u, relPaths[u].orEmpty())) {
                added++
                ShareState.items.lastOrNull()?.let {
                    ThumbStore.prefetch(this, it.uri, it.mime)
                    RawConverter.start(this, it)
                }
            }
        }
        if (added > 0) {
            ShareState.saveQueue(this)
            if (activeTab == 0) {
                userStopped = false
                startServer()
            }
            val target = pendingQsPeer
            if (target != null && activeTab == 1 && !qsUserStopped && qsEngine.active && !qsEngine.hasActiveTransfer()) {
                pendingQsPeer = null
                qsEngine.sendTo(target, ShareState.items.toList(), ShareState.texts.toList())
            }
        }
        render()
    }

    private fun addText(text: String) {
        if (ShareState.addText(text)) {
            ShareState.saveQueue(this)
            if (activeTab == 0) {
                userStopped = false
                startServer()
            }
            val target = pendingQsPeer
            if (target != null && activeTab == 1 && !qsUserStopped && qsEngine.active && !qsEngine.hasActiveTransfer()) {
                pendingQsPeer = null
                qsEngine.sendTo(target, ShareState.items.toList(), ShareState.texts.toList())
            }
        } else {
            pendingQsPeer = null
        }
        render()
    }

    /** The Text tile: type or paste something for the iPhone (starts with what's on the clipboard). */
    private fun askText() {
        val clip = try {
            getSystemService(ClipboardManager::class.java).primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
        } catch (_: Exception) { null }
        val box = android.widget.EditText(this).apply {
            setText(clip ?: "")
            hint = t("Text or a link")
            textSize = 16f
            setTextColor(p.fg)
            setHintTextColor(p.sub)
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            setPadding(14.dp, 12.dp, 14.dp, 12.dp)
            background = ui.fieldGlass(14)
            selectAll()
        }
        ui.dialog(t("Send text"), t("It shows up on the other device's page with a Copy button."), content = box,
            positive = "Send", negative = "Cancel",
            onPositive = { addText(box.text.toString()) },
            onNegative = { pendingQsPeer = null },
        ).setOnCancelListener { pendingQsPeer = null }
    }

    @Deprecated("framework Activity result API")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK || data == null) {
            if (requestCode == REQ_MEDIA || requestCode == REQ_FILES || requestCode == REQ_FOLDER) pendingQsPeer = null
            return
        }
        if (requestCode == REQ_FOLDER) {
            val tree = data.data ?: run { pendingQsPeer = null; return }
            try { contentResolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}
            toast("Scanning folder…")
            Thread {
                val collected = collectFolder(tree)
                main.post {
                    if (collected.isEmpty()) {
                        pendingQsPeer = null
                        toast("No files found in folder")
                    } else {
                        addUris(collected.map { it.first }, persist = false, relPaths = collected.toMap())
                    }
                }
            }.start()
            return
        }
        val uris = mutableListOf<Uri>()
        data.clipData?.let { c -> for (i in 0 until c.itemCount) c.getItemAt(i).uri?.let { uris += it } }
        data.data?.let { if (it !in uris) uris += it }
        if (uris.isEmpty()) pendingQsPeer = null
        addUris(uris, persist = requestCode == REQ_FILES)
    }

    private fun collectFolder(treeUri: Uri): List<Pair<Uri, String>> {
        val out = ArrayList<Pair<Uri, String>>()
        val rootDocId = android.provider.DocumentsContract.getTreeDocumentId(treeUri)
        val rootName = runCatching {
            contentResolver.query(
                android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, rootDocId),
                arrayOf(android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME),
                null, null, null,
            )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        }.getOrNull().orEmpty()
        fun walk(docId: String, prefix: String) {
            if (out.size >= 500) return
            val children = android.provider.DocumentsContract.buildChildDocumentsUriUsingTree(treeUri, docId)
            contentResolver.query(
                children,
                arrayOf(
                    android.provider.DocumentsContract.Document.COLUMN_DOCUMENT_ID,
                    android.provider.DocumentsContract.Document.COLUMN_DISPLAY_NAME,
                    android.provider.DocumentsContract.Document.COLUMN_MIME_TYPE,
                ),
                null, null, null,
            )?.use { c ->
                while (c.moveToNext() && out.size < 500) {
                    val id = c.getString(0) ?: continue
                    val name = c.getString(1) ?: "file"
                    val mime = c.getString(2) ?: ""
                    val path = if (prefix.isEmpty()) name else "$prefix/$name"
                    if (mime == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                        walk(id, path)
                    } else {
                        out += android.provider.DocumentsContract.buildDocumentUriUsingTree(treeUri, id) to path
                    }
                }
            }
        }
        runCatching { walk(rootDocId, rootName) }
        return out
    }

    private fun pickMedia() {
        val i = if (Build.VERSION.SDK_INT >= 33) {
            Intent(MediaStore.ACTION_PICK_IMAGES).putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, MediaStore.getPickImagesMaxLimit())
        } else {
            Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
                .putExtra(Intent.EXTRA_MIME_TYPES, arrayOf("image/*", "video/*"))
                .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addCategory(Intent.CATEGORY_OPENABLE)
        }
        startActivityForResult(i, REQ_MEDIA)
    }

    private fun pickFiles() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*")
            .putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true).addCategory(Intent.CATEGORY_OPENABLE)
        startActivityForResult(i, REQ_FILES)
    }

    private fun pickFolder() {
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQ_FOLDER)
    }

    // ================================================================== server control

    private fun startServer() {
        val i = Intent(this, ServerService::class.java)
        val items = ShareState.items.toList()
        if (items.isNotEmpty()) {
            val clip = ClipData.newRawUri("files", items[0].uri)
            items.drop(1).forEach { clip.addItem(ClipData.Item(it.uri)) }
            i.clipData = clip
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            startForegroundService(i)
        } catch (e: Exception) {
            Toast.makeText(this, t("Couldn't start sharing") + (e.message?.let { ": $it" } ?: ""), Toast.LENGTH_SHORT).show()
        }
    }

    private fun stopServer() {
        userStopped = true
        stopService(Intent(this, ServerService::class.java))
    }

    private fun refreshNetworks() {
        addrs = ShareState.localAddresses()
        val current = ShareState.host
        if (current == null || addrs.none { it.ip == current }) ShareState.host = addrs.firstOrNull()?.ip
    }

    private fun state(): State {
        val a = nfc
        return when {
            !ShareState.running -> State.OFF
            ShareState.host == null -> State.NO_NET
            a == null -> State.NO_NFC
            !a.isEnabled -> State.NFC_OFF
            else -> State.READY
        }
    }

    // ================================================================== rendering

    private fun t(s: String) = I18n.t(s)

    private fun render() {
        heroOffscreen = heroCard?.let { h ->
            val at = IntArray(2).also { h.getLocationInWindow(it) }
            at[1] + h.height <= 0 || h.height == 0
        } ?: false
        applySmooth()
        val s = state()
        val tint = when (s) {
            State.READY, State.NFC_OFF, State.NO_NFC -> p.link
            State.OFF -> p.sub
            State.NO_NET -> p.warn
        }
        val autoOn = AutoNfc.switchingOn
        val effectiveReady = s == State.READY || (s == State.NFC_OFF && autoOn)
        val visit = Visits.connected() && ShareState.running
        val conn = if (visit) Devices.connected() else emptyList()
        devNetKey = "$visit:${conn.joinToString { it.id }}:${Devices.pending().size}:${Visits.transfers().size}"
        heroTitle.text = when {
            conn.size > 1 -> I18n.plural(conn.size, "%d device connected", "%d devices connected")
            visit -> t("%s connected").format(Devices.connectedLabel())
            effectiveReady -> t("Ready")
            s == State.NFC_OFF || s == State.NO_NFC -> t("Ready to scan")
            s == State.NO_NET -> t("Connect to a network")
            else -> t("Sharing is paused")
        }
        heroSub.text = when {
            conn.size > 1 -> t("The page is open on several devices. Files you add here show up there by themselves.")
            visit -> t("The page is open on %s. Files you add here show up there by themselves.").format(Devices.connectedLabel())
            effectiveReady -> t("Hold the other phone to the back of this phone, or let it scan the code.")
            s == State.NFC_OFF -> t("The other device can scan the code. To tap instead, turn on NFC.")
            s == State.NO_NFC -> t("This phone has no NFC, so the other device scans the code.")
            s == State.NO_NET -> t("Both devices need to be on the same Wi-Fi, or on this phone's hotspot (below).")
            else -> t("The other device can't open your page until sharing starts again.")
        }
        // own glass disc: gold with the same rim and glow as the filled buttons when ready,
        // otherwise clear glass tinted by the state. Rebuilt only when that changes (new glass = shader compile)
        val ready = effectiveReady || s == State.NFC_OFF || s == State.NO_NFC
        icon.imageTintList = ColorStateList.valueOf(if (ready) p.onAccent else tint)
        val discKey = if (ready) 1 else tint
        if (iconTint != discKey) {
            iconTint = discKey
            iconBg.background = if (ready) accentGradient(32.dp) else glass(32.dp, alpha(tint, if (isDark()) 0.16f else 0.12f))
            iconBg.elevation = if (ready && p.halo != 0) 0f else if (isDark()) 4.dp.toFloat() else 5.dp.toFloat()
        }
        pulse.background = oval(alpha(tint, 0.35f))
        setPulse(s == State.READY && !visit)

        primaryBtn.visibility = if (s == State.OFF) View.VISIBLE else View.GONE
        stopBtn.visibility = if (ShareState.running) View.VISIBLE else View.GONE
        renderTransfers()
        renderDevices()
        renderPushPeers()
        askPending()

        // the two ways to connect: always shown, greyed when they can't work right now
        val net = s != State.NO_NET && s != State.OFF
        val engine = AutoNfc.nfcAuto(this)
        tapWay.set(
            when {
                nfc == null -> t("Not on this phone")
                autoOn -> if (engine) t("NFC on · Tap to turn off") else t("NFC on · Hold phones together")
                s == State.NFC_OFF -> t("NFC off · Tap to turn on")
                engine -> t("NFC on · Tap to turn off")
                else -> t("NFC on · Hold phones together")
            },
            active = net && (nfc?.isEnabled == true || autoOn), warn = s == State.NFC_OFF && !autoOn, dim = nfc == null || (nfc?.isEnabled != true && !autoOn),
        )
        scanWay.set(t("QR code of the link"), active = net, warn = false, dim = !net)

        renderNetworks()
        renderSendGrid()
        renderRecvGrid()
        renderAndroidTab()
        settingRefresh.forEach { it() }
        syncKeepScreenOn()
    }

    private fun hasWebActivity(): Boolean =
        Visits.transfers().isNotEmpty() || Devices.connected().isNotEmpty() || Devices.pending().isNotEmpty()

    private fun syncKeepScreenOn() {
        val keep = qsEngine.hasActiveTransfer() || Visits.transfers().isNotEmpty() || Compressor.batchBusy
        if (keep) window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Sharing runs while the person has it on, whichever tab is showing: switching tabs changes nothing. */
    private fun syncIphoneTabServices() {
        if (!userStopped) startServer()
        setPreferredTag(ShareState.uiVisible)
        if (ShareState.uiVisible && !userStopped && ShareState.running && AutoNfc.enabled(this)) {
            AutoNfc.set(this, true)
        }
    }

    /** Auto-Bluetooth asked for since Quick Share was started (its answer calls back into sync). */
    private var qsBtAsked = false

    /** Quick Share runs while the person has it on, whichever tab is showing. */
    private fun syncQuickShareRunning() {
        if (!qsUserStopped) {
            qsEngine.refreshWifiState()
            if (qsEngine.hasWifiPermission()) {
                qsEngine.start()
                qsEngine.ensureBleStarted()
            }
            if (AutoNfc.btAuto(this) && !qsBtAsked) {
                qsBtAsked = true
                AutoNfc.qsBt(this, true)
            }
        } else {
            qsBtAsked = false
            qsOfferDialog?.dismiss()
            qsOfferDialog = null
            qsOfferId = 0L
            // this runs every few seconds: only stop what is still going
            if (qsEngine.active || qsEngine.hasActiveTransfer()) qsEngine.stop()
            AutoNfc.qsBt(this, false)
        }
    }

    /** Quick Share offers are taken without asking for 10 minutes (for a batch from your own laptop), or not. */
    private fun toggleQsAcceptAll() {
        qsEngine.acceptAllUntil = if (qsEngine.acceptAllLeftMs() > 0) 0L else android.os.SystemClock.elapsedRealtime() + 10 * 60_000L
        updateQsAcceptPill()
    }

    private fun updateQsAcceptPill() {
        val btn = qsAcceptBtn ?: return
        btn.removeCallbacks(qsAcceptTick)
        val left = qsEngine.acceptAllLeftMs()
        if (left > 0) {
            val s = (left + 999) / 1000
            btn.text = t("Stop accepting · %s").format("%d:%02d".format(s / 60, s % 60))
            btn.setTextColor(p.warn)
            btn.postDelayed(qsAcceptTick, 1000L)
        } else {
            btn.text = t("Accept all for 10 min")
            btn.setTextColor(p.link)
        }
    }

    private fun toggleQuickShare() {
        qsUserStopped = !qsUserStopped
        if (qsUserStopped) {
            qsOfferDialog?.dismiss()
            qsOfferDialog = null
            qsOfferId = 0L
            qsEngine.stop()
            AutoNfc.qsBt(this, false)
        } else {
            syncQuickShareRunning()
        }
        renderAndroidTab()
        animateQsSwap(qsUserStopped)
    }

    /**
     * Start/Stop Quick Share: the hero glides like the iPhone card (its layout transitions slide
     * Wi-Fi / Bluetooth up and down as the Start button comes and goes); "Nearby devices" dims
     * (veil fades in) or brightens (veil fades out) alongside.
     */
    private fun animateQsSwap(stopped: Boolean) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
        qsPeersCardView?.let { pc ->
            val to = if (stopped) 0.28f else 1f
            val from = if (stopped) 1f else 0.28f
            for (i in 0 until pc.childCount) pc.getChildAt(i).apply {
                animate().cancel(); alpha = from
                animate().alpha(to).setStartDelay(0L).setDuration(320L).setInterpolator(ease).start()
            }
        }
        qsPeersScrim?.apply {
            animate().cancel()
            visibility = View.VISIBLE
            alpha = if (stopped) 0f else 1f
            animate().alpha(if (stopped) 1f else 0f).setStartDelay(0L).setDuration(320L).setInterpolator(ease)
                .withEndAction { if (!qsUserStopped) visibility = View.GONE; alpha = 1f }.start()
        }
    }

    private fun onQsWifiTile() {
        if (!qsEngine.hasWifiPermission()) {
            requestPermissions(qsEngine.requiredPermissions(), REQ_QS_PERMS)
            return
        }
        if (AutoNfc.enabled(this) && AutoNfc.setUp(this)) {
            if (qsWifiBusy) return
            val targetOn = !qsEngine.isWifiEnabled()
            qsWifiBusy = true
            renderAndroidTab()
            AutoNfc.wifiNow(this, targetOn) {
                qsWifiBusy = false
                refreshNetworks()
                qsEngine.refreshWifiState()
                syncQuickShareRunning()
                render()
                main.postDelayed({
                    if (!isFinishing && !isDestroyed) {
                        refreshNetworks()
                        qsEngine.refreshWifiState()
                        syncQuickShareRunning()
                        render()
                    }
                }, 1500L)
            }
            return
        }
        runCatching { startActivity(Intent(Settings.Panel.ACTION_INTERNET_CONNECTIVITY)) }
            .onFailure { Nav.wifi(this) }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private fun onQsBluetoothTile() {
        if (!qsEngine.hasBlePermission()) {
            requestPermissions(qsEngine.requiredPermissions(), REQ_QS_PERMS)
            return
        }
        if (AutoNfc.enabled(this) && AutoNfc.setUp(this)) {
            if (qsBtBusy) return
            val targetOn = !qsEngine.isBluetoothEnabled()
            qsBtBusy = true
            renderAndroidTab()
            AutoNfc.btNow(this, targetOn) {
                qsBtBusy = false
                if (targetOn) {
                    main.postDelayed({
                        if (!isFinishing && !isDestroyed) {
                            qsEngine.ensureBleStarted()
                            renderAndroidTab()
                        }
                    }, 900L)
                }
                renderAndroidTab()
            }
            return
        }
        if (!qsEngine.isBluetoothEnabled()) {
            val enabledIntent = Intent(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_ENABLE)
            if (runCatching { startActivity(enabledIntent) }.isSuccess) return
        }
        runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
    }

    private fun renderAndroidTab() {
        tryDirectSend()
        val hTitle = qsHeroTitle ?: return
        val hSub = qsHeroSub ?: return
        val permBtn = qsPermBtn ?: return
        val tBox = qsTransferBox ?: return
        val pBox = qsPeersBox ?: return
        val pHint = qsPeersHint ?: return

        val hasWifiPerm = qsEngine.hasWifiPermission()
        val hasBlePerm = qsEngine.hasBlePermission()
        val hasAllPerms = qsEngine.hasAllPermissions()
        val btOn = qsEngine.isBluetoothEnabled()
        val ap = AutoNfc.enabled(this) && AutoNfc.setUp(this)
        val showStart = qsUserStopped && hasWifiPerm
        qsPrimaryBtn?.visibility = if (showStart) View.VISIBLE else View.GONE
        permBtn.visibility = if (!hasAllPerms && !showStart) View.VISIBLE else View.GONE
        permBtn.text = if (!hasWifiPerm) t("Allow Nearby & Bluetooth") else t("Allow Bluetooth")
        qsActionsBox?.visibility = if (!qsUserStopped) View.VISIBLE else View.GONE

        val netKind = qsEngine.networkKind()
        hTitle.text = when {
            qsUserStopped -> t("Quick Share is paused")
            !hasWifiPerm -> t("Permission needed")
            !qsEngine.wifiReady -> t("Connect to Wi-Fi")
            else -> t("Quick Share")
        }
        hSub.text = when {
            qsUserStopped -> t("Other devices can't see this phone until Quick Share starts again.")
            !hasWifiPerm -> t("Allow Nearby Wi-Fi & Bluetooth so this phone can discover and receive from Quick Share devices.")
            !qsEngine.wifiReady -> t("Connect both phones to the same Wi-Fi network to send and receive files.")
            qsEngine.active -> when (netKind) {
                QsEngine.NetworkKind.HOTSPOT -> t("Visible as %s · Hotspot").format(qsEngine.localDeviceName)
                else -> t("Visible as %s · Wi-Fi").format(qsEngine.localDeviceName)
            }
            else -> t("Ready when open on this tab.")
        }

        val ready = !qsUserStopped && hasWifiPerm && qsEngine.wifiReady && qsEngine.active
        val tint = when {
            qsUserStopped -> p.sub
            !hasWifiPerm || !qsEngine.wifiReady -> p.warn
            else -> p.link
        }
        qsIcon?.imageTintList = ColorStateList.valueOf(if (ready) p.onAccent else tint)
        val discKey = if (ready) 1 else tint
        if (qsIconTint != discKey) {
            qsIconTint = discKey
            qsIconBg?.apply {
                background = if (ready) accentGradient(32.dp) else glass(32.dp, alpha(tint, if (isDark()) 0.16f else 0.12f))
                elevation = if (ready && p.halo != 0) 0f else if (isDark()) 4.dp.toFloat() else 5.dp.toFloat()
            }
        }

        val wifi = addrs.firstOrNull { it.kind == "Wi-Fi" }
        val hot = addrs.firstOrNull { it.kind == "Hotspot" }
        val wifiOn = qsEngine.isWifiEnabled() || wifi != null
        val hotReady = wifi == null && hot != null
        qsWifiTile?.set(
            when {
                !hasWifiPerm -> t("Permission needed")
                qsWifiBusy -> t("Switching…")
                wifi != null -> (wifiName ?: t("Connected")) + if (ap) " · " + t("Tap to turn off") else ""
                hotReady -> t("Hotspot active")
                wifiOn -> t("Not connected") + if (ap) " · " + t("Tap to turn off") else " · " + t("Tap to join")
                else -> t("Off · Tap to turn on")
            },
            active = hasWifiPerm && !qsWifiBusy && (wifiOn || hotReady),
            warn = !hasWifiPerm || (!qsWifiBusy && !wifiOn && !hotReady),
            dim = !hasWifiPerm || (!qsWifiBusy && !wifiOn && !hotReady),
        )
        qsBtTile?.set(
            when {
                !hasBlePerm -> t("Permission needed")
                qsBtBusy -> t("Switching…")
                btOn -> if (ap) t("On · Tap to turn off") else t("On · Fast discovery")
                else -> t("Off · Tap to turn on")
            },
            active = hasBlePerm && !qsBtBusy && btOn,
            warn = !hasBlePerm || (!qsBtBusy && !btOn),
            dim = !hasBlePerm || (!qsBtBusy && !btOn),
        )
        qsToggleBtn?.text = t("Stop Quick Share")
        updateQsAcceptPill()
        qsPeersCardView?.let { pc ->
            val childAlpha = if (qsUserStopped) 0.28f else 1f
            for (i in 0 until pc.childCount) pc.getChildAt(i).alpha = childAlpha
        }
        qsPeersScrim?.visibility = if (qsUserStopped) View.VISIBLE else View.GONE
        pHint.text = when {
            qsUserStopped -> t("Quick Share is paused. Tap Start Quick Share above to discover nearby devices.")
            netKind == QsEngine.NetworkKind.HOTSPOT -> t("Looking for Android & Windows Quick Share devices on your hotspot. Make sure Quick Share is open or visible to Everyone on the other device.")
            else -> t("Looking for Android & Windows Quick Share devices on the same Wi-Fi. Make sure Quick Share is open or visible to Everyone on the other device.")
        }

        val tr = qsEngine.transfer
        val trKey = "${System.identityHashCode(tBox)}:${isDark()}:$tr"
        if (trKey == qsLastTransferKey) Unit
        else if (tr == null) {
            qsLastTransferKey = trKey
            tBox.removeAllViews()
            tBox.visibility = View.GONE
        } else {
            tBox.removeAllViews()
            tBox.visibility = View.VISIBLE
            val cardBox = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(14.dp, 12.dp, 14.dp, 12.dp)
                background = glass(18.dp, level = 1)
                clipChildren = false
                clipToPadding = false
            }
            if (tr.finished || tr.error != null) {
                val doneRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val dirLabel = when {
                    tr.error != null -> tr.error
                    else -> tr.status
                }
                titleCol.addView(TextView(this).apply {
                    text = dirLabel
                    textSize = 15f
                    setTextColor(if (tr.error != null) p.warn else p.fg)
                    typeface = fontMedium
                })
                if (tr.error == null && tr.totalBytes > 0L) {
                    titleCol.addView(TextView(this).apply {
                        text = fmtBytes(tr.totalBytes)
                        textSize = 13f
                        setTextColor(p.sub)
                        setPadding(0, 2.dp, 0, 0)
                    })
                }
                doneRow.addView(titleCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (tr.canRetry) {
                    doneRow.addView(
                        smallPill("Retry") { qsEngine.retryLastSend() },
                        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 10.dp },
                    )
                }
                doneRow.addView(
                    smallPill("Done") { qsEngine.dismissTransfer() },
                    LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = if (tr.canRetry) 8.dp else 10.dp },
                )
                cardBox.addView(doneRow)
            } else {
                val head = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                val titleCol = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                val baseDirLabel = if (tr.direction == QsEngine.Direction.SEND) {
                    t("Sending to %s").format(tr.peerName)
                } else {
                    t("Receiving from %s").format(tr.peerName)
                }
                val dirLabel = if (tr.itemCount > 1 && tr.itemIndex > 0) {
                    "$baseDirLabel · ${tr.itemIndex}/${tr.itemCount}"
                } else {
                    baseDirLabel
                }
                titleCol.addView(TextView(this).apply {
                    text = dirLabel
                    textSize = 15f
                    setTextColor(p.fg)
                    typeface = fontMedium
                })
                if (tr.currentFile.isNotEmpty()) {
                    titleCol.addView(TextView(this).apply {
                        text = tr.currentFile
                        textSize = 13f
                        setTextColor(p.sub)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    })
                }
                head.addView(titleCol, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                if (tr.pin.isNotEmpty()) {
                    head.addView(TextView(this).apply {
                        text = "PIN ${tr.pin}"
                        textSize = 14f
                        setTextColor(p.onAccent)
                        typeface = fontBold
                        setPadding(10.dp, 5.dp, 10.dp, 5.dp)
                        background = accentGradient(12.dp)
                    }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
                }
                cardBox.addView(head)

                val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                    max = 1000
                    isIndeterminate = tr.totalBytes <= 0L
                    progress = if (tr.totalBytes > 0L) ((tr.doneBytes.toDouble() / tr.totalBytes) * 1000).toInt().coerceIn(0, 1000) else 0
                    indeterminateTintList = ColorStateList.valueOf(p.link)
                    progressTintList = ColorStateList.valueOf(p.link)
                    progressBackgroundTintList = ColorStateList.valueOf(alpha(p.fg, 0.15f))
                }
                cardBox.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, 6.dp).apply { topMargin = 8.dp })

                val foot = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    clipChildren = false
                    clipToPadding = false
                }
                val detail = buildString {
                    append(tr.status)
                    if (tr.totalBytes > 0L) append(" · ").append(fmtBytes(tr.doneBytes)).append(" / ").append(fmtBytes(tr.totalBytes))
                    if (tr.bytesPerSec > 0L) append(" · ").append(fmtMbps(tr.bytesPerSec))
                    if (tr.etaSec > 0) append(" · ").append(t("about %s left").format(fmtDuration(tr.etaSec * 1000L)))
                }
                foot.addView(TextView(this).apply {
                    text = detail
                    textSize = 13f
                    setTextColor(p.sub)
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                foot.addView(smallPill("Cancel") { qsEngine.cancelTransfer() }, pillParams())
                cardBox.addView(foot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8.dp })
            }
            tBox.addView(cardBox)
            qsLastTransferKey = trKey
        }

        val peersNow = qsEngine.peers
        val peersKey = peersNow.joinToString("|") { "${it.endpointId}:${it.name}:${it.deviceType}:${it.host}:${it.port}" }
        if (peersKey != qsLastPeersKey) {
            qsLastPeersKey = peersKey
            pBox.removeAllViews()
            if (peersNow.isEmpty()) {
                pBox.visibility = View.GONE
                pHint.visibility = View.VISIBLE
            } else {
                pHint.visibility = View.GONE
                pBox.visibility = View.VISIBLE
                peersNow.forEachIndexed { idx, peer ->
                    val row = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(14.dp, 12.dp, 14.dp, 12.dp)
                        background = glass(18.dp)
                        foreground = ripple(null, 18.dp)
                        clipChildren = false
                        clipToPadding = false
                    }
                    val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                    col.addView(TextView(this).apply {
                        text = peer.name
                        textSize = 15.5f
                        setTextColor(p.fg)
                        typeface = fontMedium
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    col.addView(TextView(this).apply {
                        text = t(QsFrames.deviceTypeLabel(peer.deviceType))
                        textSize = 12.5f
                        setTextColor(p.sub)
                    })
                    row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    val sendTrigger = {
                        if (ShareState.items.isEmpty() && ShareState.texts.isEmpty()) {
                            pendingQsPeer = peer
                            showAddMenu(row) { pendingQsPeer = null }
                        } else {
                            qsEngine.sendTo(peer, ShareState.items.toList(), ShareState.texts.toList())
                        }
                    }
                    row.setOnClickListener { sendTrigger() }
                    row.addView(smallPill("Send") { sendTrigger() }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
                    pBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (idx > 0) topMargin = 8.dp })
                }
            }
        }

        val pending = qsEngine.incomingOffer
        if (pending == null) {
            if (qsOfferDialog?.isShowing == true) {
                val dlg = qsOfferDialog
                qsOfferDialog = null
                qsOfferId = 0L
                dlg?.dismiss()
            } else {
                qsOfferDialog = null
                qsOfferId = 0L
            }
        } else if (pending.id != qsOfferId) {
            qsOfferDialog?.dismiss()
            qsOfferId = pending.id
            val offer = pending.offer
            val summary = buildString {
                if (offer.files.isNotEmpty()) append(I18n.plural(offer.files.size, "%d file", "%d files"))
                if (offer.texts.isNotEmpty()) {
                    if (isNotEmpty()) append(" · ")
                    append(I18n.plural(offer.texts.size, "%d text", "%d texts"))
                }
                if (offer.totalBytes > 0L) append(" · ").append(fmtBytes(offer.totalBytes))
            }
            val box = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
            }
            box.addView(TextView(this).apply {
                text = summary
                textSize = 14.5f
                setTextColor(p.sub)
                gravity = Gravity.CENTER
            })
            val previewItems = buildList {
                offer.files.forEach { add(it.name to if (it.size > 0L) fmtBytes(it.size) else "") }
                offer.texts.forEach { add(it.title to "") }
            }
            if (previewItems.isNotEmpty()) {
                val listScroll = ScrollView(this).apply {
                    isVerticalScrollBarEnabled = true
                    overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                }
                val listCol = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(12.dp, 8.dp, 12.dp, 8.dp)
                    background = glass(14.dp)
                }
                previewItems.take(12).forEachIndexed { i, (itemName, itemSize) ->
                    val itemRow = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        if (i > 0) setPadding(0, 4.dp, 0, 0)
                    }
                    itemRow.addView(TextView(this).apply {
                        text = itemName
                        textSize = 13f
                        setTextColor(p.fg)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.MIDDLE
                    }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                    if (itemSize.isNotEmpty()) {
                        itemRow.addView(TextView(this).apply {
                            text = itemSize
                            textSize = 12f
                            setTextColor(p.sub)
                            setPadding(8.dp, 0, 0, 0)
                        })
                    }
                    listCol.addView(itemRow)
                }
                if (previewItems.size > 12) {
                    listCol.addView(TextView(this).apply {
                        text = t("+%d more").format(previewItems.size - 12)
                        textSize = 12.5f
                        setTextColor(p.sub)
                        setPadding(0, 4.dp, 0, 0)
                    })
                }
                listScroll.addView(listCol)
                val maxH = if (previewItems.size > 5) 168.dp else WRAP_CONTENT
                box.addView(listScroll, LinearLayout.LayoutParams(MATCH_PARENT, maxH).apply { topMargin = 10.dp })
            }
            box.addView(TextView(this).apply {
                text = "PIN  ${offer.pin}"
                textSize = 22f
                typeface = fontBold
                setTextColor(p.link)
                gravity = Gravity.CENTER
                setPadding(18.dp, 10.dp, 18.dp, 10.dp)
                background = glass(16.dp)
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 14.dp })

            var handled = false
            val dlg = ui.dialog(
                t("%s wants to share").format(offer.peerName),
                content = box,
                positive = "Accept",
                negative = "Decline",
                onPositive = {
                    if (!handled) {
                        handled = true
                        qsOfferDialog = null
                        pending.respond(true)
                    }
                },
                onNegative = {
                    if (!handled) {
                        handled = true
                        qsOfferDialog = null
                        pending.respond(false)
                    }
                },
            )
            dlg.setCanceledOnTouchOutside(false)
            dlg.setOnCancelListener {
                if (!handled && qsOfferDialog === dlg) {
                    handled = true
                    qsOfferDialog = null
                    pending.respond(false)
                }
            }
            qsOfferDialog = dlg
        }
        syncKeepScreenOn()
    }

    private fun manualUrl(): String? {
        val h = ShareState.host ?: return null
        if (!ShareState.running || ShareState.port <= 0) return null
        return if (PinPref.enabled(this)) "http://$h:${ShareState.port}" else ShareState.url()
    }

    /** What's moving right now, under the status: one row per active transfer (up to 4) with device label and Cancel. */
    private var transfersSeenAt = 0L

    /** Bytes per second as network speed: "240 Mbps". */
    private fun fmtMbps(bytesPerSec: Long): String {
        val mbps = bytesPerSec * 8.0 / 1_000_000.0
        return if (mbps >= 10) "${mbps.toInt()} Mbps" else String.format(java.util.Locale.US, "%.1f Mbps", mbps)
    }

    private fun renderTransfers() {
        val now = android.os.SystemClock.elapsedRealtime()
        val list = Visits.transfers().filter { now - it.startedAt >= 700L }
        syncKeepScreenOn()
        if (list.isEmpty()) {
            if (transferBox.visibility == View.VISIBLE && now - transfersSeenAt < 1500L) {
                main.postDelayed({ renderTransfers() }, 1500L - (now - transfersSeenAt) + 20L)
                return
            }
            transferBox.removeAllViews()
            transferBox.visibility = View.GONE
            return
        }
        transfersSeenAt = now
        transferBox.visibility = View.VISIBLE
        transferBox.removeAllViews()
        val shown = list.sortedByDescending { it.startedAt }.take(4)
        val multi = Devices.connected().size > 1 || shown.size > 1
        shown.forEachIndexed { idx, tr ->
            val f = if (tr.total > 0) (tr.done.toFloat() / tr.total).coerceIn(0f, 1f) else 0f
            val what = if (tr.up) t("Receiving %s") else t("Sending %s")
            val devPrefix = if (multi && tr.dev != null) tr.dev.label() + " · " else ""
            val pct = if (tr.total > 0) " · ${(f * 100).toInt()}%" else ""
            val spd = if (tr.speedBps > 0) " · ${fmtMbps(tr.speedBps)}" else ""
            val eta = tr.etaSec().let { if (it > 0) " · ${fmtDuration(it * 1000)}" else "" }
            val extra = if (idx == shown.lastIndex && list.size > shown.size) "  +${list.size - shown.size}" else ""
            val trRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                clipChildren = false; clipToPadding = false
                if (idx > 0) setPadding(0, 10.dp, 0, 0)
            }
            val tv = TextView(this).apply {
                text = devPrefix + what.format(tr.name) + extra + pct + spd + eta
                textSize = 13.5f
                setTextColor(p.fg)
                typeface = fontMedium
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.MIDDLE
            }
            trRow.addView(tv, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            trRow.addView(smallPill("Cancel") { Visits.cancel(tr) }, pillParams())
            transferBox.addView(trRow)
            val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progress = (f * 1000).toInt()
                indeterminateTintList = ColorStateList.valueOf(p.link)
                progressTintList = ColorStateList.valueOf(p.link)
                progressBackgroundTintList = ColorStateList.valueOf(alpha(p.fg, 0.15f))
            }
            transferBox.addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, 6.dp).apply { topMargin = 6.dp })
        }
    }

    /**
     * Each phone with the page open (plus any phone waiting for permission):
     * "iPhone · Downloaded 12 of 30" and a Remove pill (or Allow / Block for pending ones).
     * Rebuilt only when something in it changes.
     */
    private fun renderDevices() {
        val devs = if (ShareState.running) Devices.connected() else emptyList()
        val pend = if (ShareState.running) Devices.pending() else emptyList()
        val key = pend.joinToString { "p:${it.id}:${it.label()}" } + "|" + devs.joinToString { d -> d.id + ":" + d.label() + ":" + Devices.progress(d) }
        if (key == devKey) return
        devKey = key
        devBox.removeAllViews()
        devBox.visibility = if (devs.isEmpty() && pend.isEmpty()) View.GONE else View.VISIBLE
        var idx = 0
        for (d in pend) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                clipChildren = false; clipToPadding = false
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = d.label(); textSize = 15f; setTextColor(p.fg); typeface = fontMedium
            })
            col.addView(TextView(this).apply {
                text = t("%s wants to connect").format(d.label())
                textSize = 13f; setTextColor(p.warn); typeface = fontRegular
            })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val btns = FlowRow(this, 6.dp, 6.dp)
            btns.addView(smallPill("Allow") { Devices.approve(d.id, this); cancelAsk(d); render() })
            btns.addView(smallPill("Block") { Devices.remove(d.id, this); cancelAsk(d); render() })
            row.addView(btns, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
            devBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (idx++ > 0) topMargin = 10.dp })
        }
        for (d in devs) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                clipChildren = false; clipToPadding = false
            }
            val (have, all) = Devices.progress(d)
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = d.label(); textSize = 15f; setTextColor(p.fg); typeface = fontMedium
                setOnClickListener { renameDevice(d) }
            })
            col.addView(TextView(this).apply {
                text = when {
                    all == 0 -> t("Page open")
                    have >= all -> I18n.plural(all, "Downloaded %d file", "Downloaded all %d")
                    else -> t("Downloaded %d of %d").format(have, all)
                }
                textSize = 13f; setTextColor(if (all > 0 && have >= all) p.link else p.sub); typeface = fontRegular
            })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(smallPill("Remove") {
                ui.dialog(t("Remove %s?").format(d.label()), t("Its page stops working. To connect again, it taps or scans again."),
                    positive = "Remove", negative = "Cancel", onPositive = { Devices.remove(d.id, this); render() })
            }, pillParams(first = true))
            devBox.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (idx++ > 0) topMargin = 10.dp })
        }
    }

    /** Tap a device's name: type what it's really called (detection only narrows iPhones down). */
    private fun renameDevice(d: Devices.Device) {
        val box = field(d.label()).apply { setText(d.label()); selectAll() }
        ui.dialog(t("Rename"), null, content = box, positive = "Save", negative = "Cancel",
            onPositive = { Devices.rename(this, d, box.text.toString()); render() })
    }

    /** A new phone waiting to be let in (Settings → Ask before a device joins): asks sequentially even when several arrive at once. */
    private fun askPending() {
        val curId = askingDeviceId
        if (curId != null && askDialog?.isShowing == true) {
            if (Devices.pending().none { it.id == curId }) {
                askDialog?.dismiss()
            }
            return
        }
        val d = Devices.pending().firstOrNull { it.id !in asked } ?: return
        asked += d.id
        askingDeviceId = d.id
        val dlg = ui.dialog(t("%s wants to connect").format(d.label()), t("Allow it to see the shared files and send you files?"),
            positive = "Allow", negative = "Block",
            onPositive = { Devices.approve(d.id, this); cancelAsk(d) },
            onNegative = { Devices.remove(d.id, this); cancelAsk(d) })
        dlg.setCanceledOnTouchOutside(false)
        askDialog = dlg
        dlg.setOnDismissListener {
            if (askDialog === dlg) {
                askDialog = null
                askingDeviceId = null
                main.post { askPending() }
            }
        }
    }

    private fun cancelAsk(d: Devices.Device) {
        getSystemService(android.app.NotificationManager::class.java).cancel(0x20000 + (d.id.hashCode() and 0xFFF))
    }

    /** The amber Stop sharing pill next to Copy link / New link. */
    private fun stopSharing() {
        if (!ShareState.running) return
        stopServer()
        toast(t("Sharing stopped"))
        main.postDelayed({ render() }, 300)
    }

    private fun onPrimary() {
        userStopped = false; refreshNetworks(); startServer()
    }

    /** Tap tile: switches NFC on or off (Auto NFC does it right here; otherwise the NFC page opens). */
    private fun onTap() {
        val a = nfc
        when {
            a == null -> toast(t("This phone has no NFC. Use Scan instead."))
            AutoNfc.nfcAuto(this) -> { AutoNfc.nfcNow(this, !a.isEnabled); render() }
            else -> Nav.nfc(this)
        }
    }

    /** Long press on Tap: how tapping works. */
    private fun tapHelp() {
        ui.dialog(t("How to tap"),
            t("1.  Unlock the other phone.\n2.  Hold its NFC antenna against the back of this phone, near the camera, for a second.\n3.  Tap the banner or link that appears.\n\nNothing happens? The other phone may have NFC off; use Scan instead.") +
                (Skin.tapHint()?.let { "\n\n" + t(it) } ?: ""),
            positive = t("Got it"))
    }

    /** A computer can't tap or scan: it types a short address and a one-time code. */
    private fun onComputer() {
        val h = ShareState.host
        when {
            state() == State.NO_NET -> { toast(t("Connect both devices to one network first")); return }
            h == null || ShareState.port == 0 -> { toast(t("Sharing hasn't started yet")); return }
        }
        val address = "$h:${ShareState.port}"
        val code = PinPref.newOneTime()
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label(t("Address"), 12.5f, p.sub))
            addView(label(address, 24f, p.fg, bold = true).apply { setTextIsSelectable(true) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = 12.dp })
            addView(label(t("Code"), 12.5f, p.sub))
            addView(label(code, 34f, p.fg, bold = true).apply { letterSpacing = 0.25f })
        }
        ui.dialog(t("Connect a computer"),
            t("On the computer, open a browser, type this address and enter the code. The code works once, for one computer, for 10 minutes.") + "\n\n" +
                t("The computer must be on the same Wi-Fi as this phone, or joined to its hotspot."),
            content = box, positive = "Done")
    }

    private fun onScan() {
        val u = ShareState.url()
        when {
            state() == State.NO_NET -> toast(t("Connect both devices to one network first"))
            u == null -> toast(t("Sharing hasn't started yet"))
            else -> showQrDialog(u, t("Scan to connect"),
                t("This code holds the link to the shared files. Open the Camera or scanner on the other device, point it at the code and open the link."),
                live = { ShareState.url() })
        }
    }

    private fun hotspotOn() = addrs.any { it.kind == "Hotspot" }

    private fun renderNetworks() {
        val wifi = addrs.firstOrNull { it.kind == "Wi-Fi" }
        val hot = addrs.firstOrNull { it.kind == "Hotspot" }
        val cur = addrs.firstOrNull { it.ip == ShareState.host }
        val engine = AutoNfc.hotspotAuto(this)
        wifiTile.set(if (wifi != null) wifiName ?: t("Connected") else t("Not connected · Tap to join"),
            active = wifi != null && cur == wifi, warn = false, dim = wifi == null)
        val hotName = savedHotspot()?.first
        val known = hotName != null && Visits.joined(this, hotName)
        hotTile.set(
            when {
                AutoNfc.hotspotBusy -> t("Turning on…")
                hot != null -> (hotName ?: t("On")) + if (known) " · " + t("Device knows it") else ""
                engine -> t("Off · Tap to turn on")
                else -> t("Off · Tap to set up")
            },
            active = hot != null && cur == hot, warn = false, dim = hot == null && !AutoNfc.hotspotBusy,
        )
        // anything else (Ethernet, VPN...) only when it's the one in use
        val other = cur?.takeIf { it.kind == "Other" }
        netHint.text = when {
            cur == null -> t("Join a Wi-Fi network, or tap Hotspot.")
            cur == hot && known -> t("The other device has joined “%s” before and connects by itself.").format(hotName)
            cur == hot -> if (hotName != null) t("The other device must be connected to “%s”. Tap Hotspot for a code it can scan.").format(hotName)
                else t("The other device must be connected to this phone's hotspot. Tap Hotspot for a code it can scan.")
            cur == wifi -> t("The other device must be on the same Wi-Fi as this phone.")
            other != null -> t("Sharing over %s. The other device must be on the same network.").format(other.iface)
            else -> t("The other device must be on the same network as this phone.")
        }
    }

    private fun onWifiTile() {
        val wifi = addrs.firstOrNull { it.kind == "Wi-Fi" }
        if (wifi == null) { Nav.wifi(this); return }
        ShareState.host = wifi.ip
        ShareState.notifyChanged()
        // back on Wi-Fi: the hotspot isn't needed any more
        if (hotspotOn() && AutoNfc.hotspotAuto(this)) AutoNfc.hotspotOff(this) { refreshNetworks(); render() }
    }

    /** Use the hotspot once it has an address (that takes a moment after switching on). */
    private fun preferHotspot(tries: Int = 20) {
        refreshNetworks()
        val hot = addrs.firstOrNull { it.kind == "Hotspot" }
        if (hot != null) { ShareState.host = hot.ip; ShareState.notifyChanged(); return }
        if (tries > 0) main.postDelayed({ preferHotspot(tries - 1) }, 500)
    }

    /**
     * Hotspot tile. Auto hotspot: switch on the phone's own hotspot and show its Wi-Fi code (the iPhone
     * remembers it, so the code is needed only once). Without it: a code for a hotspot that's
     * already on, else the way to Hotspot settings. No local-only hotspot: it has no internet, so the
     * iPhone couldn't reach local-ip.sh (HTTPS) and would lose saving straight to Photos.
     */
    private fun onHotspotTile(forceCode: Boolean = false) {
        val engine = AutoNfc.hotspotAuto(this)
        when {
            AutoNfc.hotspotBusy -> {}
            hotspotOn() -> {
                preferHotspot(0)
                val saved = savedHotspot()
                when {
                    saved == null -> if (engine) Thread {
                        val info = AutoNfc.hotspotInfo(this)
                        main.post { if (info != null) { saveHotspot(info.ssid, info.pass); offerHotspotCode(info.ssid, info.pass, force = true) } else askHotspotDetails() }
                    }.start() else askHotspotDetails()
                    else -> offerHotspotCode(saved.first, saved.second, force = true)
                }
            }
            engine -> {
                AutoNfc.hotspotOn(this) { info, err ->
                    if (info == null) {
                        toast(err ?: t("Couldn't turn the hotspot on"))
                        render()
                        return@hotspotOn
                    }
                    saveHotspot(info.ssid, info.pass)
                    if (!ShareState.running) { userStopped = false; startServer() }
                    preferHotspot()
                    offerHotspotCode(info.ssid, info.pass, forceCode)
                }
                render()
            }
            else -> ui.dialog(t("Use a hotspot"),
                t("The other device can join this phone instead of Wi-Fi.") + "\n\n" +
                    t("Turn on your hotspot in Settings and come back, then tap Hotspot for a code the other device can scan. It remembers your hotspot after that.") + "\n\n" +
                    t("Autopilot can turn it on for you."),
                positive = t("Hotspot settings"), negative = t("Cancel"),
                onPositive = { Nav.hotspot(this) })
        }
    }

    /** A device that joined this hotspot before connects by itself: no code unless asked (long press). */
    private fun offerHotspotCode(ssid: String, pass: String, force: Boolean) {
        if (!force && Visits.joined(this, ssid)) {
            toast(t("The other device joins “%s” by itself. Long-press Hotspot for its code.").format(ssid))
            return
        }
        showHotspotQr(ssid, pass)
    }

    private fun savedHotspot(): Pair<String, String>? {
        val pr = getSharedPreferences("astradrop", MODE_PRIVATE)
        val ssid = pr.getString("ssid", null)?.takeIf { it.isNotBlank() } ?: return null
        return ssid to (pr.getString("pass", "") ?: "")
    }

    private fun saveHotspot(ssid: String, pass: String) {
        val old = savedHotspot()
        // a new password means the iPhone has to scan again
        if (old != null && (old.first != ssid || old.second != pass)) Visits.forgetJoined(this, old.first)
        getSharedPreferences("astradrop", MODE_PRIVATE).edit().putString("ssid", ssid).putString("pass", pass).apply()
    }

    /** Without Auto hotspot Android doesn't tell apps the hotspot's password: ask once. */
    private fun askHotspotDetails() {
        val saved = savedHotspot()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val name = field(t("Hotspot name")).apply { setText(saved?.first ?: "") }
        val pass = field(t("Hotspot password")).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            typeface = fontRegular
            setText(saved?.second ?: "")
        }
        box.addView(name, LinearLayout.LayoutParams(MATCH_PARENT, 50.dp))
        box.addView(pass, LinearLayout.LayoutParams(MATCH_PARENT, 50.dp).apply { topMargin = 8.dp })
        ui.dialog(t("Your hotspot"),
            t("Enter its name and password once (you'll find them in Settings → Hotspot). AstraDrop turns them into a code the other device can scan."),
            content = box, positive = t("Show code"), negative = t("Hotspot settings"),
            onNegative = { Nav.hotspot(this) },
            onPositive = {
                val s = name.text.toString().trim()
                if (s.isEmpty()) toast(t("Enter the hotspot name first"))
                else { saveHotspot(s, pass.text.toString()); showHotspotQr(s, pass.text.toString()) }
            })
    }

    private fun showHotspotQr(ssid: String, pass: String) {
        // meanwhile the NFC tag hands out this hotspot: Android phones join with a tap
        ShareState.wifiTag = ssid to pass
        showQrDialog(WifiQr.text(ssid, pass), t("Join “%s”").format(ssid),
            t("Open the Camera or Wi-Fi scanner on the other device, point it at this code and tap Join. It remembers this hotspot, so next time it joins by itself.") + "\n\n" +
                t("Android phones can also tap now instead: tap Connect, then tap again to open the files."),
            onDismiss = { ShareState.wifiTag = null },
            negative = t("Edit"), onNegative = { askHotspotDetails() }.takeIf { !(AutoNfc.hotspotAuto(this)) })
    }

    /** Quick Settings tile: ready to share; with Auto hotspot the hotspot goes on too (NFC already does). */
    private fun quickStart() {
        showTab(0)
        userStopped = false
        startServer()
        if (AutoNfc.hotspotAuto(this) && !hotspotOn()) main.postDelayed({ onHotspotTile() }, 300)
    }

    private fun setCompressSelecting(on: Boolean) {
        compressSelecting = on
        compressSelected.clear()
        if (on) {
            if (backSelectCb == null) {
                val cb = android.window.OnBackInvokedCallback { setCompressSelecting(false) }
                backSelectCb = cb
                runCatching {
                    onBackInvokedDispatcher.registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb
                    )
                }
            }
        } else {
            backSelectCb?.let {
                runCatching { onBackInvokedDispatcher.unregisterOnBackInvokedCallback(it) }
                backSelectCb = null
            }
        }
        selectFloatingBar?.apply {
            visibility = if (on) View.VISIBLE else View.GONE
            if (on) post { invalidateBackdrop() }
        }
        renderSendGrid()
    }

    private fun runBatchCompress(ids: List<String>) {
        if (Compressor.batchBusy || ids.isEmpty()) return
        compressProgressText = t("Compressing…")
        renderSendGrid()
        Compressor.compressBatch(
            this, ids,
            onProgress = { done, total ->
                compressProgressText = "${done + 1}/$total"
                compressBtn.text = compressProgressText
            },
            onDone = { ok, total ->
                compressProgressText = ""
                renderSendGrid()
                toast(
                    when {
                        Compressor.batchCancelled -> t("Cancelled")
                        ok == total -> t("Compressed")
                        else -> t("Compressed %d of %d").format(ok, total)
                    }
                )
            },
        )
        main.removeCallbacks(compressTick)
        main.post(compressTick)
    }

    /** Overall progress of a running batch: status line with %, time left, and a bar. */
    private fun updateCompressBox() {
        syncKeepScreenOn()
        if (!Compressor.batchBusy) { compressBox.visibility = View.GONE; return }
        compressBox.visibility = View.VISIBLE
        val total = Compressor.batchTotal.coerceAtLeast(1)
        val cur = Compressor.batchCurrentId?.let { Compressor.progressAny(it)?.done } ?: 0f
        val f = ((Compressor.batchDone + cur.coerceIn(0f, 1f)) / total).coerceIn(0f, 1f)
        val secs = (System.currentTimeMillis() - Compressor.batchStartMs) / 1000.0
        val eta = if (secs >= 1.5 && f >= 0.03f && f < 1f) " · " + fmtDuration((secs * (1 - f) / f * 1000).toLong()) else ""
        val head = if (Compressor.batchCancelled) t("Cancelled") else t("Compressing")
        compressStatus.text = "$head ${minOf(Compressor.batchDone + 1, total)}/$total · ${(f * 100).toInt()}%$eta"
        compressBar.progress = (f * 1000).toInt()
        compressCancelBtn.isEnabled = !Compressor.batchCancelled
        compressCancelBtn.alpha = if (Compressor.batchCancelled) 0.45f else 1f
    }

    private fun revertIds(ids: List<String>) {
        if (Compressor.batchBusy || ids.isEmpty()) return
        Thread {
            Compressor.revertBatch(ids)
            runOnUiThread { toast(t("Restored")); renderSendGrid() }
        }.start()
    }

    private fun showCompressMenu(anchor: View) {
        compressArrow.setOpen(true)
        val vids = Compressor.compressibleVideoIds()
        val pics = Compressor.compressiblePhotoIds()
        val compressedNow = Compressor.compressedIds()
        showMenu(anchor, buildList {
            add(MenuItem(t("Compress all videos") + if (vids.isNotEmpty()) " (${vids.size})" else "", vids.isNotEmpty()) { runBatchCompress(vids) })
            add(MenuItem(t("Compress all photos") + if (pics.isNotEmpty()) " (${pics.size})" else "", pics.isNotEmpty()) { runBatchCompress(pics) })
            add(MenuItem(t("Select")) { setCompressSelecting(true) })
            if (compressedNow.isNotEmpty()) add(MenuItem(t("Restore originals") + " (${compressedNow.size})") { revertIds(compressedNow) })
        }) { compressArrow.setOpen(false) }
    }

    /** Remove ▾: everything at once, or pick (the same select bar as Compress → Select). */
    private fun showRemoveMenu(anchor: View) {
        removeArrow.setOpen(true)
        showMenu(anchor, listOf(
            MenuItem(t("Remove all")) { removeAllShared() },
            MenuItem(t("Select")) { setCompressSelecting(true) },
        )) { removeArrow.setOpen(false) }
    }

    /** Add+: what to add. */
    private fun showAddMenu(anchor: View, onCancel: () -> Unit = {}) {
        var chosen = false
        showMenu(
            anchor,
            listOf(
                MenuItem(t("Photos")) { chosen = true; pickMedia() },
                MenuItem(t("Files")) { chosen = true; pickFiles() },
                MenuItem(t("Folder")) { chosen = true; pickFolder() },
                MenuItem(t("Text")) { chosen = true; askText() },
            ),
            onDismiss = { if (!chosen) onCancel() },
        )
    }

    private fun removeAllShared() {
        ShareState.items.forEach { ThumbStore.forget(it.uri); RawConverter.forget(it); Compressor.forget(it) }
        ShareState.clearQueue(this)
        clearCache()
    }

    private class MenuItem(val title: String, val enabled: Boolean = true, val onClick: () -> Unit)

    /** SolCube's floating glass menu under [anchor]. */
    private fun showMenu(anchor: View, entries: List<MenuItem>, onDismiss: () -> Unit = {}) {
        compressMenu?.dismiss()
        val radius = 24.dp
        val dark = isDark()
        val d = resources.displayMetrics.density
        val menuBg = LiquidGlass(radius.toFloat(), dark, d, level = 0, tint = LiquidGlass.popupTint(dark), shadow = true)
        val measurePaint = android.graphics.Paint().apply {
            textSize = 14.5f * d
            typeface = fontMedium
        }
        val widest = entries.map { it.title }.maxOfOrNull { measurePaint.measureText(it) } ?: 0f
        val maxMenuW = (resources.displayMetrics.widthPixels - 32.dp).coerceAtLeast(216.dp)
        val menuW = (widest.toInt() + 44.dp).coerceIn(216.dp, maxMenuW)
        val menu = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 8.dp, 0, 8.dp)
            background = menuBg
            clipChildren = false
            clipToPadding = false
        }
        lateinit var pw: PopMenu
        fun addItem(title: String, enabled: Boolean = true, onClick: () -> Unit) {
            if (menu.childCount > 0) {
                menu.addView(View(this).apply { setBackgroundColor(alpha(p.fg, 0.08f)) },
                    LinearLayout.LayoutParams(MATCH_PARENT, 1).apply { leftMargin = 16.dp; rightMargin = 16.dp })
            }
            val row = TextView(this).apply {
                text = title
                textSize = 14.5f
                setTextColor(p.fg)
                typeface = fontMedium
                maxLines = 2
                setLineSpacing(0f, 1.08f)
                setPadding(18.dp, 13.dp, 18.dp, 13.dp)
                isEnabled = enabled
                alpha = if (enabled) 1f else 0.4f
                if (enabled) {
                    foreground = ripple(null, 16.dp)
                    setOnClickListener { pw.dismiss(); onClick() }
                }
            }
            menu.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        entries.forEach { e -> addItem(e.title, e.enabled, e.onClick) }

        val wrap = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            setPadding(14.dp, 8.dp, 14.dp, 16.dp)
            addView(menu, FrameLayout.LayoutParams(menuW, WRAP_CONTENT))
        }
        pw = PopMenu(wrap, menu).apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            isOutsideTouchable = true
            elevation = 0f
            overlapAnchor = false
            setOnDismissListener { if (compressMenu === this) compressMenu = null; onDismiss() }
        }
        compressMenu = pw
        OverlayBackdrop.attach(wrap, this, strongBlur = false)
        // below the anchor if it fits above the bottom pill, else above it (the Add tile near the bottom)
        wrap.measure(View.MeasureSpec.makeMeasureSpec(resources.displayMetrics.widthPixels, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val at = IntArray(2).also { anchor.getLocationInWindow(it) }
        val nav = navPill
        val limit = if (nav != null && nav.isShown) IntArray(2).also { nav.getLocationInWindow(it) }[1] - 6.dp
            else window.decorView.height
        val up = at[1] + anchor.height + 2.dp + wrap.measuredHeight > limit && at[1] - wrap.measuredHeight > 0
        if (up) pw.showAsDropDown(anchor, -10.dp, -(anchor.height + wrap.measuredHeight) + 6.dp)
        else pw.showAsDropDown(anchor, -10.dp, 2.dp)
        // grows out of the tile it was opened from (its middle), from below or above
        pw.popIn((anchor.width / 2f - 4.dp).coerceIn(0f, menuW.toFloat()), if (up) menu.measuredHeight.toFloat() else 0f)
    }

    private fun updateSelectionUi() {
        val items = ShareState.items.toList()
        val texts = ShareState.texts.toList()
        val n = items.size + texts.size
        val eligibleIds = items.filter { Compressor.canCompressAny(it) }.map { it.id }.toSet()
        val totalBytes = items.sumOf { if (it.size > 0) it.size else 0L }
        val nSel = compressSelected.size
        sendTitle.text = when {
            compressSelecting && nSel > 0 -> t("Selected: %1").replace("%1", "$nSel")
            compressSelecting -> t("Choose files")
            n == 0 -> t("Sending")
            totalBytes > 0L -> "${t("Sending")}  ·  $n  ·  ${fmtBytes(totalBytes)}"
            else -> "${t("Sending")}  ·  $n"
        }
        if (compressSelecting) {
            val nEl = compressSelected.count { it in eligibleIds }
            val nRv = compressSelected.count { Compressor.canRevertAny(it) }
            selAllBtn?.text = if (nSel == items.size && nSel > 0) t("Select none") else t("All")
            selCompressBtn?.apply {
                text = if (nEl > 0) "${t("Compress")} ($nEl)" else t("Compress")
                isEnabled = nEl > 0
                alpha = if (nEl > 0) 1f else 0.45f
            }
            selRestoreBtn?.apply {
                visibility = if (nRv > 0) View.VISIBLE else View.GONE
                text = if (nRv > 0) "${t("Restore")} ($nRv)" else t("Restore")
            }
            selRemoveBtn?.apply {
                text = if (nSel > 0) "${t("Remove")} ($nSel)" else t("Remove")
                isEnabled = nSel > 0
                alpha = if (nSel > 0) 1f else 0.45f
            }
            selectFloatingBar?.post { selectFloatingBar?.invalidateBackdrop() }
        }
    }

    /** Touch and hold a thumbnail: select mode with that one already picked. */
    private fun selectFrom(id: String) {
        sendGrid.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        setCompressSelecting(true)
        compressSelected.add(id)
        updateSendSelectionVisuals()
        updateSelectionUi()
    }

    /**
     * Size changes inside [v] (a line more of text, a button showing up) glide instead of jumping,
     * and whatever sits below moves along with it.
     */
    private var heroCard: View? = null
    @Volatile private var heroOffscreen = false
    private val smoothViews = mutableListOf<Pair<android.view.ViewGroup, android.animation.LayoutTransition>>()

    private var smoothPausedUntil = 0L

    private fun applySmooth() {
        val off = heroOffscreen || android.os.SystemClock.uptimeMillis() < smoothPausedUntil
        smoothViews.forEach { (v, tr) ->
            val want = if (off) null else tr
            if (v.layoutTransition !== want) v.layoutTransition = want
        }
    }

    /**
     * Big swaps (a tab switch) snap into place: gliding them made
     * the page jump while it slid in, and nested transitions left the hero's rows overlapping.
     */
    private fun resumeSmooth() {
        smoothPausedUntil = 0L
        applySmooth()
    }

    private fun smoothLayout(v: android.view.ViewGroup) {
        v.layoutTransition = android.animation.LayoutTransition().also { smoothViews += v to it }.apply {
            enableTransitionType(android.animation.LayoutTransition.CHANGING)
            // only inside the card: animating the parents too also replays the scroll view's old scrollY
            // over the finger (a swipe right after a switch went nowhere), and the places above size
            // themselves on their own springs
            setAnimateParentHierarchy(false)
            setDuration(320L)
            val ease = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
            setInterpolator(android.animation.LayoutTransition.CHANGING, ease)
            setInterpolator(android.animation.LayoutTransition.CHANGE_APPEARING, ease)
            setInterpolator(android.animation.LayoutTransition.CHANGE_DISAPPEARING, ease)
            setStartDelay(android.animation.LayoutTransition.CHANGE_APPEARING, 0L)
            setStartDelay(android.animation.LayoutTransition.CHANGE_DISAPPEARING, 0L)
            setStartDelay(android.animation.LayoutTransition.APPEARING, 120L)
            setDuration(android.animation.LayoutTransition.APPEARING, 220L)
            setDuration(android.animation.LayoutTransition.DISAPPEARING, 140L)
        }
    }

    private fun styleSelectTile(t: SelectableTile, picked: Boolean) {
        (t.view.background as? GradientDrawable)?.setStroke(if (picked) 2.dp else 1.dp, if (picked) p.link else p.stroke)
        t.checkView?.apply {
            text = if (picked) "✓" else ""
            (background as? GradientDrawable)?.apply {
                setColor(if (picked) p.link else Color.argb(110, 0, 0, 0))
                setStroke(if (picked) 0 else 2.dp, Color.WHITE)
            }
        }
    }

    private fun updateSendSelectionVisuals() {
        for (st in sendSelectableTiles) styleSelectTile(st, st.id in compressSelected)
    }

    private fun renderSendGrid() {
        val items = ShareState.items.toList()
        val texts = ShareState.texts.toList()
        val n = items.size + texts.size
        val eligibleIds = items.filter { Compressor.canCompressAny(it) }.map { it.id }.toSet()
        if (compressSelecting) {
            compressSelected.retainAll(items.map { it.id }.toSet())
            if (items.isEmpty()) {
                setCompressSelecting(false)
                return
            }
        }
        val canBatchCompress = eligibleIds.isNotEmpty() || Compressor.batchBusy || Compressor.compressedIds().isNotEmpty()
        sendActions?.visibility = if (n == 0 || compressSelecting) View.GONE else View.VISIBLE
        clearBtn.visibility = if (n == 0 || compressSelecting) View.GONE else View.VISIBLE
        compressBtn.visibility = if (!compressSelecting && canBatchCompress) View.VISIBLE else View.GONE
        updateCompressBox()
        compressBtn.text = compressProgressText.ifEmpty { t("Compress") }
        compressBtn.isEnabled = true
        compressBtn.alpha = 1f
        sendHint.visibility = if (n == 0) View.VISIBLE else View.GONE
        updateSelectionUi()

        val gridKey = buildString {
            append(compressSelecting).append('|')
            append(texts.joinToString(",") { it.id }).append('|')
            for (it in items) {
                append(it.id).append(':').append(it.compressed).append(':')
                append(RawConverter.progress(it.id) != null).append(':')
                append(Compressor.progressAny(it.id) != null).append(',')
            }
        }
        if (gridKey == sendGridKey) {
            if (compressSelecting) updateSendSelectionVisuals()
            return
        }
        sendGridKey = gridKey
        sendSelectableTiles.clear()

        val textTiles = texts.map { st ->
            textTile(
                st.text,
                onRemove = if (compressSelecting) null else { { ShareState.texts.removeAll { it.id == st.id }; ShareState.saveQueue(this); ShareState.notifyChanged() } },
                onClick = { if (!compressSelecting) showText(st.text, null) },
            ).apply {
                if (compressSelecting) alpha = 0.42f
            }
        }
        val mediaTiles = items.map { item ->
            val picked = compressSelecting && item.id in compressSelected
            mediaTile(
                item.orig ?: item.uri, item.origMime ?: item.mime, item.name,
                onRemove = if (compressSelecting) null else {
                    {
                        ShareState.items.removeAll { it.id == item.id }
                        ThumbStore.forget(item.uri)
                        RawConverter.forget(item)
                        Compressor.forget(item)
                        ShareState.saveQueue(this)
                        ShareState.notifyChanged()
                    }
                },
                rawId = item.id, size = item.size,
                selectable = compressSelecting,
                selected = picked,
                dimmed = false,
                compressed = item.compressed,
                onBindSelect = if (compressSelecting) { frame, check ->
                    sendSelectableTiles += SelectableTile(item.id, frame, check)
                } else null,
                onClick = {
                    if (compressSelecting) {
                        if (!compressSelected.add(item.id)) compressSelected.remove(item.id)
                        updateSendSelectionVisuals()
                        updateSelectionUi()
                    } else {
                        openViewer(item.uri, item.mime) // what will actually be sent (compressed copy if any)
                    }
                },
            ).apply {
                if (!compressSelecting) setOnLongClickListener { selectFrom(item.id); true }
            }
        }
        val tiles = textTiles + mediaTiles + if (compressSelecting) emptyList()
        else listOf(addTile(t("Add")) { v -> showAddMenu(v) })
        fillGrid(sendGrid, tiles)
    }

    private var recvKey = ""
    private var pruned = false

    /** Everything the iPhone has sent (kept between sessions): the newest 9 here, the rest under All. */
    private fun renderRecvGrid() {
        if (!pruned) { pruned = true; Thread { History.prune(applicationContext) }.start() }
        val got = History.list(this)
        val key = got.size.toString() + ":" + got.firstOrNull()?.time
        if (key == recvKey) return
        recvKey = key
        recvTitle.text = if (got.isEmpty()) t("Received") else t("Received") + "  ·  ${got.size}"
        recvHint.visibility = if (got.isEmpty()) View.VISIBLE else View.GONE
        recvGrid.visibility = if (got.isEmpty()) View.GONE else View.VISIBLE
        historyAllBtn?.apply {
            visibility = if (got.isNotEmpty()) View.VISIBLE else View.GONE
            text = if (got.size > RECV_SHOWN) t("Show all") else t("Search")
        }
        historyClearBtn?.visibility = if (got.isEmpty()) View.GONE else View.VISIBLE
        fillGrid(recvGrid, got.take(RECV_SHOWN).map { historyTile(it) })
    }

    private fun historyTile(e: History.Entry): View {
        val tile = if (e.isText) textTile(e.text, null) { showText(e.text, e) }
        else mediaTile(e.uri!!, e.mime, e.name, null) { openViewer(e.uri, e.mime) }
        tile.setOnLongClickListener { historyMenu(e); true }
        return tile
    }

    /** Long press on something received: open it, share it on, or take it off the list. */
    private fun historyMenu(e: History.Entry) {
        val opts = listOf(t("Open"), t("Share"), t("Remove from the list"))
        ui.choose(if (e.isText) t("Text") else e.name, opts, -1) { i ->
            when (i) {
                0 -> if (e.isText) showText(e.text, e) else openViewer(e.uri!!, e.mime)
                1 -> {
                    val send = Intent(Intent.ACTION_SEND)
                    if (e.isText) send.setType("text/plain").putExtra(Intent.EXTRA_TEXT, e.text)
                    else send.setType(e.mime).putExtra(Intent.EXTRA_STREAM, e.uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    try { startActivity(Intent.createChooser(send, null)) } catch (_: Exception) {}
                }
                2 -> History.remove(this, e)
            }
        }
    }

    /** Long press on an outgoing item: open, compress/original, or remove. */
    private fun sendMenu(item: SharedItem) {
        val actions = buildList {
            add(0 to t("Open"))
            if (Compressor.canCompressAny(item)) add(1 to t("Compress"))
            else if (item.compressed) add(2 to t("Original"))
            add(3 to t("Remove"))
        }
        ui.choose(item.name, actions.map { it.second }, -1) { i ->
            when (actions[i].first) {
                0 -> openViewer(item.orig ?: item.uri, item.origMime ?: item.mime)
                1 -> Thread {
                    val done = Compressor.compressAny(applicationContext, item.id)
                    runOnUiThread {
                        if (done != null) toast("${fmtBytes(item.size)} → ${fmtBytes(done.size)}")
                        else toast(t("Couldn't compress."))
                    }
                }.start()
                2 -> Thread {
                    val prev = Compressor.revertAny(item.id)
                    runOnUiThread {
                        if (prev != null) toast(fmtBytes(prev.size))
                        else toast(t("Couldn't bring back the original."))
                    }
                }.start()
                3 -> {
                    ShareState.items.removeAll { it.id == item.id }
                    ThumbStore.forget(item.uri)
                    RawConverter.forget(item)
                    Compressor.forget(item)
                    ShareState.saveQueue(this)
                    ShareState.notifyChanged()
                }
            }
        }
    }

    /** All received, newest first, with search and swipe-down/tap multi-select share/delete. */
    private fun showHistory() {
        val all = History.list(this)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val topBar = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val search = field(t("Search received…")).apply { minHeight = 42.dp }
        topBar.addView(search, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        var selecting = false
        val selected = LinkedHashSet<History.Entry>()
        lateinit var selBtn: TextView
        val batchRow = FlowRow(this, 8.dp, 8.dp).apply {
            visibility = View.GONE
            setPadding(0, 8.dp, 0, 4.dp)
        }
        lateinit var shareBatchBtn: TextView
        lateinit var removeBatchBtn: TextView
        data class HistRow(val entry: History.Entry, val row: LinearLayout, val badge: TextView?)
        val rows = ArrayList<HistRow>()
        var dlg: android.app.Dialog? = null
        val fmt = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT)

        fun syncBatchButtons() {
            val cnt = selected.size
            shareBatchBtn.text = if (cnt > 0) "${t("Share")} ($cnt)" else t("Share")
            removeBatchBtn.text = if (cnt > 0) "${t("Remove")} ($cnt)" else t("Remove")
            shareBatchBtn.isEnabled = cnt > 0
            removeBatchBtn.isEnabled = cnt > 0
            shareBatchBtn.alpha = if (cnt > 0) 1f else 0.45f
            removeBatchBtn.alpha = if (cnt > 0) 1f else 0.45f
        }

        fun syncHistRow(hr: HistRow) {
            val picked = hr.entry in selected
            hr.row.background = if (picked) rounded(alpha(p.link, 0.16f), 12.dp) else ripple(null, 12.dp)
            hr.badge?.apply {
                text = if (picked) "✓" else "○"
                setTextColor(if (picked) p.link else p.sub)
            }
        }

        val list = object : LinearLayout(this) {
            private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
            private var downX = 0f
            private var downY = 0f
            private var lastRawY = 0f
            private var dragging = false
            private var anchorIdx = -1
            private var lastIdx = -1
            private var dragSelect = true
            private var before = emptySet<History.Entry>()
            private var scrollDy = 0f
            private var scrollPosted = false
            private val holdRunnable = Runnable {
                if (selecting && anchorIdx in rows.indices && !dragging) {
                    dragging = true
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    parent?.requestDisallowInterceptTouchEvent(true)
                    applyRange(anchorIdx)
                }
            }
            private val scrollTick = object : android.view.Choreographer.FrameCallback {
                override fun doFrame(now: Long) {
                    scrollPosted = false
                    if (!dragging || scrollDy == 0f || !isAttachedToWindow) return
                    val sv = findScroll() ?: return
                    val prevY = sv.scrollY
                    sv.scrollBy(0, scrollDy.toInt())
                    if (sv.scrollY != prevY) updateByRawY(lastRawY)
                    scrollPosted = true
                    android.view.Choreographer.getInstance().postFrameCallback(this)
                }
            }

            private fun findScroll(): ScrollView? {
                var pView = parent
                while (pView is View) {
                    if (pView is ScrollView) return pView
                    pView = pView.parent
                }
                return null
            }

            private fun rowAtY(localY: Float): Int {
                if (rows.isEmpty()) return -1
                if (localY < 0f) return 0
                for (idx in rows.indices) {
                    val v = rows[idx].row
                    if (localY <= v.bottom) return idx
                }
                return rows.lastIndex
            }

            private fun applyRange(curIdx: Int) {
                if (anchorIdx < 0 || curIdx < 0 || curIdx == lastIdx) return
                lastIdx = curIdx
                val lo = minOf(anchorIdx, curIdx)
                val hi = maxOf(anchorIdx, curIdx)
                for (i in rows.indices) {
                    val e = rows[i].entry
                    val want = if (i in lo..hi) dragSelect else (e in before)
                    val had = e in selected
                    if (want != had) {
                        if (want) selected.add(e) else selected.remove(e)
                        syncHistRow(rows[i])
                    }
                }
                syncBatchButtons()
            }

            private fun updateByRawY(rawY: Float) {
                val loc = IntArray(2)
                getLocationOnScreen(loc)
                applyRange(rowAtY(rawY - loc[1]))
            }

            private fun updateAutoScroll(rawY: Float) {
                val sv = findScroll()
                if (sv == null) { scrollDy = 0f; return }
                val loc = IntArray(2)
                sv.getLocationOnScreen(loc)
                val zone = 56.dp.toFloat()
                val top = loc[1].toFloat()
                val bot = (loc[1] + sv.height).toFloat()
                scrollDy = when {
                    rawY < top + zone -> -((top + zone - rawY) / zone * 16.dp).coerceIn(3f, 18.dp.toFloat())
                    rawY > bot - zone -> ((rawY - (bot - zone)) / zone * 16.dp).coerceIn(3f, 18.dp.toFloat())
                    else -> 0f
                }
                if (scrollDy != 0f && !scrollPosted) {
                    scrollPosted = true
                    android.view.Choreographer.getInstance().postFrameCallback(scrollTick)
                }
            }

            private fun stopDrag() {
                removeCallbacks(holdRunnable)
                dragging = false
                scrollDy = 0f
                if (scrollPosted) {
                    scrollPosted = false
                    android.view.Choreographer.getInstance().removeFrameCallback(scrollTick)
                }
                parent?.requestDisallowInterceptTouchEvent(false)
            }

            override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (!selecting || rows.isEmpty()) return super.onInterceptTouchEvent(ev)
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_DOWN -> {
                        downX = ev.x; downY = ev.y; lastRawY = ev.rawY
                        dragging = false; lastIdx = -1
                        anchorIdx = rowAtY(ev.y)
                        if (anchorIdx in rows.indices) {
                            before = selected.toHashSet()
                            dragSelect = rows[anchorIdx].entry !in before
                            postDelayed(holdRunnable, 220L)
                        }
                    }
                    android.view.MotionEvent.ACTION_MOVE -> {
                        if (dragging) return true
                        if (anchorIdx in rows.indices) {
                            val dx = kotlin.math.abs(ev.x - downX)
                            val dy = kotlin.math.abs(ev.y - downY)
                            val onCheckEdge = downX >= width - 56.dp
                            if ((onCheckEdge && (dy > slop * 0.7f || dx > slop * 0.7f)) || (dx > slop && dx >= dy * 0.7f)) {
                                removeCallbacks(holdRunnable)
                                dragging = true
                                parent?.requestDisallowInterceptTouchEvent(true)
                                applyRange(anchorIdx)
                                return true
                            }
                            if (dx > slop || dy > slop) removeCallbacks(holdRunnable)
                        }
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> stopDrag()
                }
                return super.onInterceptTouchEvent(ev)
            }

            @android.annotation.SuppressLint("ClickableViewAccessibility")
            override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
                if (!dragging) return super.onTouchEvent(ev)
                when (ev.actionMasked) {
                    android.view.MotionEvent.ACTION_MOVE -> {
                        lastRawY = ev.rawY
                        updateByRawY(ev.rawY)
                        updateAutoScroll(ev.rawY)
                    }
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> stopDrag()
                }
                return true
            }

            override fun onDetachedFromWindow() {
                stopDrag()
                super.onDetachedFromWindow()
            }
        }.apply { orientation = LinearLayout.VERTICAL }

        fun rebuild() {
            val q = search.text.toString().trim().lowercase()
            val shown = if (q.isEmpty()) all else all.filter { e ->
                e.name.lowercase().contains(q) || e.text.lowercase().contains(q) || e.fromLabel().lowercase().contains(q)
            }
            selBtn.text = if (selecting) t("Cancel") else t("Select")
            batchRow.visibility = if (selecting) View.VISIBLE else View.GONE
            syncBatchButtons()
            list.removeAllViews()
            rows.clear()
            for (e in shown) {
                val picked = e in selected
                lateinit var hr: HistRow
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(8.dp, 10.dp, 8.dp, 10.dp)
                    background = if (picked) rounded(alpha(p.link, 0.16f), 12.dp) else ripple(null, 12.dp)
                    setOnClickListener {
                        if (selecting) {
                            if (!selected.add(e)) selected.remove(e)
                            syncHistRow(hr)
                            syncBatchButtons()
                        } else {
                            dlg?.dismiss()
                            if (e.isText) showText(e.text, e) else openViewer(e.uri!!, e.mime)
                        }
                    }
                    setOnLongClickListener {
                        if (!selecting) { dlg?.dismiss(); historyMenu(e) }
                        true
                    }
                }
                val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
                col.addView(TextView(this).apply {
                    text = if (e.isText) e.text.replace('\n', ' ') else e.name
                    maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
                    textSize = 15f; setTextColor(p.fg); typeface = fontMedium
                })
                val from = e.fromLabel()
                col.addView(TextView(this).apply {
                    text = fmt.format(java.util.Date(e.time)) + (if (from.isNotEmpty()) "  ·  $from" else "")
                    textSize = 12.5f; setTextColor(p.sub); typeface = fontRegular
                })
                row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                val badge = if (selecting) label(if (picked) "✓" else "○", 16f, if (picked) p.link else p.sub, bold = true).apply {
                    setPadding(8.dp, 0, 2.dp, 0)
                }.also { row.addView(it) } else null
                hr = HistRow(e, row, badge)
                rows += hr
                list.addView(row)
            }
        }

        selBtn = smallPill("Select") {
            selecting = !selecting
            if (!selecting) selected.clear()
            rebuild()
        }
        topBar.addView(selBtn, pillParams())
        root.addView(topBar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 6.dp })

        shareBatchBtn = smallPill("Share") {
            val files = selected.filter { !it.isText && it.uri != null }
            val texts = selected.filter { it.isText }.map { it.text }
            val send = if (files.size > 1) {
                Intent(Intent.ACTION_SEND_MULTIPLE).setType("*/*")
                    .putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(files.mapNotNull { it.uri }))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else if (files.size == 1) {
                Intent(Intent.ACTION_SEND).setType(files[0].mime)
                    .putExtra(Intent.EXTRA_STREAM, files[0].uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } else {
                Intent(Intent.ACTION_SEND).setType("text/plain")
            }
            // texts ride along with files too (most targets show them as the message)
            if (texts.isNotEmpty()) {
                send.putExtra(Intent.EXTRA_TEXT, texts.joinToString("\n\n"))
            }
            dlg?.dismiss()
            try { startActivity(Intent.createChooser(send, null)) } catch (_: Exception) {}
        }
        removeBatchBtn = smallPill("Remove") {
            History.removeAll(this, selected.toSet())
            dlg?.dismiss()
            if (History.list(this).isNotEmpty()) showHistory()
        }
        batchRow.addView(shareBatchBtn)
        batchRow.addView(removeBatchBtn)
        root.addView(batchRow)
        root.addView(list)

        search.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = rebuild()
        })
        rebuild()
        dlg = ui.dialog(t("Received"), null, content = root, positive = "Done", negative = "Clear the list", onNegative = { askClearHistory() })
    }

    /** Empties the received list (the files themselves stay in Gallery and Downloads). */
    private fun askClearHistory() {
        ui.dialog(t("Clear the list?"), t("The files stay in your Gallery and Downloads; only this list is emptied."),
            positive = "Clear", negative = "Cancel", onPositive = { History.clear(this) })
    }

    /** A text: shown in full, with Copy (and Open for a link). */
    private fun showText(text: String, e: History.Entry?) {
        val body = TextView(this).apply {
            this.text = text
            textSize = 15.5f; setTextColor(p.fg); typeface = fontRegular
            setTextIsSelectable(true)
            setLineSpacing(0f, 1.15f)
            android.text.util.Linkify.addLinks(this, android.text.util.Linkify.WEB_URLS)
        }
        val link = linkIn(text)
        ui.dialog(if (e != null) t("Text from %s").format(e.fromLabel().ifEmpty { t("iPhone") }) else t("Text"), null, content = body,
            positive = "Copy", negative = if (link != null) "Open" else "Close",
            onPositive = {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AstraDrop", text))
                toast(t("Copied"))
            },
            onNegative = { if (link != null) try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link))) } catch (_: Exception) {} })
    }

    /** A square tile showing the start of a text. */
    private fun textTile(text: String, onRemove: (() -> Unit)?, onClick: () -> Unit): View {
        val tile = SquareFrame(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14.dp * ROUND
                setColor(p.tile)
                setStroke(1.dp, p.stroke)
            }
            clipToOutline = true
            foreground = ripple(null, 14.dp)
            setOnClickListener { onClick() }
        }
        tile.addView(TextView(this).apply {
            this.text = text
            textSize = 12.5f; setTextColor(p.fg); typeface = fontRegular
            maxLines = 5; ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(10.dp, 10.dp, 10.dp, 10.dp)
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        tile.addView(label("Aa", 11f, Color.WHITE, bold = true).apply {
            background = rounded(Color.argb(150, 0, 0, 0), 10.dp)
            setPadding(7.dp, 2.dp, 7.dp, 2.dp)
        }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(6.dp, 0, 0, 6.dp) })
        if (onRemove != null) {
            tile.addView(label("✕", 12f, Color.WHITE, bold = true).apply {
                contentDescription = t("Remove")
                gravity = Gravity.CENTER
                background = oval(Color.argb(150, 0, 0, 0))
                setOnClickListener { onRemove() }
            }, FrameLayout.LayoutParams(26.dp, 26.dp, Gravity.TOP or Gravity.END).apply { setMargins(0, 6.dp, 6.dp, 0) })
        }
        return tile
    }

    private fun openViewer(uri: Uri, mime: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(CacheFiles.shareable(this, uri), mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Exception) {
            toast(t("No app can open this file"))
        }
    }

    private fun setPulse(on: Boolean) {
        if (on && pulseAnim == null) {
            pulse.visibility = View.VISIBLE
            fun anim(prop: String, vararg v: Float) = ObjectAnimator.ofFloat(pulse, prop, *v).apply {
                repeatCount = ValueAnimator.INFINITE
                duration = 1800
            }
            pulseAnim = AnimatorSet().apply {
                playTogether(anim("scaleX", 1f, 1.5f), anim("scaleY", 1f, 1.5f), anim("alpha", 0.9f, 0f))
                interpolator = DecelerateInterpolator()
                start()
            }
        } else if (!on) {
            pulseAnim?.cancel()
            pulseAnim = null
            pulse.visibility = View.INVISIBLE
        }
    }

    // ================================================================== QR

    private fun qrBitmap(text: String): Bitmap {
        val size = 720
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
        val px = IntArray(size * size) { i -> if (m.get(i % size, i / size)) Color.BLACK else Color.WHITE }
        return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
    }

    /**
     * [live]: the link changes once a phone has used it (each one works once), so the code is
     * redrawn while keeping the dialog open so additional iPhones can scan immediately.
     */
    private fun showQrDialog(text: String, title: String, message: String, negative: String? = null, onNegative: (() -> Unit)? = null, live: (() -> String?)? = null, onDismiss: (() -> Unit)? = null) {
        val bmp = try { qrBitmap(text) } catch (e: Exception) { Toast.makeText(this, t("QR failed") + (e.message?.let { ": $it" } ?: ""), Toast.LENGTH_SHORT).show(); return }
        val img = ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            setPadding(14.dp, 14.dp, 14.dp, 14.dp)
            background = rounded(Color.WHITE, 18.dp)
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(img, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val statusTv = if (live != null) TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 13.5f
            setTextColor(p.link)
            typeface = fontMedium
            setPadding(4.dp, 10.dp, 4.dp, 0)
            visibility = View.GONE
        }.also { box.addView(it) } else null
        val d = ui.dialog(title, message, content = box, positive = "Done", negative = negative.takeIf { onNegative != null }, onNegative = onNegative)
        if (live != null && statusTv != null) {
            var shown = text
            fun syncLive() {
                val u = live()
                if (u != null && u != shown) {
                    shown = u
                    try { img.setImageBitmap(qrBitmap(u)) } catch (_: Exception) {}
                }
                val conn = Devices.connected()
                if (conn.isEmpty()) {
                    statusTv.visibility = View.GONE
                } else {
                    statusTv.visibility = View.VISIBLE
                    statusTv.text = I18n.plural(conn.size, "%d device connected", "%d devices connected") +
                        " (" + conn.joinToString(", ") { it.label() } + ")"
                }
            }
            syncLive()
            val l: () -> Unit = { img.post { syncLive() } }
            ShareState.addListener(l)
            d.setOnDismissListener { ShareState.removeListener(l); onDismiss?.invoke() }
        } else if (onDismiss != null) d.setOnDismissListener { onDismiss() }
    }

    // ================================================================== layout

    private fun triggerTapEffect() {
        tapRipple.play(rootFrame)
        iconKick?.cancel()
        val up = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(iconWrap, "scaleX", 1f, 1.15f),
                ObjectAnimator.ofFloat(iconWrap, "scaleY", 1f, 1.15f),
            )
            duration = 110
            interpolator = DecelerateInterpolator()
        }
        val down = AnimatorSet().apply {
            playTogether(
                ObjectAnimator.ofFloat(iconWrap, "scaleX", 1.15f, 1f),
                ObjectAnimator.ofFloat(iconWrap, "scaleY", 1.15f, 1f),
            )
            duration = 230
            interpolator = android.view.animation.OvershootInterpolator(2.2f)
        }
        iconKick = AnimatorSet().apply {
            playSequentially(up, down)
            start()
        }
    }

    private fun buildUi(): FrameLayout {
        val root = FrameLayout(this).apply {
            // pages lie over each other, so the incoming one shows at once while it slides in
            clipChildren = false
            clipToPadding = false
        }
        // SolCube's sections: the bottom pill switches between iPhone, Android, and Settings
        fun column() = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        // iPhone and Android share Sending and Received: one page, with each tab's own sections above
        // and below them (the other tab's are gone). A switch morphs the cards (see selectTab).
        val sharedPage = column()
        val shareTop = column()
        val androidTop = column()
        val shareBottom = column()
        val androidBottom = column()
        val topSlot = column().apply {
            addView(shareTop, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(androidTop, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val bottomSlot = column().apply {
            addView(shareBottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(androidBottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        sharedPage.addView(topSlot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val setPage = column()
        root.addView(sharedPage, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        root.addView(setPage, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // same title as SolCube: 42sp bold, pinned over the page (it floats up a little and the
        // page blurs under it as you scroll); see pinnedBackdropLayout
        val title = label("AstraDrop", 42f, p.fg).apply {
            typeface = fontBold
            letterSpacing = -0.02f
        }

        // ---- status: what's going on, and the two ways the iPhone connects
        val hero = topCard()
        val heroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        iconWrap = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = t("AstraDrop")
        }
        pulse = View(this).apply { visibility = View.INVISIBLE }
        iconBg = View(this).apply {
            // a raised glass disc like SolCube's chevron badges
            elevation = if (isDark()) 4.dp.toFloat() else 5.dp.toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height); o.alpha = 0.99f }
            }
            outlineAmbientShadowColor = if (isDark()) Color.argb(120, 0, 0, 0) else Color.argb(85, 30, 24, 18)
            outlineSpotShadowColor = if (isDark()) Color.argb(230, 0, 0, 0) else Color.argb(185, 30, 24, 18)
        }
        icon = ImageView(this).apply {
            setImageResource(R.drawable.ic_tap); scaleType = ImageView.ScaleType.CENTER
            outlineProvider = null; elevation = 6.dp.toFloat()   // above the raised disc, no shadow of its own
        }
        iconWrap.addView(pulse, FrameLayout.LayoutParams(64.dp, 64.dp))
        iconWrap.addView(iconBg, FrameLayout.LayoutParams(64.dp, 64.dp))
        iconWrap.addView(icon, FrameLayout.LayoutParams(64.dp, 64.dp))
        heroRow.addView(iconWrap, LinearLayout.LayoutParams(64.dp, 64.dp))
        val heroText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(16.dp, 0, 0, 0) }
        heroTitle = label("", 21f, p.fg).apply { typeface = fontBold }
        heroSub = label("", 14.5f, p.sub).apply { setPadding(0, 3.dp, 0, 0); setLineSpacing(0f, 1.15f) }
        heroText.addView(heroTitle)
        heroText.addView(heroSub)

        heroRow.addView(heroText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        hero.addView(heroRow)

        // what's moving right now (only while something is)
        transferBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        hero.addView(transferBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        devBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        hero.addView(devBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })

        primaryBtn = ui.button("Start sharing", filled = true, size = 17f, radius = 28) { onPrimary() }
        primaryBtn.minimumHeight = 54.dp
        primaryBtn.setPadding(24.dp, 12.dp, 24.dp, 12.dp)
        hero.addView(primaryBtn, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 18.dp })

        val ways = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        tapWay = WayTile(Glyph.TAP, "Tap") { onTap() }
        scanWay = WayTile(Glyph.QR, "Scan") { onScan() }
        tapWay.setOnLongClickListener { tapHelp(); true }
        ways.addView(tapWay, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        ways.addView(scanWay, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { leftMargin = 10.dp })
        hero.addView(ways, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 18.dp })
        pushBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        hero.addView(pushBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 10.dp })

        // small glass pills (SolCube style): wrap cleanly across languages
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        fun fit(v: TextView) = v.apply {
            maxLines = 1
            setPadding(8.dp, 7.dp, 8.dp, 7.dp)
            setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }
        actions.addView(fit(smallPill("Copy link") {
            val u = if (PinPref.enabled(this)) manualUrl() else ShareState.copyUrl()
            if (u == null) toast("Sharing hasn't started yet") else {
                getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("AstraDrop link", u))
                toast(if (PinPref.enabled(this)) t("Link copied") else t("Link copied. It opens once, on one phone."))
            }
        }), rowPillParams(first = true))
        actions.addView(fit(smallPill("New link") {
            ui.dialog("Make a new link?", "Phones that have the current link can't open it anymore. Anyone who should still have access taps or scans again.",
                positive = "New link", negative = "Cancel", onPositive = {
                    ShareState.rotateToken()
                    toast("New link made")
                })
        }), rowPillParams())
        // amber like the other gold buttons (ripple as foreground so the halo isn't clipped)
        stopBtn = fit(smallPill("Stop sharing") { stopSharing() }).apply {
            setTextColor(p.onAccent)
            background = accentGradient(16.dp)
            foreground = ripple(null, 16.dp)
        }
        actions.addView(stopBtn, rowPillParams())
        hero.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        // SolCube's first card sits 100dp lower than its title gap (its "Can't find a feature?" pill row)
        shareTop.addView(hero, cardParams().apply { topMargin = 100.dp })
        // the card grows and shrinks smoothly (NFC tile text, Start/Stop, devices) and the cards below follow
        listOf(hero, heroRow, heroText, ways, tapWay, scanWay, actions, shareTop, sharedPage).forEach { smoothLayout(it) }
        // scrolled past the top card: when it changes height, keep what's on screen where it is

        // ---- network
        val net = card()
        net.addView(sectionTitle("Both phones on one network"))
        val tiles = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        wifiTile = WayTile(Glyph.WIFI, "Wi-Fi") { onWifiTile() }
        hotTile = WayTile(Glyph.HOTSPOT, "Hotspot") { onHotspotTile() }
        hotTile.setOnLongClickListener { onHotspotTile(forceCode = true); true }
        tiles.addView(wifiTile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        tiles.addView(hotTile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { leftMargin = 10.dp })
        net.addView(tiles, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        netHint = label("", 14f, p.sub).apply { setPadding(2.dp, 12.dp, 0, 0); setLineSpacing(0f, 1.15f) }
        net.addView(netHint)
        shareTop.addView(net, cardParams())

        // ---- to the iPhone (shared Sending card mounted here or on the Android tab)
        val send = card()
        val sendHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        sendTitle = sectionTitle("Sending")
        sendHead.addView(sendTitle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        send.addView(sendHead)
        val sActions = FlowRow(this, 8.dp, 8.dp).apply {
            visibility = View.GONE
        }.also { sendActions = it }
        compressBtn = smallPill("Compress") {
            if (!Compressor.batchBusy) showCompressMenu(compressBtn)
        }.also { it.visibility = View.GONE }
        sActions.addView(compressBtn)
        clearBtn = smallPill("Remove") {
            if (compressSelecting) {
                setCompressSelecting(false)
                return@smallPill
            }
            showRemoveMenu(clearBtn)
        }
        clearBtn.withArrow(removeArrow)
        compressBtn.withArrow(compressArrow)
        sActions.addView(clearBtn)
        send.addView(sActions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8.dp })
        compressBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = View.GONE }
        val cRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        compressStatus = label("", 13.5f, p.fg, bold = true).apply { maxLines = 1; ellipsize = TextUtils.TruncateAt.END }
        cRow.addView(compressStatus, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        compressCancelBtn = smallPill("Cancel") { Compressor.cancelBatch(); updateCompressBox() }
        cRow.addView(compressCancelBtn, pillParams())
        compressBox.addView(cRow)
        compressBar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            indeterminateTintList = ColorStateList.valueOf(p.link)
            progressTintList = ColorStateList.valueOf(p.link)
            progressBackgroundTintList = ColorStateList.valueOf(alpha(p.fg, 0.15f))
        }
        compressBox.addView(compressBar, LinearLayout.LayoutParams(MATCH_PARENT, 6.dp).apply { topMargin = 6.dp })
        send.addView(compressBox, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 10.dp })
        sendHint = label("Add photos, videos, folders or files, or share them from Gallery with AstraDrop. On the other device, big photos and videos can be compressed before saving. It can also send files back even when this is empty.", 14f, p.sub).apply {
            setPadding(0, 8.dp, 0, 4.dp); setLineSpacing(0f, 1.15f)
        }
        send.addView(sendHint)
        sendGrid = SelectableGrid()
        send.addView(sendGrid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 10.dp })
        sharedPage.addView(send, cardParams())

        // ---- received
        val recv = card()
        recvTitle = sectionTitle("Received").apply { setPadding(0, 4.dp, 8.dp, 4.dp) }
        val recvHead = FlowRow(this, 8.dp, 8.dp)
        recvHead.addView(recvTitle)
        historyAllBtn = smallPill("Show all") { showHistory() }.also { it.visibility = View.GONE }
        recvHead.addView(historyAllBtn)
        historyClearBtn = smallPill("Clear") { askClearHistory() }.also { it.visibility = View.GONE }
        recvHead.addView(historyClearBtn)
        recv.addView(recvHead)
        recvHint = label("Photos, videos, files and texts the other device sends show up here (photos also in your Gallery under AstraDrop). Touch and hold one for more.", 14f, p.sub).apply {
            setPadding(0, 4.dp, 0, 0); setLineSpacing(0f, 1.15f)
        }
        recv.addView(recvHint)
        recvGrid = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        recv.addView(recvGrid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 10.dp })
        sharedPage.addView(recv, cardParams())
        sharedPage.addView(bottomSlot, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val computerCard = card()
        val compHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        compHead.addView(sectionTitle("Computer"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        compHead.addView(
            smallPill("Connect") { onComputer() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp },
        )
        computerCard.addView(compHead)
        computerCard.addView(
            label("Type a short address into any browser and enter a one-time code. Drop files into the upload box to send them here.", 14f, p.sub).apply {
                setPadding(0, 8.dp, 0, 0)
                setLineSpacing(0f, 1.15f)
            },
        )
        shareBottom.addView(computerCard, cardParams())

        val cantConnectRow = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(
                smallPill("Can't connect?") { showTroubleshooter() },
                FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL),
            )
        }
        shareBottom.addView(cantConnectRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = 2.dp
            bottomMargin = 10.dp
        })

        // on its own glass pill so it reads over the wallpaper
        val shareFooter = FrameLayout(this).apply {
            addView(label("Keep AstraDrop open while transferring. Swipe it away to stop sharing.", 12.5f, p.sub).apply {
                gravity = Gravity.CENTER
                maxWidth = (resources.displayMetrics.widthPixels - 40.dp).coerceAtLeast(200.dp)
                setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                background = glass(16.dp, level = 0)
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        shareBottom.addView(shareFooter, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 4.dp })

        // ---- Autopilot (optional extra, needs the one-time engine setup)
        val auto = topCard()
        val autoHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        val titleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val autoTitle = settingsCardTitle("Autopilot").apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleRow.addView(autoTitle)
        val extraBadge = label("EXTRA", 10.5f, p.link, bold = true).apply {
            letterSpacing = 0.08f
            maxLines = 1
            setPadding(8.dp, 3.dp, 8.dp, 3.dp)
            background = rounded(alpha(p.link, 0.14f), 10.dp)
        }
        titleRow.addView(extraBadge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
        // Long translations ("Piloto automático", "Pilote automatique"): shrink the title a little, and drop the
        // badge before the title would be cut; never wrap the badge onto two lines.
        val titlePx = autoTitle.textSize
        var fitW = 0
        titleRow.addOnLayoutChangeListener { _, l, _, r, _, _, _, _, _ ->
            val w = r - l
            if (w <= 0 || fitW == w) return@addOnLayoutChangeListener
            fitW = w
            val tp = android.text.TextPaint(autoTitle.paint).apply { textSize = titlePx }
            val tw = tp.measureText(autoTitle.text.toString()).coerceAtLeast(1f)
            val badgeW = extraBadge.paint.measureText(extraBadge.text.toString()) + extraBadge.paddingLeft + extraBadge.paddingRight + 8.dp
            var scale = ((w - badgeW) / tw).coerceAtMost(1f)
            val badge = scale >= 0.82f
            if (!badge) scale = (w / tw).coerceIn(0.72f, 1f)
            titleRow.post {
                autoTitle.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, titlePx * scale)
                extraBadge.visibility = if (badge) View.VISIBLE else View.GONE
            }
        }
        autoHead.addView(titleRow, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        autoBtn = ui.button("", filled = true, size = 15f, radius = 20) { onAutoButton() }.apply {
            maxLines = 1
            minimumHeight = 40.dp
            setPadding(12.dp, 8.dp, 12.dp, 8.dp)
        }
        autoHead.addView(autoBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
        val autoChevron = chevronBadge(false)
        autoHead.addView(autoChevron, LinearLayout.LayoutParams(30.dp, 30.dp).apply { leftMargin = 8.dp })
        auto.addView(autoHead)

        autoText = label("", 14f, p.sub).apply { setPadding(0, 6.dp, 0, 0); setLineSpacing(0f, 1.15f) }
        auto.addView(autoText)

        autoNote = label("", 13.5f, p.warn).apply {
            setPadding(0, 10.dp, 0, 0); setLineSpacing(0f, 1.15f)
            setOnClickListener { onAutoNote() }
        }
        auto.addView(autoNote)

        val autoBody = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        autoBody.addView(View(this).apply { setBackgroundColor(p.stroke) },
            LinearLayout.LayoutParams(MATCH_PARENT, 1.dp).apply { topMargin = 14.dp })
        autoParts.clear()
        for ((key, name, desc) in listOf(
            Triple(AutoNfc.NFC, "Auto NFC", "On when you open AstraDrop, off when you close it. The Tap tile switches it any time."),
            Triple(AutoNfc.HOTSPOT, "Auto hotspot", "The Hotspot tile turns on your own hotspot and shows its code, no password to type. It goes back off when sharing stops."),
            Triple(AutoNfc.BT, "Auto Bluetooth", "Turns Bluetooth on while the Android tab is open so Quick Share can discover nearby devices faster, and turns it back off afterwards."),
            Triple(AutoNfc.PERMS, "Auto permissions", "Notifications, running in the background and the NFC pill are allowed for you, and Wireless debugging comes back on by itself."),
        )) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(label(name, 15f, p.fg, bold = true))
            col.addView(label(desc, 12.5f, p.sub).apply { setPadding(0, 3.dp, 0, 0); setLineSpacing(0f, 1.12f) })
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            val pill = smallPill("") {
                if (AutoNfc.enabled(this) && AutoNfc.setUp(this)) {
                    AutoNfc.setFeature(this, key, !AutoNfc.feature(this, key)); renderAuto(); render()
                }
            }.apply { minimumHeight = 34.dp }
            row.addView(pill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 10.dp })
            autoBody.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
            autoParts += Triple(key, row, pill)
            if (key == AutoNfc.HOTSPOT) autoBody.addView(fastHotspotRow(), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp; leftMargin = 14.dp })
        }
        val autoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; clipChildren = false; clipToPadding = false }
        autoRow.addView(smallPill("Autopilot setup") { startActivity(Intent(this, SetupActivity::class.java)) }, rowPillParams(first = true))
        // skins that stop apps starting after a restart: their own page, one tap away
        if (Skin.needsAutostart()) autoRow.addView(smallPill("Autostart") { Nav.autostart(this) }, rowPillParams(first = false))
        autoBody.addView(autoRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        auto.addView(autoBody)
        makeCollapsible("settings_autopilot", auto, listOf(autoHead, autoText), autoChevron, autoBody, defaultOpen = false)
        setPage.addView(auto, cardParams().apply { topMargin = 100.dp })

        fun onOff(v: Boolean) = if (v) t("On") else t("Off")

        // ---- appearance
        val appearance = card()
        val themeHead = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        themeHead.addView(settingsCardTitle("Appearance"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val modeNames = arrayOf(t("Light"), t("Follows the system"), t("Dark"))
        val themeVal = label(modeNames[Look.themeMode(this)], 13f, p.sub)
        themeHead.addView(themeVal)
        appearance.addView(themeHead)
        appearance.addView(ThemeSlider(Look.themeMode(this)) { mode ->
            themeVal.text = modeNames[mode]
            if (mode != Look.themeMode(this)) {
                val wasDark = isDark()
                Look.setThemeMode(this, mode)
                // let the thumb finish sliding, then rebuild the screen in the new colours
                if (Look.isDark(this) != wasDark) main.postDelayed({ recreate() }, 260)
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, 44.dp).apply { topMargin = 12.dp })
        val glassNames = arrayOf(t("Automatic"), t("Full"), t("Lighter"))
        appearance.addView(settingRow(t("Glass effects"), {
            val m = Lite.mode(this)
            if (m == Lite.AUTO) glassNames[0] + " · " + (if (Lite.autoIsLight(this)) glassNames[2] else glassNames[1]) else glassNames[m]
        }) {
            ui.choose(t("Glass effects"), glassNames.toList(), Lite.mode(this)) { i ->
                if (Lite.setMode(this, i)) main.postDelayed({ recreate() }, 200) else render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 18.dp })
        appearance.addView(label("Lighter glass keeps scrolling smooth on phones with a slower graphics chip. Automatic picks by this phone's chip.", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        appearance.addView(settingRow(t("App language"), { I18n.name(I18n.saved(this)) }) {
            ui.choose(t("App language"), I18n.CHOICES.map { I18n.name(it) }, I18n.CHOICES.indexOf(I18n.saved(this))) { i ->
                I18n.setApp(this, I18n.CHOICES[i]); recreate()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        appearance.addView(settingRow(t("Web page language"), { I18n.webName(I18n.savedWeb(this)) }) {
            val opts = I18n.WEB_CHOICES
            ui.choose(t("Web page language"), opts.map { I18n.webName(it) }, opts.indexOf(I18n.savedWeb(this))) { i ->
                I18n.setWeb(this, opts[i]); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        setPage.addView(appearance, cardParams())

        // ---- sharing
        val sharingCard = card()
        sharingCard.addView(settingsCardTitle("Sharing"))
        sharingCard.addView(settingRow(t("Device name"), { DeviceNamePref.effective(this) }) { askDeviceName() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        sharingCard.addView(settingRow(t("Stop sharing when idle"), { idleName(Idle.minutes(this)) }) {
            ui.choose(t("Stop sharing when idle"), Idle.CHOICES.map { idleName(it) }, Idle.CHOICES.indexOf(Idle.minutes(this))) { i ->
                Idle.set(this, Idle.CHOICES[i]); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        sharingCard.addView(label("After this long with nothing happening, sharing stops by itself (never while AstraDrop is on screen).", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        sharingCard.addView(settingRow(t("Stop when it has everything"), { onOff(DoneStop.on(this)) }) {
            ui.choose(t("Stop when it has everything"), listOf(t("On"), t("Off")), if (DoneStop.on(this)) 0 else 1) { i ->
                DoneStop.set(this, i == 0); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        sharingCard.addView(label("Sharing stops by itself once the other device has every shared file.", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        sharingCard.addView(settingRow(t("HTTPS for Photos"), { onOff(TlsPref.on(this)) }) {
            ui.choose(t("HTTPS for Photos"), listOf(t("On"), t("Off")), if (TlsPref.on(this)) 0 else 1) { i ->
                val v = i == 0
                if (v != TlsPref.on(this)) {
                    TlsPref.set(this, v)
                    if (ShareState.running && !userStopped) {
                        stopService(Intent(this, ServerService::class.java))
                        main.postDelayed({ startServer() }, 250)
                    }
                }
                render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        sharingCard.addView(label("Uses local-ip.sh so Safari can save multiple photos straight to Photos. Turn off to stay 100% offline.", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        sharingCard.addView(settingRow(t("Paired devices can wake AstraDrop"), { onOff(WakePref.on(this)) }) {
            ui.choose(t("Paired devices can wake AstraDrop"), listOf(t("On"), t("Off")), if (WakePref.on(this)) 0 else 1) { i ->
                WakePref.set(this, i == 0); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        sharingCard.addView(label("While sharing is off, a paired iPhone or computer on the same Wi-Fi can ask to send you files. Keeps a small helper running, which uses a little battery. Needs HTTPS for Photos.", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        // without Autopilot the helper needs Android's notification; say how to hide it or do without it
        val wakeHint = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(label("Without Autopilot, a quiet notification stays while AstraDrop waits. Long-press it to hide it, or set up Autopilot to do without it.", 12.5f, p.sub).apply {
                setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
            })
            addView(smallPill("Set up Autopilot") { startActivity(Intent(this@MainActivity, SetupActivity::class.java)) },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 10.dp })
        }
        fun wakeHintShown() = WakePref.on(this) && !KnockService.usesA11y(this)
        wakeHint.visibility = if (wakeHintShown()) View.VISIBLE else View.GONE
        settingRefresh += { wakeHint.visibility = if (wakeHintShown()) View.VISIBLE else View.GONE }
        sharingCard.addView(wakeHint, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        sharingCard.addView(settingRow(t("Background reliability"), {
            val pm = getSystemService(android.os.PowerManager::class.java)
            if (pm.isIgnoringBatteryOptimizations(packageName)) t("Unrestricted") else t("Restricted")
        }) { Nav.batteryOptimization(this) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        setPage.addView(sharingCard, cardParams())

        // ---- media & files
        val mediaCard = card()
        mediaCard.addView(settingsCardTitle("Media & files"))
        mediaCard.addView(settingRow(t("Photo compression"), { t(CompressPref.label(CompressPref.preset(this))) }) {
            ui.choose(
                t("Photo compression"),
                CompressPref.CHOICES.map { t(CompressPref.label(it)) },
                CompressPref.preset(this),
                subtitles = CompressPref.CHOICES.map { t(CompressPref.desc(it)) },
            ) { i ->
                CompressPref.set(this, CompressPref.CHOICES[i]); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        mediaCard.addView(settingRow(t("Video compression"), { t(VideoCompressPref.label(VideoCompressPref.preset(this))) }) {
            ui.choose(
                t("Video compression"),
                VideoCompressPref.CHOICES.map { t(VideoCompressPref.label(it)) },
                VideoCompressPref.preset(this),
                subtitles = VideoCompressPref.CHOICES.map { t(VideoCompressPref.desc(it)) },
            ) { i ->
                VideoCompressPref.set(this, VideoCompressPref.CHOICES[i]); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        mediaCard.addView(settingRow(t("Convert RAW (DNG) to JPEG"), { onOff(RawPref.on(this)) }) {
            ui.choose(t("Convert RAW (DNG) to JPEG"), listOf(t("On"), t("Off")), if (RawPref.on(this)) 0 else 1) { i ->
                RawPref.set(this, i == 0); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        mediaCard.addView(settingRow(t("Compress PNGs to JPEG"), { onOff(PngCompressPref.on(this)) }) {
            ui.choose(t("Compress PNGs to JPEG"), listOf(t("On"), t("Off")), if (PngCompressPref.on(this)) 0 else 1) { i ->
                PngCompressPref.set(this, i == 0); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        mediaCard.addView(label("Converts large PNG screenshots to smaller JPEG when compressing (transparency becomes white).", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        mediaCard.addView(settingRow(t("Save folder"), { SaveFolderPref.folder(this) }) { askSaveFolder() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        setPage.addView(mediaCard, cardParams())

        // ---- security
        val securityCard = card()
        securityCard.addView(settingsCardTitle("Security"))
        securityCard.addView(settingRow(t("Ask before a device joins"), { onOff(Ask.on(this)) }) {
            ui.choose(t("Ask before a device joins"), listOf(t("On"), t("Off")), if (Ask.on(this)) 0 else 1) { i ->
                Ask.set(this, i == 0); render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        securityCard.addView(label("Each tap or code works once, for one phone. With this on, you also allow each new phone here before it sees anything.", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        securityCard.addView(settingRow(t("Access PIN"), { if (PinPref.enabled(this)) "••••" else t("Off") }) { askAccessPin() },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        securityCard.addView(label("Optional 4–8 digit PIN so devices can connect via the address without tapping or scanning.", 12.5f, p.sub).apply {
            setPadding(2.dp, 6.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        securityCard.addView(settingRow(t("Remember trusted devices"), { onOff(TrustPref.on(this)) }) {
            ui.choose(t("Remember trusted devices"), listOf(t("On"), t("Off")), if (TrustPref.on(this)) 0 else 1) { i ->
                val v = i == 0
                TrustPref.set(this, v)
                if (!v) Devices.forgetTrusted(this)
                forgetTrustedBtn?.visibility = if (Devices.hasTrusted(this)) View.VISIBLE else View.GONE
                render()
            }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })
        val fBtn = smallPill("Trusted devices") { showTrustedDevices() }.also {
            forgetTrustedBtn = it
            it.visibility = if (Devices.hasTrusted(this)) View.VISIBLE else View.GONE
            settingRefresh += { it.visibility = if (Devices.hasTrusted(this)) View.VISIBLE else View.GONE }
        }
        securityCard.addView(fBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 10.dp })
        setPage.addView(securityCard, cardParams())

        // ---- help & about
        val helpCard = card()
        helpCard.addView(settingsCardTitle("Help & about"))
        val helpFlow = FlowRow(this, 8.dp, 8.dp)
        helpFlow.addView(smallPill("Replay the tour") { startActivity(Intent(this, TourActivity::class.java)) })
        helpFlow.addView(smallPill("Check for updates") { checkUpdates(manual = true) })
        helpFlow.addView(smallPill("About & licenses") { showAbout() })
        helpCard.addView(helpFlow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        setPage.addView(helpCard, cardParams().apply { topMargin = 24.dp })

        // for bug reports from other phones: one block to paste into a GitHub issue
        setPage.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            addView(smallPill("Report a problem") { reportProblem() })
            addView(smallPill("Copy diagnostics") { copyDiagnostics() },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }
        setPage.addView(label("AstraDrop $ver", 12f, p.sub).apply {
            gravity = Gravity.CENTER
            setPadding(0, 6.dp, 0, 6.dp)
            setOnClickListener { showAbout() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })

        // ---- Android (Quick Share, foreground-only)
        val qsHero = topCard()
        val qsHeroRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        val qsIconWrap = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            contentDescription = t("Quick Share")
        }
        val qsBg = View(this).apply {
            elevation = if (isDark()) 4.dp.toFloat() else 5.dp.toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) { o.setOval(0, 0, v.width, v.height); o.alpha = 0.99f }
            }
            outlineAmbientShadowColor = if (isDark()) Color.argb(120, 0, 0, 0) else Color.argb(85, 30, 24, 18)
            outlineSpotShadowColor = if (isDark()) Color.argb(230, 0, 0, 0) else Color.argb(185, 30, 24, 18)
        }.also { qsIconBg = it }
        val qsLogo = ImageView(this).apply {
            setImageResource(R.drawable.ic_quickshare)
            scaleType = ImageView.ScaleType.CENTER
            outlineProvider = null
            elevation = 6.dp.toFloat()
        }.also { qsIcon = it }
        qsIconWrap.addView(qsBg, FrameLayout.LayoutParams(64.dp, 64.dp))
        qsIconWrap.addView(qsLogo, FrameLayout.LayoutParams(64.dp, 64.dp))
        qsHeroRow.addView(qsIconWrap, LinearLayout.LayoutParams(64.dp, 64.dp))

        val qsHeroText = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(16.dp, 0, 0, 0)
        }
        qsHeroTitle = label("Quick Share", 21f, p.fg).apply { typeface = fontBold }
        qsHeroSub = label("", 14.5f, p.sub).apply { setPadding(0, 3.dp, 0, 0); setLineSpacing(0f, 1.15f) }
        qsHeroText.addView(qsHeroTitle)
        qsHeroText.addView(qsHeroSub)
        qsHeroRow.addView(qsHeroText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        qsHero.addView(qsHeroRow)

        qsTransferBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }.also { qsHero.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp }) }
        qsPermBtn = ui.button("Allow Nearby & Bluetooth", filled = true, size = 16f, radius = 26) {
            requestPermissions(qsEngine.requiredPermissions(), REQ_QS_PERMS)
        }.apply {
            minimumHeight = 50.dp
            setPadding(20.dp, 12.dp, 20.dp, 12.dp)
            visibility = View.GONE
        }.also { qsHero.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp }) }
        qsPrimaryBtn = ui.button("Start Quick Share", filled = true, size = 17f, radius = 28) {
            if (qsUserStopped) toggleQuickShare()
        }.apply {
            minimumHeight = 54.dp
            setPadding(24.dp, 12.dp, 24.dp, 12.dp)
            visibility = View.GONE
        }.also { qsHero.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 18.dp }) }

        val qsWays = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            clipChildren = false
            clipToPadding = false
        }
        val wifiQsTile = WayTile(Glyph.WIFI, "Wi-Fi") { onQsWifiTile() }.also {
            qsWifiTile = it
            it.setOnLongClickListener { Nav.wifi(this); true }
        }
        val btQsTile = WayTile(Glyph.BLUETOOTH, "Bluetooth") { onQsBluetoothTile() }.also {
            qsBtTile = it
            it.setOnLongClickListener {
                runCatching { startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) }
                true
            }
        }
        qsWays.addView(wifiQsTile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        qsWays.addView(btQsTile, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f).apply { leftMargin = 10.dp })
        qsHero.addView(qsWays, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 18.dp })

        val qsActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }.also { qsActionsBox = it }
        val qToggle = smallPill("Stop Quick Share") { toggleQuickShare() }.apply {
            maxLines = 1
            setPadding(8.dp, 7.dp, 8.dp, 7.dp)
            setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
            setTextColor(p.onAccent)
            background = accentGradient(16.dp)
            foreground = ripple(null, 16.dp)
        }.also { qsToggleBtn = it }
        qsActions.addView(qToggle, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val qAccept = smallPill("Accept all for 10 min") { toggleQsAcceptAll() }.apply {
            maxLines = 1
            setPadding(8.dp, 7.dp, 8.dp, 7.dp)
            setAutoSizeTextTypeUniformWithConfiguration(10, 14, 1, android.util.TypedValue.COMPLEX_UNIT_SP)
        }.also { qsAcceptBtn = it }
        qsActions.addView(qAccept, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { leftMargin = 8.dp })
        qsHero.addView(qsActions, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 14.dp })

        androidTop.addView(qsHero, cardParams().apply { topMargin = 100.dp })
        listOf(qsHero, qsHeroRow, qsHeroText, qsWays, wifiQsTile, btQsTile, qsActions, androidTop).forEach { smoothLayout(it) }

        val qsPeersCard = card().also { qsPeersCardView = it }
        val peersHead = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            clipChildren = false
            clipToPadding = false
        }
        peersHead.addView(sectionTitle("Nearby devices"), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        peersHead.addView(
            smallPill("Refresh") { qsEngine.refreshPeers() },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp },
        )
        qsPeersCard.addView(peersHead)
        qsPeersBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }.also { qsPeersCard.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp }) }
        qsPeersHint = label(
            "Looking for Android & Windows Quick Share devices on the same Wi-Fi. Make sure Quick Share is open or visible to Everyone on the other device.",
            14f,
            p.sub,
        ).apply {
            setPadding(0, 8.dp, 0, 0)
            setLineSpacing(0f, 1.15f)
        }.also { qsPeersCard.addView(it) }
        qsPeersCard.addView(
            smallPill("No Quick Share? Use iPhone / Web") { showTab(0) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = 14.dp },
        )
        val qsPeersDark = isDark()
        val qsPeersVeil = GradientDrawable().apply {
            cornerRadius = 24.dp * ROUND
            setColor(if (qsPeersDark) Color.argb(125, 10, 8, 6) else Color.argb(135, 246, 241, 234))
        }
        val qsPeersScrimOverlay = View(this).apply {
            background = qsPeersVeil
            isClickable = true
            isFocusable = true
            visibility = View.GONE
        }.also { qsPeersScrim = it }
        val qsPeersWrap = FrameLayout(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(qsPeersCard, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(qsPeersScrimOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        androidTop.addView(qsPeersWrap, cardParams())

        val androidFooter = FrameLayout(this).apply {
            addView(label("Foreground only · Quick Share stays active while this screen is open.", 12.5f, p.sub).apply {
                gravity = Gravity.CENTER
                maxWidth = (resources.displayMetrics.widthPixels - 40.dp).coerceAtLeast(200.dp)
                setPadding(16.dp, 8.dp, 16.dp, 8.dp)
                background = glass(16.dp, level = 0)
            }, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.CENTER_HORIZONTAL))
        }
        androidBottom.addView(androidFooter, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 4.dp })

        // ---- one page for iPhone, Android and Settings: each place on it holds each tab's card
        // (TabSlot), and a switch springs every place from one tab's card to the other's
        val dens = resources.displayMetrics.density
        fun pane(top: Boolean) = LiquidGlass(24.dp.toFloat(), isDark(), dens, level = 0,
            topRadius = if (top) 36.dp.toFloat() else 24.dp.toFloat())
        val setKids = (0 until setPage.childCount).map { setPage.getChildAt(it) }
        val reportRow = setKids[setKids.indexOf(helpCard) + 1]
        val versionLabel = setKids[setKids.indexOf(helpCard) + 2]
        val slots = listOf(
            TabSlot(this, pane(true)).apply {
                hold(hero, 0); hold(qsHero, 1); hold(auto, 2)
                // the big button and the two tiles stay put and only change their words and colours
                qsPrimaryBtn?.let { morph(primaryBtn, it) }
                qsIconBg?.let { morph(iconBg, it) }
                morph(tapWay, wifiQsTile)
                morph(scanWay, btQsTile)
            },
            TabSlot(this, pane(false)).apply { hold(net, 0); hold(qsPeersWrap, 1); hold(appearance, 2) },
            TabSlot(this, pane(false)).apply { hold(send, 0, 1); hold(sharingCard, 2) },
            TabSlot(this, pane(false)).apply { hold(recv, 0, 1); hold(mediaCard, 2) },
            TabSlot(this, pane(false)).apply { hold(computerCard, 0); hold(securityCard, 2) },
            TabSlot(this, pane(false)).apply { hold(helpCard, 2) },
            TabSlot(this, null).apply { hold(cantConnectRow, 0); hold(reportRow, 2) },
            TabSlot(this, null).apply { hold(shareFooter, 0); hold(androidFooter, 1); hold(versionLabel, 2) },
        )
        // while a switch glides, the page is already as tall as it will end up: a fling never stops at a
        // bottom that is still on its way down
        val page = object : LinearLayout(this) {
            override fun onMeasure(w: Int, h: Int) {
                super.onMeasure(w, h)
                val goal = paddingTop + paddingBottom + slots.sumOf { it.goalHeight().toDouble() }.toFloat()
                if (goal > measuredHeight) setMeasuredDimension(measuredWidth, kotlin.math.ceil(goal).toInt())
            }
        }.apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false }
        slots.forEach { page.addView(it, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT)) }
        root.removeAllViews()
        root.addView(page, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        // the top place: when it changes height while scrolled out of sight above, keep what's on screen
        // where it is (and its cards' inner animations rest meanwhile, see applySmooth)
        heroCard = slots[0]
        slots[0].addOnLayoutChangeListener { v, _, t, _, b, _, ot, _, ob ->
            val dh = (b - t) - (ob - ot)
            if (dh == 0 || ob <= ot) return@addOnLayoutChangeListener
            val at = IntArray(2).also { v.getLocationInWindow(it) }
            if (at[1] + (b - t) <= 0) scrollView.scrollBy(0, dh)
        }
        val tabs = listOf(
            BottomTab("iphone", t("iPhone"), BottomNavPill.ICON_SHARE),
            BottomTab("android", t("Android"), BottomNavPill.ICON_ANDROID),
            BottomTab("settings", t("Settings"), BottomNavPill.ICON_SETTINGS),
        )
        activeTab = getSharedPreferences("ui", MODE_PRIVATE).getInt("tab", 0).coerceIn(0, tabs.lastIndex)
        slots.forEach { it.aim(activeTab, false) }
        val pill = BottomNavPill(this, p, fontMedium, isDark()).also { navPill = it }
        val selBar = FloatingGlassBar(this, isDark()).also { selectFloatingBar = it }.apply {
            visibility = View.GONE
            val flow = FlowRow(this@MainActivity, 6.dp, 6.dp, centered = true).apply {
                setPadding(10.dp, 8.dp, 10.dp, 8.dp)
            }
            selAllBtn = smallPill("All") {
                val ids = ShareState.items.map { it.id }
                if (compressSelected.size == ids.size && ids.isNotEmpty()) compressSelected.clear() else compressSelected.addAll(ids)
                updateSendSelectionVisuals()
                updateSelectionUi()
            }.also { flow.addView(it) }
            selCompressBtn = smallPill("Compress") {
                if (Compressor.batchBusy) return@smallPill
                val ids = compressSelected.filter { itemId ->
                    ShareState.items.firstOrNull { it.id == itemId }?.let { Compressor.canCompressAny(it) } == true
                }
                if (ids.isEmpty()) return@smallPill
                setCompressSelecting(false)
                runBatchCompress(ids)
            }.also { flow.addView(it) }
            selRestoreBtn = smallPill("Restore") {
                val ids = compressSelected.filter { Compressor.canRevertAny(it) }
                if (ids.isEmpty()) return@smallPill
                setCompressSelecting(false)
                revertIds(ids)
            }.also {
                it.visibility = View.GONE
                flow.addView(it)
            }
            selRemoveBtn = smallPill("Remove") {
                val ids = compressSelected.toSet()
                if (ids.isEmpty()) return@smallPill
                ShareState.items.filter { it.id in ids }.forEach {
                    ThumbStore.forget(it.uri); RawConverter.forget(it); Compressor.forget(it)
                }
                ShareState.items.removeAll { it.id in ids }
                setCompressSelecting(false)
                ShareState.saveQueue(this@MainActivity)
                ShareState.notifyChanged()
            }.also { flow.addView(it) }
            selCloseBtn = smallPill("✕") { setCompressSelecting(false) }.apply {
                contentDescription = t("Cancel")
                setPadding(12.dp, 7.dp, 12.dp, 7.dp)
            }.also { flow.addView(it) }
            addView(flow, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        // over the bottom pill, which stays (switching sections ends the selection)
        val aboveNav = 56.dp + 10.dp
        val selBarLp = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            leftMargin = 12.dp
            rightMargin = 12.dp
            bottomMargin = 14.dp + aboveNav
        }
        // ---- the switch: every place springs from the old tab's card to the new one's; one scroll
        slots.forEach { it.onFrame = { pill.invalidateBackdrop(); selBar.invalidateBackdrop() } }
        fun selectTab(newIdx: Int, animate: Boolean = true) {
            val target = newIdx.coerceIn(0, tabs.lastIndex)
            if (target == activeTab) return
            if (compressSelecting) setCompressSelecting(false)
            activeTab = target
            getSharedPreferences("ui", MODE_PRIVATE).edit().putInt("tab", target).apply()
            renderAndroidTab()
            val animOn = animate && ValueAnimator.areAnimatorsEnabled()
            slots.forEach { it.aim(target, animOn) }
        }
        pill.bind(tabs, activeTab) { idx -> selectTab(idx) }
        val pillW = pill.preferredWidth(resources.displayMetrics.widthPixels - 32.dp)
        val pillLp = FrameLayout.LayoutParams(pillW, 56.dp).apply {
            gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
            bottomMargin = 14.dp
        }
        showTab = { idx -> selectTab(idx); pill.select(idx) }

        // SolCube's numbers (its build(): title 22dp in, 28dp down, 22dp above the page)
        val screen = pinnedBackdropLayout(
            titleView = title,
            body = root,
            titleLeftPx = 22.dp + Look.sideExtra(this),
            titleTopPx = 28.dp,
            titleBottomGapPx = 22.dp,
            bodySidePadPx = 16.dp + Look.sideExtra(this),
            bodyBottomPadPx = 110.dp,
            blurBelowTitlePx = 12.dp,
            fadeBelowTitlePx = 0,
            liftPx = 18.dp,
            liftStartPx = 44.dp,
            liftSpanPx = 110.dp,
            container = SwipeTabFrame(
                canSwipeAt = { ev -> !compressSelecting && (pill.height == 0 || ev.y < pill.top) },
                onSwipe = { delta ->
                    val next = (activeTab + delta).coerceIn(0, tabs.lastIndex)
                    if (next != activeTab) { selectTab(next); pill.select(next) }
                },
            ),
            onScrollChange = { pill.invalidateBackdrop(); selBar.invalidateBackdrop() },
            onLayersReady = { bd, sw ->
                bd.register(pill)
                bd.register(selBar)
                pill.setBackdropSources { listOf(bd, sw) }
                selBar.setBackdropSources { listOf(bd, sw) }
            },
            onBottomInset = { b ->
                val want = b + 14.dp
                if (pillLp.bottomMargin != want) { pillLp.bottomMargin = want; pill.layoutParams = pillLp }
                if (selBarLp.bottomMargin != want + aboveNav) { selBarLp.bottomMargin = want + aboveNav; selBar.layoutParams = selBarLp }
            },
        )
        screen.addView(pill, pillLp)
        screen.addView(selBar, selBarLp)
        return screen
    }

    /** SolCube's sideways swipe between sections (not over the bottom pill itself). */
    private inner class SwipeTabFrame(
        private val canSwipeAt: (android.view.MotionEvent) -> Boolean,
        private val onSwipe: (delta: Int) -> Unit,
    ) : FrameLayout(this) {
        private var downX = 0f
        private var downY = 0f
        private var tracking = false
        private val minSwipePx = 52.dp.toFloat()

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { tracking = canSwipeAt(ev); downX = ev.x; downY = ev.y }
                android.view.MotionEvent.ACTION_MOVE -> if (tracking) {
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (kotlin.math.abs(dx) > minSwipePx && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.8f) return true
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> tracking = false
            }
            return super.onInterceptTouchEvent(ev)
        }

        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_UP -> if (tracking) {
                    tracking = false
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (kotlin.math.abs(dx) > minSwipePx && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.5f) onSwipe(if (dx < 0f) 1 else -1)
                    return true
                }
                android.view.MotionEvent.ACTION_CANCEL -> tracking = false
            }
            return super.onTouchEvent(ev)
        }
    }

    // ================================================================== way & network tiles

    private enum class Glyph { TAP, QR, WIFI, HOTSPOT, BLUETOOTH, PUSH, TABLET, COMPUTER, LAPTOP }

    private fun isComputer(peer: PushPeers.Peer) =
        peer.pc || peer.kind in setOf("Mac", "Windows PC", "Linux PC", "Chromebook")

    /** A paired device's icon: a tablet, a laptop or other computer, or (the rest pair from iPhones) an iPhone. */
    private fun peerGlyph(peer: PushPeers.Peer): Glyph {
        val kind = peer.kind.ifEmpty { if (peer.name.startsWith("iPad")) "iPad" else "" }
        return when {
            kind == "iPad" -> Glyph.TABLET
            isComputer(peer) -> if (peer.laptop) Glyph.LAPTOP else Glyph.COMPUTER
            else -> Glyph.PUSH
        }
    }

    /** Small line icons drawn in code, in the tile's text colour. */
    private inner class GlyphView(private val g: Glyph) : View(this) {
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            strokeWidth = 2.dp.toFloat()
        }
        private val r = android.graphics.RectF()
        private val path = android.graphics.Path()
        var color = p.fg
            set(v) { field = v; invalidate() }

        override fun onDraw(c: android.graphics.Canvas) {
            val s = minOf(width, height).toFloat()
            val cx = width / 2f
            val cy = height / 2f
            paint.color = color
            paint.style = android.graphics.Paint.Style.STROKE
            when (g) {
                Glyph.TAP -> for (i in 0..2) {
                    val rr = s * (0.16f + i * 0.15f)
                    r.set(cx - s * 0.22f - rr, cy - rr, cx - s * 0.22f + rr, cy + rr)
                    c.drawArc(r, -50f, 100f, false, paint)
                }
                Glyph.QR -> {
                    // three finder squares with their centre dots, and a few data modules
                    val u = s * 0.11f
                    val o = s * 0.44f
                    for ((x, y) in listOf(-1 to -1, 1 to -1, -1 to 1)) {
                        val fx = cx + x * (o - u * 1.5f)
                        val fy = cy + y * (o - u * 1.5f)
                        paint.style = android.graphics.Paint.Style.STROKE
                        r.set(fx - u * 1.5f, fy - u * 1.5f, fx + u * 1.5f, fy + u * 1.5f)
                        c.drawRoundRect(r, u * 0.6f, u * 0.6f, paint)
                        paint.style = android.graphics.Paint.Style.FILL
                        c.drawRect(fx - u * 0.5f, fy - u * 0.5f, fx + u * 0.5f, fy + u * 0.5f, paint)
                    }
                    paint.style = android.graphics.Paint.Style.FILL
                    for ((mx, my) in listOf(1 to 1, 3 to 1, 2 to 2, 1 to 3, 3 to 3)) {
                        val x0 = cx + (mx - 1) * u * 1.1f
                        val y0 = cy + (my - 1) * u * 1.1f
                        c.drawRect(x0, y0, x0 + u * 0.9f, y0 + u * 0.9f, paint)
                    }
                }
                Glyph.WIFI -> {
                    for (i in 1..3) {
                        val rr = s * 0.15f * i
                        r.set(cx - rr, cy + s * 0.22f - rr, cx + rr, cy + s * 0.22f + rr)
                        c.drawArc(r, 225f, 90f, false, paint)
                    }
                    paint.style = android.graphics.Paint.Style.FILL
                    c.drawCircle(cx, cy + s * 0.22f, 2.dp.toFloat(), paint)
                }
                Glyph.HOTSPOT -> {
                    for (i in 1..2) {
                        val rr = s * 0.17f * i
                        r.set(cx - rr, cy - rr, cx + rr, cy + rr)
                        c.drawArc(r, 205f, 130f, false, paint)
                        c.drawArc(r, 25f, 130f, false, paint)
                    }
                    paint.style = android.graphics.Paint.Style.FILL
                    c.drawCircle(cx, cy, 2.5f * resources.displayMetrics.density, paint)
                }
                Glyph.PUSH -> {
                    // an iPhone: no home bar, the Dynamic Island at the top
                    val w = s * 0.46f
                    val h = s * 0.84f
                    r.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
                    c.drawRoundRect(r, s * 0.13f, s * 0.13f, paint)
                    paint.style = android.graphics.Paint.Style.FILL
                    val iw = s * 0.22f
                    val ih = s * 0.095f
                    val iy = r.top + s * 0.09f
                    r.set(cx - iw / 2, iy, cx + iw / 2, iy + ih)
                    c.drawRoundRect(r, ih / 2, ih / 2, paint)
                }
                Glyph.TABLET -> {
                    // an iPad or other tablet: wider, thin even bezel, a camera dot
                    val w = s * 0.68f
                    val h = s * 0.86f
                    r.set(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2)
                    c.drawRoundRect(r, s * 0.09f, s * 0.09f, paint)
                    paint.style = android.graphics.Paint.Style.FILL
                    c.drawCircle(cx, r.top + s * 0.08f, s * 0.035f, paint)
                }
                Glyph.COMPUTER -> {
                    // any computer (PC, Mac, laptop): a screen on a stand
                    val w = s * 0.8f
                    val h = s * 0.54f
                    r.set(cx - w / 2, cy - h / 2 - s * 0.12f, cx + w / 2, cy + h / 2 - s * 0.12f)
                    c.drawRoundRect(r, s * 0.07f, s * 0.07f, paint)
                    c.drawLine(cx, r.bottom, cx, r.bottom + s * 0.16f, paint)
                    c.drawLine(cx - s * 0.2f, r.bottom + s * 0.16f, cx + s * 0.2f, r.bottom + s * 0.16f, paint)
                }
                Glyph.LAPTOP -> {
                    // a laptop or MacBook: an open lid over a wider base
                    val w = s * 0.68f
                    val h = s * 0.46f
                    r.set(cx - w / 2, cy - h / 2 - s * 0.08f, cx + w / 2, cy + h / 2 - s * 0.08f)
                    c.drawRoundRect(r, s * 0.06f, s * 0.06f, paint)
                    val by = r.bottom + s * 0.13f
                    c.drawLine(cx - s * 0.45f, by, cx + s * 0.45f, by, paint)
                }
                Glyph.BLUETOOTH -> {
                    val dx = s * 0.24f
                    val dyTop = s * 0.38f
                    val dyMid = s * 0.19f
                    path.reset()
                    path.moveTo(cx - dx, cy - dyMid)
                    path.lineTo(cx + dx, cy + dyMid)
                    path.lineTo(cx, cy + dyTop)
                    path.lineTo(cx, cy - dyTop)
                    path.lineTo(cx + dx, cy - dyMid)
                    path.lineTo(cx - dx, cy + dyMid)
                    c.drawPath(path, paint)
                }
            }
        }
    }

    /**
     * A glass tile with an icon, a name and one line of state. Never hidden: greyed out when it
     * can't work right now (still tappable: it then says or opens what's missing); a gold rim
     * when it's the one in use.
     */
    private inner class WayTile(g: Glyph, private val tileName: String, onClick: () -> Unit) : LinearLayout(this) {
        private val glyph = GlyphView(g)
        private val line = label("", 12.5f, p.sub).apply { maxLines = Int.MAX_VALUE; setLineSpacing(0f, 1.1f) }
        private var key = ""

        init {
            orientation = VERTICAL
            setPadding(14.dp, 12.dp, 12.dp, 12.dp)
            clipChildren = false
            clipToPadding = false
            addView(glyph, LayoutParams(26.dp, 26.dp))
            // one line: a long name ("Computer" in three narrow tiles) shrinks rather than breaking mid-word
            addView(label(tileName, 15.5f, p.fg, bold = true).apply {
                maxLines = 1
                addOnLayoutChangeListener { v, l, _, r, _, _, _, _, _ ->
                    val tv = v as TextView
                    val room = (r - l - tv.paddingLeft - tv.paddingRight).toFloat()
                    if (room <= 0f) return@addOnLayoutChangeListener
                    var sp = 15.5f
                    tv.paint.textSize = sp * resources.displayMetrics.scaledDensity
                    while (sp > 11f && tv.paint.measureText(tv.text.toString()) > room) {
                        sp -= 0.5f
                        tv.paint.textSize = sp * resources.displayMetrics.scaledDensity
                    }
                    if (kotlin.math.abs(tv.textSize / resources.displayMetrics.scaledDensity - sp) > 0.01f) tv.post { tv.textSize = sp }
                }
            }, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 6.dp })
            addView(line, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 1.dp })
            foreground = ripple(null, 18.dp)
            setOnClickListener { onClick() }
            set("", active = false, warn = false, dim = false)
        }

        fun set(text: String, active: Boolean, warn: Boolean, dim: Boolean) {
            if (line.text.toString() != text) line.text = text
            contentDescription = if (text.isEmpty()) t(tileName) else "${t(tileName)}: $text"
            line.setTextColor(if (warn) p.warn else p.sub)
            glyph.color = if (active) p.link else p.fg
            alpha = if (dim) 0.5f else 1f
            val k = "$active"
            if (k != key) {
                key = k
                // new glass only when the rim changes (each pane compiles a shader)
                background = if (active) ui.glass(18.dp, ui.alpha(p.link, if (isDark()) 0.10f else 0.08f), level = 1, stroke = ui.alpha(p.link, 0.7f))
                    else ui.glass(18.dp, level = 1, stroke = p.btnStroke)
            }
        }
    }

    // ================================================================== theme switch (SolCube's)

    /** Light / System / Dark: a sliding gold thumb you can tap or drag. */
    private inner class ThemeSlider(initial: Int, private val onPick: (Int) -> Unit) : View(this) {
        private val labels = arrayOf(t("Light"), t("System"), t("Dark"))
        private val dd = resources.displayMetrics.density
        private var mode = initial.coerceIn(0, 2)
        private var pos = mode.toFloat()
        private var anim: ValueAnimator? = null
        private val thumb = android.graphics.RectF()
        private val thumbPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = p.fill
            if (p.halo != 0) setShadowLayer(8f * dd, 0f, 0f, p.halo)
            else setShadowLayer(4f * dd, 0f, 1.5f * dd, alpha(Color.BLACK, 0.18f))
        }
        private val rimPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1.2f * dd
            color = if (p.fillStroke != 0) p.fillStroke else alpha(Color.WHITE, 0.45f)
        }
        private val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
            textSize = 13.5f * dd
            typeface = fontMedium
        }
        private var downX = 0f
        private var dragging = false
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop

        init {
            background = ui.glass(22.dp, level = 1, stroke = p.btnStroke)
            contentDescription = "${t("Theme")}: ${labels[mode]}"
        }

        override fun onDraw(c: android.graphics.Canvas) {
            super.onDraw(c)
            val pad = 4f * dd
            val seg = ((width - 2 * pad) / 3f).coerceAtLeast(1f)
            val th = (height - 2 * pad).coerceAtLeast(1f)
            thumb.set(pad + pos * seg, pad, pad + pos * seg + seg, pad + th)
            c.drawRoundRect(thumb, th / 2, th / 2, thumbPaint)
            val i = rimPaint.strokeWidth / 2
            thumb.inset(i, i)
            c.drawRoundRect(thumb, th / 2 - i, th / 2 - i, rimPaint)
            val baseSize = 13.5f * dd
            textPaint.textSize = baseSize
            val maxW = (seg - 8f * dd).coerceAtLeast(1f)
            val widest = labels.maxOfOrNull { textPaint.measureText(it) } ?: 0f
            if (widest > maxW) textPaint.textSize = (baseSize * (maxW / widest)).coerceAtLeast(8f * dd)
            val fm = textPaint.fontMetrics
            val base = height / 2f - (fm.ascent + fm.descent) / 2
            for (k in labels.indices) {
                val w = (1f - kotlin.math.abs(pos - k)).coerceIn(0f, 1f)
                textPaint.color = mix(p.sub, p.onAccent, w)
                c.drawText(labels[k], pad + (k + 0.5f) * seg, base, textPaint)
            }
            textPaint.textSize = baseSize
        }

        private fun mix(a: Int, b: Int, t: Float) = Color.argb(
            (Color.alpha(a) + (Color.alpha(b) - Color.alpha(a)) * t).toInt(),
            (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
        )

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: android.view.MotionEvent): Boolean {
            val pad = 4f * dd
            val seg = ((width - 2 * pad) / 3f).coerceAtLeast(1f)
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> { downX = e.x; dragging = false; anim?.cancel(); parent?.requestDisallowInterceptTouchEvent(true) }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!dragging && kotlin.math.abs(e.x - downX) > slop) dragging = true
                    if (dragging) { pos = ((e.x - pad) / seg - 0.5f).coerceIn(0f, 2f); invalidate() }
                }
                android.view.MotionEvent.ACTION_UP -> {
                    val target = if (dragging) kotlin.math.round(pos).toInt() else ((e.x - pad) / seg).toInt().coerceIn(0, 2)
                    pick(target)
                }
                android.view.MotionEvent.ACTION_CANCEL -> pick(mode)
            }
            return true
        }

        private fun pick(m: Int) {
            anim?.cancel()
            anim = ValueAnimator.ofFloat(pos, m.toFloat()).apply {
                duration = 240
                interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { pos = it.animatedValue as Float; invalidate() }
                start()
            }
            if (m != mode) {
                mode = m
                performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
            }
            onPick(m)
        }
    }

    // ================================================================== Autopilot

    /** Fast hotspot (beta), under Auto hotspot: its own switch, and a confirmation before it goes on. */
    private fun fastHotspotRow(): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; clipChildren = false; clipToPadding = false }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        // Long translations: the title gives up width (and wraps), the badge stays on one line.
        head.addView(label("Fast hotspot", 15f, p.fg, bold = true), LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, 1f))
        head.addView(label("BETA", 10.5f, p.link, bold = true).apply {
            setSingleLine(); maxLines = 1
            letterSpacing = 0.08f
            setPadding(8.dp, 3.dp, 8.dp, 3.dp)
            background = rounded(alpha(p.link, 0.14f), 10.dp)
        }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 8.dp })
        col.addView(head, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        col.addView(label("Keeps the hotspot on fast 5 GHz on phones that would put it on 2.4 GHz while on Wi-Fi.", 12.5f, p.sub).apply {
            setPadding(0, 3.dp, 0, 0); setLineSpacing(0f, 1.12f)
        })
        row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val pill = smallPill("") {
            if (!AutoNfc.hotspotAuto(this)) return@smallPill
            if (AutoNfc.feature(this, AutoNfc.FAST5)) { AutoNfc.setFeature(this, AutoNfc.FAST5, false); renderAuto(); return@smallPill }
            ui.dialog(t("Turn on Fast hotspot?"),
                t("Some phones put their hotspot on 2.4 GHz while on Wi-Fi, which is several times slower than 5 GHz. When that happens, AstraDrop restarts it on 5 GHz with Wi-Fi briefly off.\n\n•  This phone's Wi-Fi goes off for about 5 seconds then: downloads and VPNs pause or reconnect.\n•  Old devices with 2.4 GHz-only Wi-Fi can't join the hotspot.\n•  Your hotspot's band setting changes while it runs, then goes back.\n\nBeta: tested on few phones so far."),
                positive = "Turn on", negative = "Cancel",
                onPositive = { AutoNfc.setFeature(this, AutoNfc.FAST5, true); renderAuto() })
        }.apply { minimumHeight = 34.dp }
        row.addView(pill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 10.dp })
        fastRow = row to pill
        return row
    }

    /** An Autopilot part's switch: gold and glowing when on, plain glass when off. */
    private fun glowPill(pill: TextView, on: Boolean) {
        val s = if (on) t("On") else t("Off")
        if (pill.text.toString() != s) pill.text = s
        if (pill.tag == on) return
        pill.tag = on
        pill.setTextColor(if (on) p.onAccent else p.link)
        // the halo is drawn outside the pill, so the ripple goes on top instead of wrapping it
        if (on) { pill.background = ui.gold(16.dp); pill.foreground = ui.ripple(16.dp) }
        else { pill.background = ripple(glass(16.dp), 16.dp); pill.foreground = null }
    }

    private fun renderAuto() {
        if (!::autoBtn.isInitialized) return
        val setUp = AutoNfc.setUp(this)
        val on = setUp && AutoNfc.enabled(this)
        fastRow?.let { (row, pill) ->
            val usable = on && AutoNfc.feature(this, AutoNfc.HOTSPOT)
            row.alpha = if (usable) 1f else 0.55f
            pill.visibility = if (usable) View.VISIBLE else View.GONE
            glowPill(pill, AutoNfc.feature(this, AutoNfc.FAST5))
        }
        autoText.text = if (setUp) t("Powered by SolEngine. Less tapping, fewer questions.")
            else t("Powered by SolEngine. Less tapping, fewer questions. One-time setup, about 2 minutes.")
        for ((key, row, pill) in autoParts) {
            row.alpha = if (on) 1f else 0.55f
            pill.visibility = if (on) View.VISIBLE else View.GONE
            glowPill(pill, AutoNfc.feature(this, key))
        }
        val key = if (!setUp) "setup" else if (on) "on" else "off"
        if (autoBtn.tag != key) {
            autoBtn.tag = key
            autoBtn.text = when (key) { "setup" -> t("Set up"); "on" -> t("Disable"); else -> t("Enable") }
            ui.setFilled(autoBtn, key != "on", radius = 20)
        }
        val note = if (!on) "" else when (AutoNfc.lastStart) {
            Engine.Start.NO_WIFI -> "Starts the next time this phone is on Wi-Fi (Android only allows it there). Until then, tap Tap to turn on NFC yourself."
            Engine.Start.NOT_PAIRED -> "The pairing was removed. Tap to set it up again."
            Engine.Start.DEV_OFF -> "Developer options were turned off. Tap to set it up again."
            Engine.Start.WD_OFF -> if (Engine.hasWss(this)) "Couldn't start. Tap to try again."
                // Android turns Wireless debugging off after a reboot; without this permission we can't turn it back on
                else if (Skin.kind == Skin.Kind.XIAOMI) "Wireless debugging is off. Tap to turn it on. To let Autopilot do this itself, also turn on USB debugging (Security settings) in Developer options."
                else "Wireless debugging is off. Tap to turn it on, then come back."
            Engine.Start.FAILED -> "Couldn't start. Tap to try again."
            else -> if (Island.a11yEnabled(this)) ""
                else "Optional: tap to allow the “NFC on / off” pill at the top of the screen (Accessibility)."
        }
        autoNote.text = t(note)
        autoNote.setTextColor(if (note.startsWith("Optional")) p.sub else p.warn)
        autoNote.visibility = if (note.isEmpty()) View.GONE else View.VISIBLE
    }

    private fun onAutoButton() {
        if (!AutoNfc.setUp(this)) { startActivity(Intent(this, SetupActivity::class.java)); return }
        AutoNfc.setEnabled(this, !AutoNfc.enabled(this))
        renderAuto()
        render()
    }

    private fun onAutoNote() {
        when (AutoNfc.lastStart) {
            Engine.Start.NOT_PAIRED, Engine.Start.DEV_OFF -> startActivity(Intent(this, SetupActivity::class.java))
            Engine.Start.WD_OFF, Engine.Start.FAILED ->
                if (AutoNfc.lastStart == Engine.Start.WD_OFF && !Engine.hasWss(this) && !Engine.wirelessDebuggingOn(this)) Nav.wirelessDebugging(this)
                else { AutoNfc.ensureEngine(this); toast("Starting…") }
            Engine.Start.NO_WIFI -> {}
            else -> ui.dialog(
                t("Allow NFC pill"),
                t("On sideloaded apps, Android blocks Accessibility until you open App info → ⋮ → Allow restricted settings first."),
                positive = "Open Accessibility",
                negative = "App info",
                onPositive = { Nav.accessibility(this) },
                onNegative = { Nav.appDetails(this) },
            )
        }
    }

    private fun showTroubleshooter() {
        val msg = buildString {
            append(t("1. Both devices must be on the same Wi-Fi, or joined to this phone's hotspot.")).append("\n\n")
            append(t("2. Public, hotel, or work Wi-Fi often blocks devices from seeing each other (AP isolation). Turn on Hotspot instead.")).append("\n\n")
            append(t("3. Turn off any VPN on either device.")).append("\n\n")
            append(t("4. On iPhone, make sure Settings → Privacy & Security → Local Network is allowed for Safari."))
            manualUrl()?.let { append("\n\n").append(t("Address")).append(": ").append(it) }
        }
        ui.dialog(t("Can't connect?"), msg, positive = "Got it")
    }

    private fun askSaveFolder() {
        val box = field(t("Folder name")).apply { setText(SaveFolderPref.folder(this@MainActivity)) }
        ui.dialog(t("Save folder"), t("Received files are saved under Pictures, Movies, and Download in this subfolder."),
            content = box, positive = "Save", negative = "Cancel", onPositive = {
                SaveFolderPref.set(this, box.text.toString())
                render()
            })
    }

    private fun askDeviceName() {
        val box = field(DeviceNamePref.effective(this)).apply { setText(DeviceNamePref.custom(this@MainActivity)) }
        ui.dialog(
            t("Device name"),
            t("Shown to nearby Quick Share devices. Leave empty to use your phone's default name."),
            content = box,
            positive = "Save",
            negative = "Reset",
            onPositive = {
                DeviceNamePref.set(this, box.text.toString())
                qsEngine.onDeviceNameChanged()
                render()
            },
            onNegative = {
                DeviceNamePref.set(this, "")
                qsEngine.onDeviceNameChanged()
                render()
            },
        )
    }

    private fun askAccessPin() {
        val box = field(t("4–8 digits (empty = off)")).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
            typeface = fontRegular
            setText(PinPref.pin(this@MainActivity))
        }
        ui.dialog(t("Access PIN"), t("Enter a 4–8 digit PIN, or leave empty to turn it off."),
            content = box, positive = "Save", negative = "Turn off",
            onPositive = {
                val raw = box.text.toString().filter { it.isDigit() }
                if (raw.isNotEmpty() && raw.length < 4) { toast("Use at least 4 digits"); return@dialog }
                PinPref.set(this, raw)
                render()
            },
            onNegative = { PinPref.set(this, ""); render() })
    }

    private fun showAbout() {
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (_: Exception) { "" }
        val msg = "AstraDrop $ver (dev.astradrop)\n\n" +
            t("Direct local Wi-Fi / hotspot file sharing between Android and iPhone/browser. No cloud, no account.") + "\n\n" +
            t("Open-source licenses:") + "\n" +
            "• Google Sans Flex — SIL Open Font License 1.1\n" +
            "• Onest — SIL Open Font License 1.1\n" +
            "• ZXing Core — Apache License 2.0\n" +
            "• Conscrypt — Apache License 2.0\n" +
            "• libadb-android — GPL-3.0 / Apache License 2.0"
        ui.dialog(t("About AstraDrop"), msg, positive = "Close")
    }

    private fun copyDiagnostics() {
        Thread({
            val text = runCatching { Diagnostics.collect(this) }.getOrElse { "Diagnostics failed: $it" }
            main.post {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("AstraDrop diagnostics", text))
                toast("Diagnostics copied. Paste them into your report on GitHub.")
            }
        }, "diagnostics").start()
    }

    // ================================================================== updates (GitHub releases)

    private var updateDlg: android.app.Dialog? = null

    /** On open: a newer release pops up once by itself; [manual] (About) always answers. */
    private fun checkUpdates(manual: Boolean) {
        Thread({
            val r = Updates.check(this, force = manual)
            main.post {
                if (isFinishing || isDestroyed) return@post
                when {
                    r != null -> if (manual || Updates.firstShow(this, r)) showUpdate(r)
                    manual && Updates.lastFailed -> ui.dialog(t("Updates"), t("Couldn't reach GitHub. Try again later."), positive = "Close")
                    manual -> ui.dialog(t("Updates"), t("AstraDrop %s is the latest version.").format(Updates.current(this)), positive = "Close")
                }
            }
        }, "updates").start()
    }

    /**
     * After an update: that version's release notes, once. A fresh install gets the tour instead.
     * No notes yet (offline, or no release for this build): asks again next time.
     */
    private fun maybeWhatsNew() {
        val p = getSharedPreferences("updates", MODE_PRIVATE)
        val cur = Updates.current(this)
        val seen = p.getString("whats_new_seen", null)
        if (seen == cur) return
        val info = runCatching { packageManager.getPackageInfo(packageName, 0) }.getOrNull()
        if (seen == null && info != null && info.firstInstallTime == info.lastUpdateTime) {
            p.edit().putString("whats_new_seen", cur).apply()
            return
        }
        Thread({
            val notes = Updates.notesFor(cur) ?: return@Thread
            main.post {
                if (isFinishing || isDestroyed || updateDlg?.isShowing == true) return@post
                p.edit().putString("whats_new_seen", cur).apply()
                val text = Updates.plain(notes)
                if (text.isEmpty()) return@post
                updateDlg = ui.dialog(t("What's new in %s").format(cur), text, positive = "Got it")
            }
        }, "whats-new").start()
    }

    /** Diagnostics on the clipboard, then a new GitHub issue to paste them into. */
    private fun reportProblem() {
        Thread({
            val text = runCatching { Diagnostics.collect(this) }.getOrElse { "Diagnostics failed: $it" }
            main.post {
                getSystemService(android.content.ClipboardManager::class.java)
                    .setPrimaryClip(android.content.ClipData.newPlainText("AstraDrop diagnostics", text))
                toast("Diagnostics copied. Paste them into the report.")
                val body = "**What happened?**\n\n\n**What did you expect?**\n\n\n**Diagnostics** (AstraDrop copied them for you: paste here)\n\n"
                val url = "https://github.com/HerrKaizer/AstraDrop/issues/new?body=" + android.net.Uri.encode(body)
                runCatching { startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url))) }
            }
        }, "report").start()
    }

    private fun showUpdate(r: Updates.Release) {
        if (updateDlg?.isShowing == true) return
        Updates.cancelNotification(this)
        val notes = Updates.plain(r.notes).ifEmpty { t("No release notes.") }
        if (r.apkUrl == null) {
            updateDlg = ui.dialog(t("Update available: %s").format(r.version),
                t("You have %s.").format(Updates.current(this)) + "\n\n" + notes + "\n\n" +
                    t("Install the new APK over this one. Your files and settings stay."),
                positive = "Open GitHub", negative = "Later", onPositive = { Updates.openReleases(this) })
            return
        }
        updateDlg = ui.dialog(t("Update available: %s").format(r.version),
            t("You have %s.").format(Updates.current(this)) + "\n\n" + notes + "\n\n" +
                t("AstraDrop downloads it and Android asks you to install it. Your files and settings stay."),
            positive = "Update now", negative = "Later", onPositive = { downloadUpdate(r) })
    }

    /** Downloads the release's APK with a progress bar, then opens Android's install screen. */
    private fun downloadUpdate(r: Updates.Release) {
        if (Updates.downloading) return
        Updates.cancelNotification(this)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 1000
            progressTintList = android.content.res.ColorStateList.valueOf(p.link)
            progressBackgroundTintList = android.content.res.ColorStateList.valueOf(alpha(p.fg, 0.18f))
        }
        val status = label("Starting…", 13.5f, p.sub)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(status, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 8.dp })
        }
        val dlg = ui.dialog(t("Downloading AstraDrop %s").format(r.version), content = box,
            negative = "Cancel", onNegative = { Updates.cancelDownload() })
        dlg.setCancelable(false)
        Thread({
            val (apk, fail) = Updates.download(this, r) { done, total ->
                main.post {
                    if (total > 0) bar.progress = (done * 1000 / total).toInt().coerceIn(0, 1000)
                    status.text = if (total > 0) "%.1f / %.1f MB".format(done / 1e6, total / 1e6) else "%.1f MB".format(done / 1e6)
                }
            }
            main.post {
                runCatching { dlg.dismiss() }
                if (isFinishing || isDestroyed) return@post
                when {
                    apk != null -> if (!Updates.install(this, apk)) updateFailed(t("Couldn't open the installer."))
                    fail == Updates.Fail.CANCELLED -> {}
                    fail == Updates.Fail.CORRUPT -> updateFailed(t("The download was damaged. Try again."))
                    fail == Updates.Fail.WRONG_APP -> updateFailed(t("That file isn't a newer AstraDrop."))
                    else -> updateFailed(t("Couldn't download the update. Check your internet connection."))
                }
            }
        }, "update-download").start()
    }

    /** Settings → Security → Trusted devices: each remembered phone/browser and Quick Share sender, forgettable one by one. */
    private fun showTrustedDevices() {
        fun refreshBtn() { forgetTrustedBtn?.visibility = if (Devices.hasTrusted(this)) View.VISIBLE else View.GONE }
        val entries = Devices.trustedEntries(this)
        if (entries.isEmpty()) { refreshBtn(); return }
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val dlg = ui.dialog(t("Trusted devices"), content = box, positive = "Done", negative = "Forget all", onNegative = {
            Devices.forgetTrusted(this)
            refreshBtn()
            toast("Trusted devices forgotten")
        })
        entries.forEachIndexed { i, e ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(this).apply {
                text = e.label
                textSize = 15f
                setTextColor(p.fg)
                typeface = fontMedium
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            col.addView(label(when {
                e.push -> "Gets a notification when you send"
                else -> "Joins the iPhone page without a tap"
            }, 12.5f, p.sub))
            row.addView(col, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(smallPill("Forget") {
                Devices.forgetOne(this, e)
                box.removeView(row)
                refreshBtn()
                if (box.childCount == 0) dlg.dismiss()
            }, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 10.dp })
            box.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (i > 0) topMargin = 12.dp })
        }
    }

    private fun updateFailed(msg: String) {
        ui.dialog(t("Updates"), msg, positive = "Open GitHub", negative = "Close", onPositive = { Updates.openReleases(this) })
    }

    // ================================================================== pinned title (from SolCube)

    /**
     * Pinned title above a scrolling body over [GlassBackdrop]; SolCube's pinnedBackdropLayout.
     * Child order is fixed as [GlassBackdrop, scrollWrap, titleView] so [LiquidGlass] finds the backdrop.
     */
    private fun pinnedBackdropLayout(
        titleView: TextView,
        body: android.view.ViewGroup,
        titleLeftPx: Int,
        titleTopPx: Int,
        titleBottomGapPx: Int,
        bodySidePadPx: Int,
        bodyBottomPadPx: Int,
        blurBelowTitlePx: Int,
        fadeBelowTitlePx: Int,
        liftPx: Int,
        liftStartPx: Int,
        liftSpanPx: Int,
        container: FrameLayout = FrameLayout(this),
        onScrollChange: () -> Unit = {},
        onLayersReady: (GlassBackdrop, View) -> Unit = { _, _ -> },
        onBottomInset: (Int) -> Unit = {},
    ): FrameLayout {
        titleView.measure(
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        var titleH = titleView.measuredHeight
        var topInset = 0
        var bottomInset = 0
        var lastKey = ""
        var headerBlur: RenderEffect? = null
        var appliedBlur: RenderEffect? = null
        var targetLiftY = 0f
        var currentLiftY = 0f
        var liftAnimRunning = false
        var liftLastNs = 0L

        val liftFrame = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                if (!liftAnimRunning || !titleView.isAttachedToWindow) {
                    liftAnimRunning = false
                    return
                }
                if (liftLastNs == 0L) liftLastNs = now
                val dt = ((now - liftLastNs) / 1e9f).coerceIn(0.001f, 0.05f)
                liftLastNs = now
                val diff = targetLiftY - currentLiftY
                if (kotlin.math.abs(diff) < 0.15f) {
                    currentLiftY = targetLiftY
                    titleView.translationY = currentLiftY
                    liftAnimRunning = false
                } else {
                    currentLiftY += diff * (1f - kotlin.math.exp(-dt * 5.0f))
                    titleView.translationY = currentLiftY
                    android.view.Choreographer.getInstance().postFrameCallback(this)
                }
            }
        }
        titleView.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                liftAnimRunning = false
                android.view.Choreographer.getInstance().removeFrameCallback(liftFrame)
            }
        })

        val bd = GlassBackdrop(this)
        val scroll = BounceScrollView(this).also { scrollView = it }.apply {
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            addView(body)
        }
        val scrollWrap = HeaderBlurFrame(this).apply {
            clipChildren = false
            clipToPadding = false
            addView(scroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
        val titleLp = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = titleLeftPx
            topMargin = titleTopPx
        }

        fun syncLayout() {
            body.setPadding(bodySidePadPx, topInset + titleTopPx + titleH + titleBottomGapPx, bodySidePadPx, bodyBottomPadPx + bottomInset)
            val wantTop = topInset + titleTopPx
            if (titleLp.topMargin != wantTop) {
                titleLp.topMargin = wantTop
                titleView.layoutParams = titleLp
            }
            val key = "$topInset:$bottomInset:$titleH:${Lite.on}"
            if (key != lastKey) {
                lastKey = key
                val liftedBottom = (topInset + titleTopPx - liftPx + titleH).toFloat()
                val yTop = (topInset + 4.dp).toFloat()
                val yEnd = liftedBottom + blurBelowTitlePx
                headerBlur = buildHeaderBlurEffect(yTop, yEnd, liftedBottom + fadeBelowTitlePx)
                scrollWrap.stripBottom = kotlin.math.ceil(yEnd).toInt()
                if (scroll.scrollY > 0) {
                    appliedBlur = headerBlur
                    scrollWrap.effect = headerBlur
                }
            }
        }

        syncLayout()
        titleView.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
            val h = bottom - top
            if (h > 0 && h != titleH) {
                titleH = h
                syncLayout()
            }
        }
        scroll.setOnScrollChangeListener { _, _, y, _, _ ->
            bd.setScroll(y, scroll)
            onScrollChange()
            val want = if (y > 0) headerBlur else null
            if (appliedBlur !== want) {
                appliedBlur = want
                scrollWrap.effect = want
            }
            val lu = ((y - liftStartPx).toFloat() / liftSpanPx.coerceAtLeast(1)).coerceIn(0f, 1f)
            val ease = lu * lu * lu * (lu * (lu * 6f - 15f) + 10f)
            targetLiftY = -liftPx * ease
            if (!ValueAnimator.areAnimatorsEnabled()) {
                currentLiftY = targetLiftY
                titleView.translationY = currentLiftY
            } else if (!liftAnimRunning && kotlin.math.abs(targetLiftY - currentLiftY) >= 0.15f) {
                liftAnimRunning = true
                liftLastNs = 0L
                android.view.Choreographer.getInstance().postFrameCallback(liftFrame)
            }
        }

        onLayersReady(bd, scrollWrap)
        return container.apply {
            addView(bd, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(scrollWrap, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(titleView, titleLp)
            setOnApplyWindowInsetsListener { _, insets ->
                val sys = insets.getInsets(android.view.WindowInsets.Type.systemBars())
                val ime = insets.getInsets(android.view.WindowInsets.Type.ime())
                val t = sys.top
                val b = maxOf(sys.bottom, ime.bottom)
                if (t != topInset || b != bottomInset) {
                    topInset = t
                    bottomInset = b
                    syncLayout()
                    onBottomInset(b)
                }
                insets
            }
        }
    }

    /** SolCube's header blur: sharp at the page, three blur bands getting stronger toward the top. */
    private fun buildHeaderBlurEffect(yTop: Float, yEnd: Float, fadeStart: Float): RenderEffect {
        val d = resources.displayMetrics.density
        val dark = isDark()
        val vr = if (dark) 0x12 / 255f else 0.957f
        val vg = if (dark) 0x0D / 255f else 0.933f
        val vb = if (dark) 0x07 / 255f else 0.902f
        val lite = Lite.on
        fun bandMask(band: Float): RenderEffect {
            val sh = RuntimeShader(HEADER_BLUR_MASK_SRC).apply {
                setFloatUniform("yTop", yTop)
                setFloatUniform("yEnd", yEnd)
                setFloatUniform("fadeStart", fadeStart)
                setFloatUniform("band", band)
                setFloatUniform("passes", if (lite) 1f else 3f)
                setFloatUniform("veil", vr, vg, vb)
            }
            return RenderEffect.createRuntimeShaderEffect(sh, "src")
        }
        val b0 = bandMask(0f)
        if (lite) return RenderEffect.createBlendModeEffect(b0,
            RenderEffect.createChainEffect(bandMask(1f), RenderEffect.createBlurEffect(20f * d, 20f * d, Shader.TileMode.CLAMP)), BlendMode.PLUS)
        val b1 = RenderEffect.createChainEffect(bandMask(1f), RenderEffect.createBlurEffect(5.5f * d, 5.5f * d, Shader.TileMode.CLAMP))
        val b2 = RenderEffect.createChainEffect(bandMask(2f), RenderEffect.createBlurEffect(11.5f * d, 11.5f * d, Shader.TileMode.CLAMP))
        val b3 = RenderEffect.createChainEffect(bandMask(3f), RenderEffect.createBlurEffect(18f * d, 18f * d, Shader.TileMode.CLAMP))
        val low = RenderEffect.createBlendModeEffect(b0, b1, BlendMode.PLUS)
        val high = RenderEffect.createBlendModeEffect(b2, b3, BlendMode.PLUS)
        return RenderEffect.createBlendModeEffect(low, high, BlendMode.PLUS)
    }

    // ================================================================== tiles & grid

    /** Supports gallery-style swipe-down / drag range selection across grid tiles when [compressSelecting] is active. */
    private inner class SelectableGrid : LinearLayout(this@MainActivity) {
        private val slop = android.view.ViewConfiguration.get(context).scaledTouchSlop.toFloat()
        private var downX = 0f
        private var downY = 0f
        private var lastRawX = 0f
        private var lastRawY = 0f
        private var downOnBadge = false
        private var dragging = false
        private var anchorIdx = -1
        private var lastIdx = -1
        private var dragSelect = true
        private var before = emptySet<String>()
        private var scrollDy = 0f
        private var scrollPosted = false
        private val loc = IntArray(2)
        private val svLoc = IntArray(2)
        private val barLoc = IntArray(2)

        init {
            orientation = VERTICAL
        }

        private val holdRunnable = Runnable {
            if (compressSelecting && anchorIdx in sendSelectableTiles.indices && !dragging) {
                dragging = true
                performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                parent?.requestDisallowInterceptTouchEvent(true)
                applyRange(anchorIdx)
            }
        }

        private val scrollTick = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(now: Long) {
                scrollPosted = false
                if (!dragging || scrollDy == 0f || !isAttachedToWindow) return
                val prevY = scrollView.scrollY
                scrollView.scrollBy(0, scrollDy.toInt())
                if (scrollView.scrollY != prevY) {
                    val idx = tileIndexAt(lastRawX, lastRawY, clamp = true)
                    if (idx >= 0) applyRange(idx)
                }
                scrollPosted = true
                android.view.Choreographer.getInstance().postFrameCallback(this)
            }
        }

        private fun tileIndexAt(rawX: Float, rawY: Float, clamp: Boolean): Int {
            if (sendSelectableTiles.isEmpty()) return -1
            val gap = 6.dp
            var firstTop = Int.MAX_VALUE
            var lastBottom = Int.MIN_VALUE
            var bestIdx = -1
            var bestDist = Float.MAX_VALUE
            for (i in sendSelectableTiles.indices) {
                val v = sendSelectableTiles[i].view
                v.getLocationOnScreen(loc)
                val l = loc[0]
                val t = loc[1]
                val r = l + v.width
                val b = t + v.height
                if (t < firstTop) firstTop = t
                if (b > lastBottom) lastBottom = b
                if (rawX >= l - gap && rawX <= r + gap && rawY >= t - gap && rawY <= b + gap) {
                    return i
                }
                if (clamp) {
                    val cx = (l + r) * 0.5f
                    val cy = (t + b) * 0.5f
                    val d2 = (rawX - cx) * (rawX - cx) + (rawY - cy) * (rawY - cy)
                    if (d2 < bestDist) {
                        bestDist = d2
                        bestIdx = i
                    }
                }
            }
            if (!clamp) return -1
            if (rawY < firstTop) return 0
            if (rawY > lastBottom) return sendSelectableTiles.lastIndex
            return bestIdx
        }

        private fun applyRange(curIdx: Int) {
            if (anchorIdx < 0 || curIdx < 0 || curIdx == lastIdx) return
            lastIdx = curIdx
            val lo = minOf(anchorIdx, curIdx)
            val hi = maxOf(anchorIdx, curIdx)
            for (i in sendSelectableTiles.indices) {
                val st = sendSelectableTiles[i]
                val want = if (i in lo..hi) dragSelect else (st.id in before)
                val had = st.id in compressSelected
                if (want != had) {
                    if (want) compressSelected.add(st.id) else compressSelected.remove(st.id)
                    styleSelectTile(st, want)
                }
            }
            updateSelectionUi()
        }

        private fun updateAutoScroll(rawY: Float) {
            scrollView.getLocationOnScreen(svLoc)
            val topZone = svLoc[1] + 110.dp.toFloat()
            val bar = selectFloatingBar
            val botEdge = if (bar != null && bar.visibility == View.VISIBLE && bar.height > 0) {
                bar.getLocationOnScreen(barLoc)
                barLoc[1].toFloat()
            } else {
                (svLoc[1] + scrollView.height).toFloat()
            }
            val botZone = botEdge - 90.dp.toFloat()
            scrollDy = when {
                rawY < topZone -> -(((topZone - rawY) / 90.dp) * 18.dp).coerceIn(3f, 18.dp.toFloat())
                rawY > botZone -> (((rawY - botZone) / 90.dp) * 18.dp).coerceIn(3f, 18.dp.toFloat())
                else -> 0f
            }
            if (scrollDy != 0f && !scrollPosted) {
                scrollPosted = true
                android.view.Choreographer.getInstance().postFrameCallback(scrollTick)
            }
        }

        private fun stopDrag() {
            removeCallbacks(holdRunnable)
            dragging = false
            scrollDy = 0f
            if (scrollPosted) {
                scrollPosted = false
                android.view.Choreographer.getInstance().removeFrameCallback(scrollTick)
            }
            parent?.requestDisallowInterceptTouchEvent(false)
        }

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (!compressSelecting || sendSelectableTiles.isEmpty()) return super.onInterceptTouchEvent(ev)
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    downX = ev.x; downY = ev.y; lastRawX = ev.rawX; lastRawY = ev.rawY
                    dragging = false; lastIdx = -1; downOnBadge = false
                    anchorIdx = tileIndexAt(ev.rawX, ev.rawY, clamp = false)
                    if (anchorIdx in sendSelectableTiles.indices) {
                        val st = sendSelectableTiles[anchorIdx]
                        st.view.getLocationOnScreen(loc)
                        downOnBadge = ev.rawX >= loc[0] + st.view.width - 48.dp && ev.rawY <= loc[1] + 48.dp
                        before = compressSelected.toHashSet()
                        dragSelect = st.id !in before
                        postDelayed(holdRunnable, 220L)
                    }
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (dragging) return true
                    if (anchorIdx in sendSelectableTiles.indices) {
                        val dx = kotlin.math.abs(ev.x - downX)
                        val dy = kotlin.math.abs(ev.y - downY)
                        if ((downOnBadge && (dx > slop * 0.7f || dy > slop * 0.7f)) || (dx > slop && dx >= dy * 0.65f)) {
                            removeCallbacks(holdRunnable)
                            dragging = true
                            parent?.requestDisallowInterceptTouchEvent(true)
                            applyRange(anchorIdx)
                            return true
                        }
                        if (dx > slop || dy > slop) removeCallbacks(holdRunnable)
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> stopDrag()
            }
            return super.onInterceptTouchEvent(ev)
        }

        @android.annotation.SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (!dragging) return super.onTouchEvent(ev)
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    lastRawX = ev.rawX; lastRawY = ev.rawY
                    val idx = tileIndexAt(ev.rawX, ev.rawY, clamp = true)
                    if (idx >= 0) applyRange(idx)
                    updateAutoScroll(ev.rawY)
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> stopDrag()
            }
            return true
        }

        override fun onDetachedFromWindow() {
            stopDrag()
            super.onDetachedFromWindow()
        }
    }

    private fun fillGrid(grid: LinearLayout, tiles: List<View>) {
        grid.removeAllViews()
        val cols = 3
        tiles.chunked(cols).forEachIndexed { r, rowTiles ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for (i in 0 until cols) {
                val v = rowTiles.getOrNull(i) ?: View(this)
                row.addView(v, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = 8.dp })
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { if (r > 0) topMargin = 8.dp })
        }
    }

    /** "5.8 MB" style size, in the same 1000-based units the phone's own apps use. */
    private fun fmtBytes(b: Long): String = when {
        b < 1000 -> "$b B"
        b < 1_000_000 -> String.format(Locale.US, "%.0f KB", b / 1e3)
        b < 1_000_000_000 -> String.format(Locale.US, if (b < 10_000_000) "%.1f MB" else "%.0f MB", b / 1e6)
        else -> String.format(Locale.US, "%.2f GB", b / 1e9)
    }

    private fun mediaTile(
        uri: Uri, mime: String, name: String, onRemove: (() -> Unit)?,
        rawId: String? = null, size: Long = -1,
        selectable: Boolean = false, selected: Boolean = false, dimmed: Boolean = false,
        compressed: Boolean = false,
        onBindSelect: ((SquareFrame, TextView?) -> Unit)? = null,
        onClick: () -> Unit,
    ): View {
        val tile = SquareFrame(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14.dp * ROUND
                setColor(p.tile)
                setStroke(if (selected) 2.dp else 1.dp, if (selected) p.link else p.stroke)
            }
            clipToOutline = true
            foreground = ripple(null, 14.dp)
            if (dimmed) alpha = 0.42f
            setOnClickListener { onClick() }
        }
        tile.addView(label(name.substringAfterLast('.', "file").take(4).uppercase(), 13f, p.sub, bold = true).apply {
            gravity = Gravity.CENTER
        }, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        val img = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        tile.addView(img, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        var badge: TextView? = null
        if (mime.startsWith("video/")) {
            badge = label("▶", 10.5f, Color.WHITE, bold = true).apply {
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                background = rounded(Color.argb(150, 0, 0, 0), 10.dp)
                setPadding(6.dp, 2.dp, 6.dp, 2.dp)
            }
            tile.addView(badge, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.TOP or Gravity.START).apply {
                setMargins(6.dp, 6.dp, 36.dp, 0)
            })
        }
        var szLabel: TextView? = null
        if (rawId != null && (RawConverter.progress(rawId) != null || Compressor.progressAny(rawId) != null)) {
            tile.addView(ConvertBar(this, rawId, p.link), FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        } else if (size >= 0) {
            szLabel = label(if (compressed) "✓ " + fmtBytes(size) else fmtBytes(size), 10.5f, Color.WHITE, bold = true).apply {
                maxLines = 1
                background = rounded(if (compressed) Color.argb(185, 22, 82, 46) else Color.argb(150, 0, 0, 0), 10.dp)
                setPadding(6.dp, 2.dp, 6.dp, 2.dp)
            }
            tile.addView(szLabel, FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.END).apply {
                setMargins(6.dp, 0, 6.dp, 6.dp)
            })
        }
        thumbs.load(uri, mime, img) { ms, vt ->
            badge?.text = if (ms >= 0) "▶ ${fmtDuration(ms)}" else "▶"
            if (vt.isNotEmpty() && !compressed) {
                if (szLabel != null && size >= 0) szLabel.text = "$vt · ${fmtBytes(size)}"
                else if (badge != null) badge.text = "${badge.text} · $vt"
            }
        }

        if (selectable) {
            val check = label(if (selected) "✓" else "", 13f, Color.WHITE, bold = true).apply {
                gravity = Gravity.CENTER
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (selected) p.link else Color.argb(110, 0, 0, 0))
                    if (!selected) setStroke(2.dp, Color.WHITE)
                }
            }
            tile.addView(check, FrameLayout.LayoutParams(24.dp, 24.dp, Gravity.TOP or Gravity.END).apply { setMargins(0, 6.dp, 6.dp, 0) })
            onBindSelect?.invoke(tile, check)
        } else if (onRemove != null) {
            val x = label("✕", 12f, Color.WHITE, bold = true).apply {
                contentDescription = t("Remove")
                gravity = Gravity.CENTER
                background = oval(Color.argb(150, 0, 0, 0))
                setOnClickListener { onRemove() }
            }
            tile.addView(x, FrameLayout.LayoutParams(26.dp, 26.dp, Gravity.TOP or Gravity.END).apply { setMargins(0, 6.dp, 6.dp, 0) })
        }
        return tile
    }

    private fun addTile(what: String, onClick: (View) -> Unit): View {
        val tile = SquareFrame(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = 14.dp * ROUND
                setStroke(2.dp, alpha(p.link, 0.6f), 6.dp.toFloat(), 4.dp.toFloat())
                setColor(p.tile)
            }
            foreground = ripple(null, 14.dp)
            setOnClickListener { onClick(it) }
        }
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
        col.addView(label("+", 30f, p.link).apply { gravity = Gravity.CENTER })
        col.addView(label(what, 13f, p.link, bold = true).apply { gravity = Gravity.CENTER; maxLines = 2; setPadding(6.dp, 0, 6.dp, 0) })
        tile.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        return tile
    }

    // ================================================================== small widgets

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        clipChildren = false
        clipToPadding = false
        background = glass(24.dp, level = 0)
        setPadding(18.dp, 18.dp, 18.dp, 18.dp)
    }

    private fun topCard() = card().apply {
        background = LiquidGlass(24.dp.toFloat(), isDark(), resources.displayMetrics.density, level = 0, topRadius = 36.dp.toFloat())
    }

    /** Liquid glass pane (see LiquidGlass): [level] 0 on the wallpaper, 1 inside a card. Null tint = clear glass. */
    private fun glass(radius: Int, tint: Int? = null, level: Int = 1): Drawable =
        LiquidGlass(radius.toFloat(), isDark(), resources.displayMetrics.density, level = level, tint = tint)

    /** Filled buttons: champagne-gold glass with a gold rim and halo by night, ink glass by day. */
    private fun accentGradient(radius: Int): Drawable =
        LiquidGlass(radius.toFloat(), isDark(), resources.displayMetrics.density, level = 1,
            tint = p.fill, shine = p.fillShine, shadow = p.halo == 0, halo = p.halo, stroke = p.fillStroke)

    private fun cardParams() = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = 12.dp }

    private fun sectionTitle(t: String) = label(t, 17f, p.fg, bold = true)

    private fun settingsCardTitle(t: String) = label(t, 22f, p.fg, bold = true).apply {
        typeface = fontBold
        letterSpacing = -0.01f
    }

    private fun uiPrefs() = getSharedPreferences("ui", MODE_PRIVATE)

    private inner class ChevronBadgeView(open: Boolean) : View(this) {
        private var arrowAngle = if (open) 180f else 0f
        private var rotAnim: ValueAnimator? = null
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 2.dp.toFloat()
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            color = alpha(p.fg, 0.8f)
        }
        private val path = android.graphics.Path()

        init {
            val dark = isDark()
            val dens = resources.displayMetrics.density
            background = ripple(
                LiquidGlass(
                    15.dp.toFloat(),
                    dark,
                    dens,
                    level = 1,
                    tint = if (dark) Color.argb(26, 255, 255, 255) else Color.argb(70, 255, 255, 255),
                ),
                15.dp,
            )
            elevation = if (dark) 4.dp.toFloat() else 5.dp.toFloat()
            outlineProvider = object : android.view.ViewOutlineProvider() {
                override fun getOutline(v: View, o: android.graphics.Outline) {
                    o.setOval(0, 0, v.width, v.height)
                    o.alpha = 0.99f
                }
            }
            outlineAmbientShadowColor = if (dark) Color.argb(120, 0, 0, 0) else Color.argb(85, 30, 24, 18)
            outlineSpotShadowColor = if (dark) Color.argb(230, 0, 0, 0) else Color.argb(185, 30, 24, 18)
        }

        fun setOpen(open: Boolean, animate: Boolean, duration: Long = 480L) {
            rotAnim?.cancel()
            val target = if (open) 180f else 0f
            if (!animate || arrowAngle == target) {
                arrowAngle = target
                invalidate()
                return
            }
            rotAnim = ValueAnimator.ofFloat(arrowAngle, target).apply {
                this.duration = duration
                interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener {
                    arrowAngle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDraw(canvas: android.graphics.Canvas) {
            val cx = width / 2f
            val cy = height / 2f
            val halfW = 5.5f * resources.displayMetrics.density
            val halfH = 2.75f * resources.displayMetrics.density
            path.reset()
            path.moveTo(cx - halfW, cy - halfH)
            path.lineTo(cx, cy + halfH)
            path.lineTo(cx + halfW, cy - halfH)
            canvas.save()
            canvas.rotate(arrowAngle, cx, cy)
            canvas.drawPath(path, paint)
            canvas.restore()
        }
    }

    private fun chevronBadge(open: Boolean) = ChevronBadgeView(open)

    private fun makeCollapsible(
        key: String,
        card: LinearLayout,
        headerClickTargets: List<View>,
        chevron: ChevronBadgeView,
        body: LinearLayout,
        defaultOpen: Boolean = false,
    ) {
        var open = uiPrefs().getBoolean("open_$key", defaultOpen)
        val restClipChildren = false
        val restClipToPadding = false
        val initLp = body.layoutParams as? LinearLayout.LayoutParams
        val restTopMargin = initLp?.topMargin ?: 0
        val restBottomMargin = initLp?.bottomMargin ?: 0
        body.visibility = if (open) View.VISIBLE else View.GONE
        chevron.setOpen(open, animate = false)
        var anim: ValueAnimator? = null
        val interp = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)

        val toggleOpen = View.OnClickListener {
            open = !open
            uiPrefs().edit().putBoolean("open_$key", open).apply()
            anim?.cancel()
            val dur = if (open) 480L else 420L
            chevron.setOpen(open, animate = true, duration = dur)
            val lp = (body.layoutParams as? LinearLayout.LayoutParams)
                ?: LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).also { body.layoutParams = it }
            val availW = (card.width - card.paddingLeft - card.paddingRight - lp.leftMargin - lp.rightMargin).coerceAtLeast(0)
            if (availW <= 0) {
                body.visibility = if (open) View.VISIBLE else View.GONE
                lp.height = WRAP_CONTENT
                lp.topMargin = restTopMargin
                lp.bottomMargin = restBottomMargin
                body.alpha = 1f
                body.clipChildren = restClipChildren
                body.clipToPadding = restClipToPadding
                return@OnClickListener
            }

            fun restoreAndFinish(visible: Boolean) {
                body.visibility = if (visible) View.VISIBLE else View.GONE
                lp.height = WRAP_CONTENT
                lp.topMargin = restTopMargin
                lp.bottomMargin = restBottomMargin
                body.alpha = 1f
                body.clipChildren = restClipChildren
                body.clipToPadding = restClipToPadding
                body.requestLayout()
                navPill?.invalidateBackdrop()
                selectFloatingBar?.invalidateBackdrop()
                anim = null
            }

            if (open) {
                val startH = if (body.visibility == View.GONE) 0 else body.height
                lp.height = WRAP_CONTENT
                body.measure(
                    View.MeasureSpec.makeMeasureSpec(availW, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
                )
                val targetH = body.measuredHeight
                if (targetH <= 0) {
                    restoreAndFinish(visible = true)
                    return@OnClickListener
                }
                body.clipChildren = true
                body.clipToPadding = false
                val startFrac = (startH.toFloat() / targetH).coerceIn(0f, 1f)
                lp.height = startH
                lp.topMargin = (restTopMargin * startFrac).toInt()
                lp.bottomMargin = (restBottomMargin * startFrac).toInt()
                body.alpha = startFrac
                body.visibility = View.VISIBLE
                body.requestLayout()

                val sv = if (::scrollView.isInitialized) scrollView else null
                var startScrollY = 0
                var targetScrollY = 0
                var autoScroll = false
                var lastAutoY = 0
                if (sv != null && sv.height > 0 && sv.childCount > 0) {
                    val content = sv.getChildAt(0)
                    var cardTop = 0
                    var cur: View? = card
                    while (cur != null && cur !== content) {
                        cardTop += cur.top
                        cur = cur.parent as? View
                    }
                    startScrollY = sv.scrollY
                    val safeTop = (content.paddingTop.takeIf { it > 0 } ?: 96.dp) + 8.dp
                    val pillLp = navPill?.layoutParams as? FrameLayout.LayoutParams
                    val safeBottom = (navPill?.height?.takeIf { it > 0 } ?: 56.dp) + (pillLp?.bottomMargin ?: 14.dp) + 28.dp
                    val expandedCardBottom = cardTop + (card.height - startH + targetH + restTopMargin + restBottomMargin)
                    val fitBottomY = expandedCardBottom - (sv.height - safeBottom)
                    val headerTopY = cardTop - safeTop
                    targetScrollY = minOf(fitBottomY, headerTopY).coerceAtLeast(startScrollY)
                    autoScroll = targetScrollY > startScrollY
                    lastAutoY = startScrollY
                }

                var cancelled = false
                anim = ValueAnimator.ofInt(startH, targetH).apply {
                    duration = dur
                    interpolator = interp
                    addUpdateListener { a ->
                        val h = a.animatedValue as Int
                        val frac = (h.toFloat() / targetH).coerceIn(0f, 1f)
                        lp.height = h
                        lp.topMargin = (restTopMargin * frac).toInt()
                        lp.bottomMargin = (restBottomMargin * frac).toInt()
                        body.alpha = frac
                        body.requestLayout()
                        if (autoScroll && sv != null) {
                            if (kotlin.math.abs(sv.scrollY - lastAutoY) > 16.dp) {
                                autoScroll = false
                            } else {
                                val wantY = (startScrollY + (targetScrollY - startScrollY) * frac).toInt()
                                sv.scrollTo(0, wantY)
                                lastAutoY = sv.scrollY
                            }
                        }
                        navPill?.invalidateBackdrop()
                        selectFloatingBar?.invalidateBackdrop()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (!cancelled) {
                                restoreAndFinish(visible = true)
                                if (autoScroll && sv != null) {
                                    sv.post {
                                        if (sv.scrollY < targetScrollY) sv.smoothScrollTo(0, targetScrollY)
                                    }
                                }
                            }
                        }
                    })
                    start()
                }
            } else {
                val startH = if (body.visibility == View.GONE) 0 else body.height
                if (startH <= 0) {
                    restoreAndFinish(visible = false)
                    return@OnClickListener
                }
                body.clipChildren = true
                body.clipToPadding = false
                var cancelled = false
                anim = ValueAnimator.ofInt(startH, 0).apply {
                    duration = dur
                    interpolator = interp
                    addUpdateListener { a ->
                        val h = a.animatedValue as Int
                        val frac = (h.toFloat() / startH).coerceIn(0f, 1f)
                        lp.height = h
                        lp.topMargin = (restTopMargin * frac).toInt()
                        lp.bottomMargin = (restBottomMargin * frac).toInt()
                        body.alpha = frac
                        body.requestLayout()
                        navPill?.invalidateBackdrop()
                        selectFloatingBar?.invalidateBackdrop()
                    }
                    addListener(object : android.animation.AnimatorListenerAdapter() {
                        override fun onAnimationCancel(animation: android.animation.Animator) { cancelled = true }
                        override fun onAnimationEnd(animation: android.animation.Animator) {
                            if (!cancelled) restoreAndFinish(visible = false)
                        }
                    })
                    start()
                }
            }
        }
        chevron.setOnClickListener(toggleOpen)
        headerClickTargets.forEach { it.setOnClickListener(toggleOpen) }
    }

    private val settingRefresh = mutableListOf<() -> Unit>()

    /** A settings line: name on the left, current value in a glass pill on the right. */
    private fun settingRow(name: String, value: () -> String, onClick: () -> Unit): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            clipChildren = false; clipToPadding = false
        }
        row.addView(label(name, 15f, p.fg, bold = true).apply { setLineSpacing(0f, 1.1f) }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val v = smallPill(value()) { onClick() }.apply {
            minimumHeight = 34.dp
            maxWidth = (resources.displayMetrics.widthPixels * 0.48f).toInt()
        }
        row.addView(v, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { leftMargin = 10.dp })
        settingRefresh += { val s = value(); if (v.text.toString() != s) v.text = s }
        return row
    }

    private fun idleName(m: Int) = if (m == 0) t("Never") else if (m < 60) t("After %d min").format(m) else t("After 1 hour")

    /** A text in the app's language (English text is the key, see I18n). */
    private fun label(t: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        text = I18n.t(t)
        textSize = size
        setTextColor(color)
        typeface = if (bold) fontMedium else fontRegular
    }

    /**
     * SolCube's chevron (ChevronBadgeView): a stroked V that turns over when its menu opens and
     * back when it closes, with the same 480 ms curve.
     */
    private inner class ArrowDrawable : Drawable() {
        private var angle = 0f
        private var anim: ValueAnimator? = null
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
            strokeWidth = 1.8f * resources.displayMetrics.density
            strokeCap = android.graphics.Paint.Cap.ROUND
            strokeJoin = android.graphics.Paint.Join.ROUND
            color = p.link
        }
        private val path = android.graphics.Path()

        fun setOpen(open: Boolean) {
            anim?.cancel()
            val target = if (open) 180f else 0f
            if (angle == target) return
            anim = ValueAnimator.ofFloat(angle, target).apply {
                duration = 480L
                interpolator = android.view.animation.PathInterpolator(0.2f, 0f, 0f, 1f)
                addUpdateListener { angle = it.animatedValue as Float; invalidateSelf() }
                start()
            }
        }

        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            val cx = b.exactCenterX()
            val cy = b.exactCenterY()
            val d = resources.displayMetrics.density
            val hw = 4.5f * d
            val hh = 2.25f * d
            path.reset()
            path.moveTo(cx - hw, cy - hh)
            path.lineTo(cx, cy + hh)
            path.lineTo(cx + hw, cy - hh)
            canvas.save()
            canvas.rotate(angle, cx, cy)
            canvas.drawPath(path, paint)
            canvas.restore()
        }

        override fun getIntrinsicWidth() = (12 * resources.displayMetrics.density).toInt()
        override fun getIntrinsicHeight() = (12 * resources.displayMetrics.density).toInt()
        override fun setAlpha(alpha: Int) { paint.alpha = alpha }
        override fun setColorFilter(colorFilter: android.graphics.ColorFilter?) { paint.colorFilter = colorFilter }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    private fun TextView.withArrow(a: ArrowDrawable) {
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null, a, null)
        compoundDrawablePadding = 6.dp
        setPadding(14.dp, 7.dp, 11.dp, 7.dp)
    }

    /** Small glass pill with an amber label. */
    private fun smallPill(t: String, onClick: () -> Unit) = label(t, 13.5f, p.link, bold = true).apply {
        gravity = Gravity.CENTER
        maxLines = 2
        setLineSpacing(0f, 1.08f)
        minimumHeight = 32.dp
        setPadding(14.dp, 7.dp, 14.dp, 7.dp)
        background = ripple(glass(16.dp), 16.dp)
        setOnClickListener { onClick() }
    }

    /** Equal-width pills sharing a row; tight side padding so the longest label still fits. */
    private fun rowPillParams(first: Boolean = false) =
        LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply { if (!first) leftMargin = 8.dp }

    private fun pillParams(first: Boolean = false) =
        LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { if (!first) leftMargin = 8.dp }

    private fun field(hint: String) = EditText(this).apply {
        this.hint = hint
        setSingleLine()
        gravity = Gravity.CENTER_VERTICAL
        minHeight = 48.dp
        textSize = 15f
        setTextColor(p.fg)
        setHintTextColor(p.sub)
        typeface = fontRegular
        background = ui.fieldGlass(14)
        setPadding(14.dp, 12.dp, 14.dp, 12.dp)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        cornerRadius = radius * ROUND
        setColor(color)
    }

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun ripple(content: Drawable?, radius: Int) =
        RippleDrawable(ColorStateList.valueOf(alpha(p.fg, 0.12f)), content, rounded(Color.WHITE, radius))

    private fun alpha(color: Int, a: Float) =
        Color.argb((a * 255).toInt(), Color.red(color), Color.green(color), Color.blue(color))

    private fun fmtDuration(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }

    private fun toast(t: String) = Toast.makeText(this, I18n.t(t), Toast.LENGTH_SHORT).show()

    private val Int.dp: Int get() = (this * resources.displayMetrics.density).toInt()

    // ================================================================== theme

    private fun isDark() = Look.isDark(this)

    private fun styleSystemBars() = ui.styleBars(this)

    companion object {
        private const val RECV_SHOWN = 9
        private const val REQ_MEDIA = 1
        private const val REQ_FILES = 2
        private const val REQ_FOLDER = 3
        private const val REQ_QS_PERMS = 22
        const val ACTION_QUICK = "dev.astradrop.QUICK"
        /** The "<device> wants to send you files" notification: start sharing, nothing else. */
        const val ACTION_WAKE = "dev.astradrop.WAKE"
        private const val HEADER_BLUR_MASK_SRC = """
uniform shader src;
uniform float yTop;
uniform float yEnd;
uniform float fadeStart;
uniform float band;
uniform float passes;
uniform float3 veil;

half4 main(float2 fc) {
    float u = clamp((yEnd - fc.y) / max(yEnd - yTop, 1.0), 0.0, 1.0);
    float t = u * (0.85 + 0.15 * u);
    float s = t * 3.0;
    float w = 0.0;
    if (passes < 1.5) {
        // one blur pass (Lite): sharp (band 0) turning quickly into the single blurred copy (band 1)
        float tl = clamp(t * 2.0, 0.0, 1.0);
        w = band < 0.5 ? 1.0 - tl : tl;
    } else if (band < 0.5) {
        w = clamp(1.0 - s, 0.0, 1.0);
    } else if (band < 1.5) {
        w = max(0.0, 1.0 - abs(s - 1.0));
    } else if (band < 2.5) {
        w = max(0.0, 1.0 - abs(s - 2.0));
    } else {
        w = clamp(s - 2.0, 0.0, 1.0);
    }
    if (w <= 0.0) return half4(0.0);
    half4 c = src.eval(fc);
    float fu = clamp((fadeStart - fc.y) / max(fadeStart, 1.0), 0.0, 1.0);
    float soft = 0.25 * fu * fu * (3.0 - 2.0 * fu);
    // Lite has no strong blur to hide the page under the title: fade it into the background instead
    if (passes < 1.5) { float lu = clamp(u * 1.6, 0.0, 1.0); soft = 0.6 * lu * lu * (3.0 - 2.0 * lu); }
    half3 rgb = mix(c.rgb, half3(veil) * c.a, half(soft));
    return half4(rgb, c.a) * half(w);
}
"""
    }
}

/** A FrameLayout that is always as tall as it is wide. */
class SquareFrame(context: Context) : FrameLayout(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, widthMeasureSpec)
    }
}
