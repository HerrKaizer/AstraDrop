package dev.astradrop.quickshare

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.AdvertisingSet
import android.bluetooth.le.AdvertisingSetCallback
import android.bluetooth.le.AdvertisingSetParameters
import android.bluetooth.le.BluetoothLeAdvertiser
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import dev.astradrop.Compressor
import dev.astradrop.DeviceDb
import dev.astradrop.DirectShare
import dev.astradrop.DeviceNamePref
import dev.astradrop.Devices
import dev.astradrop.I18n
import dev.astradrop.Notices
import dev.astradrop.RawConverter
import dev.astradrop.ShareState
import dev.astradrop.SharedItem
import dev.astradrop.SharedText
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Foreground-only Google Quick Share engine (mDNS discovery/advertising, BLE trigger pulse,
 * TCP send & receive). Starts only while AstraDrop is open on the Android tab and tears down
 * completely when leaving the tab or backgrounding the app.
 */
class QsEngine(
    context: Context,
    private val onStateChanged: () -> Unit,
) {
    enum class Direction { SEND, RECEIVE }

    enum class NetworkKind { WIFI, HOTSPOT, NONE }

    data class QsPeer(
        val endpointId: String,
        val name: String,
        val deviceType: Int,
        val host: String,
        val port: Int,
    )

    data class PendingOffer(
        val id: Long,
        val offer: QsInboundSession.IncomingOffer,
        val respond: (Boolean) -> Unit,
    )

    data class TransferUiState(
        val direction: Direction,
        val peerName: String,
        val pin: String,
        val status: String,
        val doneBytes: Long,
        val totalBytes: Long,
        val currentFile: String,
        val itemIndex: Int = 0,
        val itemCount: Int = 0,
        val bytesPerSec: Long = 0L,
        val etaSec: Int = -1,
        val finished: Boolean = false,
        val error: String? = null,
        val canRetry: Boolean = false,
    )

    private data class LastSendAttempt(
        val peer: QsPeer,
        val itemsSnapshot: List<SharedItem>,
        val textsSnapshot: List<SharedText>,
    )

    private class SpeedTracker {
        private var startMs = 0L
        private var lastMs = 0L
        private var lastBytes = 0L
        private var ewmaBps = 0.0

        fun update(doneBytes: Long, totalBytes: Long, nowMs: Long): Pair<Long, Int> {
            if (doneBytes <= 0L) {
                if (startMs == 0L) { startMs = nowMs; lastMs = nowMs }
                return 0L to -1
            }
            if (startMs == 0L) {
                startMs = nowMs
                lastMs = nowMs
                lastBytes = doneBytes
                return 0L to -1
            }
            val dt = nowMs - lastMs
            if (dt >= 250L && doneBytes > lastBytes) {
                val instant = (doneBytes - lastBytes) * 1000.0 / dt
                ewmaBps = if (ewmaBps <= 0.0) instant else 0.35 * instant + 0.65 * ewmaBps
                lastMs = nowMs
                lastBytes = doneBytes
            } else if (ewmaBps <= 0.0 && nowMs - startMs >= 300L) {
                ewmaBps = doneBytes * 1000.0 / (nowMs - startMs).coerceAtLeast(1L)
            }
            val bps = ewmaBps.toLong().coerceAtLeast(0L)
            val rem = (totalBytes - doneBytes).coerceAtLeast(0L)
            val eta = if (bps > 0L && totalBytes > 0L && rem > 0L) {
                ((rem + bps - 1L) / bps).toInt().coerceAtLeast(1)
            } else if (doneBytes >= totalBytes && totalBytes > 0L) {
                0
            } else {
                -1
            }
            return bps to eta
        }
    }

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val offerIdGen = AtomicLong(1L)
    private val metaIdGen = AtomicLong(1000L)

    @Volatile var active: Boolean = false
        private set
    @Volatile var wifiReady: Boolean = false
        private set
    @Volatile var blePulsing: Boolean = false
        private set
    @Volatile var localDeviceName: String = resolveDeviceName()
        private set
    @Volatile var peers: List<QsPeer> = emptyList()
        private set
    @Volatile var incomingOffer: PendingOffer? = null
        private set
    @Volatile var transfer: TransferUiState? = null
        private set

    /** "Accept all for 10 min": offers are taken without asking until then (elapsedRealtime); 0 = off. */
    @Volatile var acceptAllUntil = 0L
    fun acceptAllLeftMs() = (acceptAllUntil - SystemClock.elapsedRealtime()).coerceAtLeast(0L)

    private val peerMap = ConcurrentHashMap<String, QsPeer>()
    private val serviceCallbacks = ConcurrentHashMap<String, Any>()

    private val nsdSessionGen = AtomicLong(0L)
    private val nsdPool: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "qs-nsd").apply { isDaemon = true }
    }
    private val nsdExecutor: Executor = Executor { r ->
        try {
            nsdPool.execute(r)
        } catch (_: Throwable) {
            // Never throw RejectedExecutionException onto ConnectivityThread
        }
    }

    private var multicastLock: WifiManager.MulticastLock? = null
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null
    private var nsdManager: NsdManager? = null
    private var regListener: NsdManager.RegistrationListener? = null
    private var discListener: NsdManager.DiscoveryListener? = null
    private var bleAdvertiser: BluetoothLeAdvertiser? = null
    private val bleCallbacks = mutableListOf<AdvertiseCallback>()
    private val bleExtCallbacks = mutableListOf<AdvertisingSetCallback>()
    @Volatile private var sendCancelled = false
    @Volatile private var discoveryStoppedWhileBusy = false
    @Volatile private var lastSendAttempt: LastSendAttempt? = null

    @Volatile private var endpointId: String = ""
    @Volatile private var instanceName: String = ""
    @Volatile private var registeredInstanceName: String = ""
    @Volatile private var endpointInfoBytes: ByteArray = ByteArray(0)
    @Volatile private var activeInbound: QsInboundSession? = null
    @Volatile private var activeOutbound: QsOutboundSession? = null
    private val transferLock = Any()

    fun hasWifiPermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) == PackageManager.PERMISSION_GRANTED

    fun hasBlePermission(): Boolean =
        app.checkSelfPermission(Manifest.permission.BLUETOOTH_ADVERTISE) == PackageManager.PERMISSION_GRANTED &&
            app.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    fun isWifiEnabled(): Boolean = runCatching {
        app.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
    }.getOrDefault(false)

    fun isBluetoothEnabled(): Boolean = runCatching {
        app.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true
    }.getOrDefault(false)

    @Synchronized
    fun ensureBleStarted() {
        val now = SystemClock.elapsedRealtime()
        if (active && !blePulsing && now - lastBleTry > 15_000L && hasBlePermission() && isBluetoothEnabled()) {
            lastBleTry = now
            stopBlePulse()
            startBlePulse()
        }
    }

    fun requiredPermissions(): Array<String> = arrayOf(
        Manifest.permission.NEARBY_WIFI_DEVICES,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
    )

    fun hasAllPermissions(): Boolean = hasWifiPermission() && hasBlePermission()

    fun refreshWifiState() {
        val ready = checkWifiConnected()
        if (ready != wifiReady) {
            wifiReady = ready
            notifyUi()
        }
    }

    fun networkKind(): NetworkKind {
        val addrs = ShareState.localAddresses()
        if (addrs.any { it.kind == "Wi-Fi" } || findWifiNetwork() != null) return NetworkKind.WIFI
        if (addrs.any { it.kind == "Hotspot" }) return NetworkKind.HOTSPOT
        return NetworkKind.NONE
    }

    fun hasActiveTransfer(): Boolean =
        synchronized(transferLock) { activeInbound != null || activeOutbound != null } || incomingOffer != null

    @Synchronized
    fun onDeviceNameChanged() {
        val updated = resolveDeviceName()
        if (updated == localDeviceName) return
        localDeviceName = updated
        if (active && !discoveryStoppedWhileBusy) {
            endpointInfoBytes = QsFrames.encodeEndpointInfo(localDeviceName, QsFrames.DEVICE_PHONE)
            val port = serverSocket?.localPort ?: 0
            if (port > 0) {
                stopNsd()
                startNsd(port)
            }
            stopBlePulse()
            startBlePulse()
        }
        notifyUi()
    }

    @Synchronized
    fun refreshPeers() {
        refreshWifiState()
        if (!active) {
            if (hasWifiPermission()) start() else notifyUi()
            return
        }
        peerMap.clear()
        publishPeers()
        restartDiscovery()
        stopBlePulse()
        startBlePulse()
    }

    @Synchronized
    fun start() {
        localDeviceName = resolveDeviceName()
        wifiReady = checkWifiConnected()
        if (active) {
            if (discoveryStoppedWhileBusy) {
                discoveryStoppedWhileBusy = false
                endpointInfoBytes = QsFrames.encodeEndpointInfo(localDeviceName, QsFrames.DEVICE_PHONE)
                val port = serverSocket?.localPort ?: 0
                if (port > 0) startNsd(port)
                startBlePulse()
            } else {
                ensureBleStarted()
            }
            notifyUi()
            return
        }
        if (!hasWifiPermission()) {
            active = false
            notifyUi()
            return
        }
        active = true
        discoveryStoppedWhileBusy = false
        peerMap.clear()
        peers = emptyList()

        endpointId = QsFrames.randomEndpointId()
        instanceName = QsFrames.encodeInstanceName(endpointId)
        registeredInstanceName = ""
        endpointInfoBytes = QsFrames.encodeEndpointInfo(localDeviceName, QsFrames.DEVICE_PHONE)

        acquireMulticastLock()
        val listenPort = startTcpServer()
        if (listenPort <= 0) {
            stop()
            return
        }
        startNsd(listenPort)
        startBlePulse()
        notifyUi()
    }

    @Synchronized
    fun stop() {
        val wasActive = active
        active = false
        acceptAllUntil = 0L
        discoveryStoppedWhileBusy = false
        blePulsing = false

        stopBlePulse()
        stopNsd()
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null

        activeInbound?.cancel()
        activeInbound = null
        activeOutbound?.cancel()
        activeOutbound = null

        runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        multicastLock = null

        peerMap.clear()
        peers = emptyList()
        incomingOffer = null
        transfer = null
        if (wasActive) notifyUi()
    }

    /**
     * Stops discovery/advertising when leaving the Quick Share tab or backgrounding the app,
     * while allowing any in-flight transfer or incoming offer to finish uninterrupted.
     */
    @Synchronized
    fun stopDiscoveryKeepTransfer() {
        if (!active) return
        if (!hasActiveTransfer()) {
            stop()
            return
        }
        discoveryStoppedWhileBusy = true
        blePulsing = false
        stopBlePulse()
        stopNsd()
        peerMap.clear()
        peers = emptyList()
        notifyUi()
    }

    @Synchronized
    private fun finishDeferredStopIfNeeded() {
        if (!discoveryStoppedWhileBusy || hasActiveTransfer()) return
        discoveryStoppedWhileBusy = false
        active = false
        blePulsing = false
        runCatching { serverSocket?.close() }
        serverSocket = null
        acceptThread?.interrupt()
        acceptThread = null
        runCatching { multicastLock?.let { if (it.isHeld) it.release() } }
        multicastLock = null
        notifyUi()
    }

    fun dismissTransfer() {
        val t = transfer ?: return
        if (t.finished || t.error != null) {
            transfer = null
            notifyUi()
        }
    }

    fun cancelTransfer() {
        sendCancelled = true
        incomingOffer?.let {
            incomingOffer = null
            it.respond(false)
        }
        activeInbound?.cancel()
        activeOutbound?.cancel()
    }

    fun retryLastSend() {
        val last = lastSendAttempt ?: return
        if (hasActiveTransfer() || !active) return
        val currentById = ShareState.items.associateBy { it.id }
        val resolvedItems = last.itemsSnapshot.map { currentById[it.id] ?: it }
        sendTo(last.peer, resolvedItems, last.textsSnapshot)
    }

    fun sendTo(peer: QsPeer, items: List<SharedItem>, texts: List<SharedText>) {
        if (items.isEmpty() && texts.isEmpty()) return
        synchronized(transferLock) {
            if (activeInbound != null || activeOutbound != null) return
            // it moves to the front of AstraDrop's Direct Share row
            Thread({ DirectShare.remember(app, peer.name, peer.deviceType) }, "direct-share").start()
        }
        sendCancelled = false
        lastSendAttempt = LastSendAttempt(peer, items.toList(), texts.toList())
        val totalItems = items.size + texts.size
        val initialStatus = if (items.any { RawConverter.isConverting(it.id) }) {
            I18n.t("Preparing files…")
        } else {
            I18n.t("Connecting to %s…").replace("%s", peer.name)
        }
        transfer = TransferUiState(
            direction = Direction.SEND,
            peerName = peer.name,
            pin = "",
            status = initialStatus,
            doneBytes = 0L,
            totalBytes = 0L,
            currentFile = items.firstOrNull()?.name ?: texts.firstOrNull()?.text.orEmpty(),
            itemIndex = if (totalItems > 0) 1 else 0,
            itemCount = totalItems,
        )
        notifyUi()

        val epId = endpointId.ifEmpty { QsFrames.randomEndpointId() }
        val epInfo = if (endpointInfoBytes.isNotEmpty()) {
            endpointInfoBytes
        } else {
            QsFrames.encodeEndpointInfo(localDeviceName, QsFrames.DEVICE_PHONE)
        }

        Thread({
            val sendFiles = mutableListOf<QsOutboundSession.SendFile>()
            val sendTexts = mutableListOf<QsOutboundSession.SendText>()
            for (rawItem in items) {
                if (sendCancelled || !active) {
                    transfer = null
                    finishDeferredStopIfNeeded()
                    notifyUi()
                    return@Thread
                }
                RawConverter.await(rawItem.id)
                // a photo/video still being compressed (or queued in the batch): send the compressed copy
                while (Compressor.busyWith(rawItem.id) && !sendCancelled && active) {
                    SystemClock.sleep(150)
                }
                if (sendCancelled || !active) {
                    transfer = null
                    finishDeferredStopIfNeeded()
                    notifyUi()
                    return@Thread
                }
                val item =ShareState.items.firstOrNull { it.id == rawItem.id } ?: rawItem
                val size = resolveUriSize(item)
                if (size < 0L) continue
                val parent = if (item.relPath.contains('/')) item.relPath.substringBeforeLast('/') else ""
                val pid = metaIdGen.incrementAndGet()
                val meta = QsFrames.QsFileMeta(
                    id = metaIdGen.incrementAndGet(),
                    payloadId = pid,
                    name = item.name,
                    mime = item.mime,
                    size = size,
                    parentFolder = parent,
                )
                sendFiles += QsOutboundSession.SendFile(meta) {
                    app.contentResolver.openInputStream(item.uri)
                        ?: throw IllegalStateException("Cannot read ${item.name}")
                }
            }
            for (txt in texts) {
                val raw = txt.text.toByteArray(StandardCharsets.UTF_8)
                val pid = metaIdGen.incrementAndGet()
                val meta = QsFrames.QsTextMeta(
                    id = metaIdGen.incrementAndGet(),
                    payloadId = pid,
                    title = txt.text.take(64),
                    size = raw.size.toLong(),
                )
                sendTexts += QsOutboundSession.SendText(meta, txt.text)
            }

            if (sendCancelled) {
                transfer = null
                finishDeferredStopIfNeeded()
                notifyUi()
                return@Thread
            }

            if (sendFiles.isEmpty() && sendTexts.isEmpty()) {
                transfer = TransferUiState(
                    direction = Direction.SEND,
                    peerName = peer.name,
                    pin = "",
                    status = "",
                    doneBytes = 0L,
                    totalBytes = 0L,
                    currentFile = "",
                    finished = true,
                    error = I18n.t("Could not read selected files"),
                    canRetry = true,
                )
                finishDeferredStopIfNeeded()
                notifyUi()
                return@Thread
            }

            if (initialStatus == I18n.t("Preparing files…")) {
                transfer = transfer?.copy(status = I18n.t("Connecting to %s…").replace("%s", peer.name))
                notifyUi()
            }

            val totalBytes = sendFiles.sumOf { it.meta.size } + sendTexts.sumOf { it.meta.size }
            val sendCount = sendFiles.size + sendTexts.size
            var currentPin = ""
            var lastUiMs = 0L
            val speedTracker = SpeedTracker()

            fun runAttempt(target: QsPeer): QsOutboundSession.Outcome {
                val session = QsOutboundSession(
                    host = target.host,
                    port = target.port,
                    localEndpointId = epId,
                    localEndpointInfo = epInfo,
                    files = sendFiles,
                    texts = sendTexts,
                    onPinReady = { pin ->
                        currentPin = pin
                        transfer = TransferUiState(
                            direction = Direction.SEND,
                            peerName = target.name,
                            pin = pin,
                            status = I18n.t("Waiting for %s to accept").replace("%s", target.name),
                            doneBytes = 0L,
                            totalBytes = totalBytes,
                            currentFile = sendFiles.firstOrNull()?.meta?.name ?: sendTexts.firstOrNull()?.meta?.title.orEmpty(),
                            itemIndex = if (sendCount > 0) 1 else 0,
                            itemCount = sendCount,
                        )
                        notifyUi()
                    },
                    onProgressDetail = { done, total, name, idx, count ->
                        val now = SystemClock.elapsedRealtime()
                        if (now - lastUiMs >= 120L || done >= total || idx != transfer?.itemIndex) {
                            lastUiMs = now
                            val (bps, eta) = speedTracker.update(done, total, now)
                            transfer = TransferUiState(
                                direction = Direction.SEND,
                                peerName = target.name,
                                pin = currentPin,
                                status = I18n.t("Sending"),
                                doneBytes = done,
                                totalBytes = total,
                                currentFile = name,
                                itemIndex = idx,
                                itemCount = count,
                                bytesPerSec = bps,
                                etaSec = eta,
                            )
                            notifyUi()
                        }
                    },
                    socketConnector = { h, p, t, onSock -> connectPeerSocket(h, p, t, onSock) },
                )
                synchronized(transferLock) { activeOutbound = session }
                return try {
                    session.run()
                } finally {
                    synchronized(transferLock) {
                        if (activeOutbound === session) activeOutbound = null
                    }
                }
            }

            var targetPeer = peer
            var outcome = runAttempt(targetPeer)
            if (outcome is QsOutboundSession.Outcome.Failed && outcome.preHandshake && !sendCancelled && active && !discoveryStoppedWhileBusy) {
                Log.w(TAG, "sendTo: ${peer.host}:${peer.port} unreachable (${outcome.reason}), re-resolving")
                val fresh = reresolvePeer(peer)
                if (fresh != null && !sendCancelled && active) {
                    targetPeer = fresh
                    lastSendAttempt = LastSendAttempt(fresh, items.toList(), texts.toList())
                    outcome = runAttempt(fresh)
                }
            }
            Log.w(TAG, "sendTo finished: $outcome")
            if (!active) return@Thread
            if (outcome is QsOutboundSession.Outcome.Failed && outcome.preHandshake && !discoveryStoppedWhileBusy) {
                peerMap.remove(targetPeer.endpointId)
                publishPeers()
            }
            transfer = when (outcome) {
                QsOutboundSession.Outcome.Success -> {
                    lastSendAttempt = null
                    TransferUiState(
                        direction = Direction.SEND,
                        peerName = targetPeer.name,
                        pin = currentPin,
                        status = I18n.t("Sent to %s").replace("%s", targetPeer.name),
                        doneBytes = totalBytes,
                        totalBytes = totalBytes,
                        currentFile = "",
                        itemIndex = sendCount,
                        itemCount = sendCount,
                        finished = true,
                    )
                }
                QsOutboundSession.Outcome.Rejected -> TransferUiState(
                    direction = Direction.SEND,
                    peerName = targetPeer.name,
                    pin = currentPin,
                    status = "",
                    doneBytes = 0L,
                    totalBytes = totalBytes,
                    currentFile = "",
                    finished = true,
                    error = I18n.t("%s declined").replace("%s", targetPeer.name),
                    canRetry = true,
                )
                QsOutboundSession.Outcome.Cancelled -> null
                is QsOutboundSession.Outcome.Failed -> TransferUiState(
                    direction = Direction.SEND,
                    peerName = targetPeer.name,
                    pin = currentPin,
                    status = "",
                    doneBytes = 0L,
                    totalBytes = totalBytes,
                    currentFile = "",
                    finished = true,
                    error = if (outcome.preHandshake) {
                        if (hasActiveVpn()) {
                            I18n.t("Couldn't reach %s — pause VPN or allow LAN bypass, and check Wi-Fi").replace("%s", targetPeer.name)
                        } else {
                            I18n.t("Couldn't reach %s — make sure it's awake on the same Wi-Fi").replace("%s", targetPeer.name)
                        }
                    } else {
                        outcome.reason
                    },
                    canRetry = true,
                )
            }
            finishDeferredStopIfNeeded()
            notifyUi()
        }, "qs-outbound").apply { isDaemon = true }.start()
    }

    private fun startTcpServer(): Int {
        return try {
            val ss = ServerSocket(0)
            ss.reuseAddress = true
            serverSocket = ss
            val t = Thread({
                while (active && !ss.isClosed) {
                    val client = try {
                        ss.accept()
                    } catch (_: Exception) {
                        break
                    }
                    handleIncomingSocket(client)
                }
            }, "qs-accept").apply { isDaemon = true }
            acceptThread = t
            t.start()
            ss.localPort
        } catch (_: Exception) {
            0
        }
    }

    private fun handleIncomingSocket(socket: Socket) {
        val busy = synchronized(transferLock) { activeInbound != null || activeOutbound != null }
        if (busy || !active || discoveryStoppedWhileBusy) {
            runCatching { socket.close() }
            return
        }
        Thread({
            var offerPin = ""
            var offerPeer = "Android device"
            var offerTotal = 0L
            var offerCount = 0
            var saver: QsMediaSaver? = null
            var lastUiMs = 0L
            val speedTracker = SpeedTracker()

            lateinit var session: QsInboundSession
            val sinkProxy = object : QsInboundSession.SinkFactory {
                override fun openFile(meta: QsFrames.QsFileMeta): QsInboundSession.FileSink {
                    val s = saver ?: QsMediaSaver(app, offerPeer).also { saver = it }
                    return s.openFile(meta)
                }
            }
            session = QsInboundSession(
                socket = socket,
                sinkFactory = sinkProxy,
                onOffer = { offer, respond ->
                    offerPin = offer.pin
                    offerPeer = offer.peerName
                    offerTotal = offer.totalBytes
                    offerCount = offer.files.size + offer.texts.size
                    run {
                        val pending = PendingOffer(offerIdGen.incrementAndGet(), offer) { accepted ->
                            if (incomingOffer?.offer === offer) incomingOffer = null
                            if (accepted) {
                                transfer = TransferUiState(
                                    direction = Direction.RECEIVE,
                                    peerName = offer.peerName,
                                    pin = offer.pin,
                                    status = I18n.t("Receiving"),
                                    doneBytes = 0L,
                                    totalBytes = offer.totalBytes,
                                    currentFile = offer.files.firstOrNull()?.name ?: offer.texts.firstOrNull()?.title.orEmpty(),
                                    itemIndex = if (offerCount > 0) 1 else 0,
                                    itemCount = offerCount,
                                )
                            }
                            notifyUi()
                            respond(accepted)
                        }
                        if (acceptAllLeftMs() > 0) pending.respond(true)
                        else { incomingOffer = pending; notifyUi() }
                    }
                },
                onOfferCancelled = {
                    if (incomingOffer?.offer?.pin == offerPin) {
                        incomingOffer = null
                        notifyUi()
                    }
                },
                onProgressDetail = { done, total, name, idx, count ->
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUiMs >= 120L || done >= total || idx != transfer?.itemIndex) {
                        lastUiMs = now
                        val (bps, eta) = speedTracker.update(done, total, now)
                        transfer = TransferUiState(
                            direction = Direction.RECEIVE,
                            peerName = offerPeer,
                            pin = offerPin,
                            status = I18n.t("Receiving"),
                            doneBytes = done,
                            totalBytes = total,
                            currentFile = name,
                            itemIndex = idx,
                            itemCount = count,
                            bytesPerSec = bps,
                            etaSec = eta,
                        )
                        notifyUi()
                    }
                },
            )
            synchronized(transferLock) {
                if (activeInbound != null || activeOutbound != null) {
                    runCatching { socket.close() }
                    return@Thread
                }
                activeInbound = session
            }

            val outcome = try {
                session.runOutcome()
            } catch (e: Exception) {
                QsInboundSession.InboundOutcome.Failed(offerPeer, e.message ?: e.javaClass.simpleName)
            } finally {
                synchronized(transferLock) {
                    if (activeInbound === session) activeInbound = null
                }
                if (incomingOffer?.offer?.pin == offerPin) {
                    incomingOffer = null
                }
            }

            if (active) {
                when (outcome) {
                    is QsInboundSession.InboundOutcome.Success -> {
                        val result = outcome.result
                        if (result.texts.isNotEmpty()) {
                            val s = saver ?: QsMediaSaver(app, result.peerName)
                            s.recordTexts(result.texts)
                        }
                        // Copy / Open for texts and links (like texts from the iPhone), and a note when off screen
                        result.texts.forEach { (_, text) -> if (text.isNotBlank()) Notices.text(app, text, result.peerName) }
                        Notices.qsReceived(app, result.filesReceived, result.peerName)
                        transfer = TransferUiState(
                            direction = Direction.RECEIVE,
                            peerName = result.peerName,
                            pin = offerPin,
                            status = I18n.t("Received from %s").replace("%s", result.peerName),
                            doneBytes = offerTotal,
                            totalBytes = offerTotal,
                            currentFile = "",
                            itemIndex = offerCount,
                            itemCount = offerCount,
                            finished = true,
                        )
                    }
                    is QsInboundSession.InboundOutcome.Failed -> {
                        val errMsg = when (outcome.reason) {
                            "Sender cancelled" -> I18n.t("Sender cancelled")
                            "Transfer interrupted" -> I18n.t("Transfer interrupted")
                            else -> I18n.t("Receive failed: %s").replace("%s", outcome.reason)
                        }
                        transfer = TransferUiState(
                            direction = Direction.RECEIVE,
                            peerName = outcome.peerName,
                            pin = offerPin,
                            status = "",
                            doneBytes = transfer?.doneBytes ?: 0L,
                            totalBytes = offerTotal,
                            currentFile = "",
                            finished = true,
                            error = errMsg,
                        )
                    }
                    QsInboundSession.InboundOutcome.ClosedBeforeAccept,
                    QsInboundSession.InboundOutcome.Cancelled -> {
                        if (transfer?.direction == Direction.RECEIVE && transfer?.finished == false) {
                            transfer = null
                        }
                    }
                }
                finishDeferredStopIfNeeded()
                notifyUi()
            } else {
                finishDeferredStopIfNeeded()
            }
        }, "qs-inbound").apply { isDaemon = true }.start()
    }

    private fun acquireMulticastLock() {
        runCatching {
            val wm = app.getSystemService(WifiManager::class.java) ?: return
            val lock = wm.createMulticastLock("AstraDropQS").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        }
    }

    @SuppressLint("MissingPermission")
    private fun startNsd(listenPort: Int) {
        val mgr = app.getSystemService(NsdManager::class.java) ?: return
        nsdManager = mgr
        val gen = nsdSessionGen.incrementAndGet()
        registeredInstanceName = ""

        val regInfo = NsdServiceInfo().apply {
            serviceName = instanceName
            serviceType = QsFrames.SERVICE_TYPE
            port = listenPort
            setAttribute("n", Base64.getUrlEncoder().withoutPadding().encodeToString(endpointInfoBytes))
            ShareState.localAddresses().firstOrNull { it.kind == "Wi-Fi" || it.kind == "Hotspot" }?.ip?.let { ip ->
                setAttribute("IPv4", ip)
            }
            runCatching {
                @Suppress("DEPRECATION")
                app.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency
            }.getOrNull()?.takeIf { it > 0 }?.let { freq ->
                setAttribute("freq", freq.toString())
            }
        }
        val rListener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) {
                if (active && nsdSessionGen.get() == gen) {
                    registeredInstanceName = info.serviceName.orEmpty()
                }
                Log.w(TAG, "NSD registered ${info.serviceName}:${info.port}")
            }
            override fun onRegistrationFailed(info: NsdServiceInfo, errorCode: Int) {
                Log.w(TAG, "NSD registration failed: $errorCode")
            }
            override fun onServiceUnregistered(info: NsdServiceInfo) {}
            override fun onUnregistrationFailed(info: NsdServiceInfo, errorCode: Int) {}
        }
        regListener = rListener
        runCatching { mgr.registerService(regInfo, NsdManager.PROTOCOL_DNS_SD, rListener) }

        val dListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                if (!active || nsdSessionGen.get() != gen) return
                val rawName = serviceInfo.serviceName ?: return
                val ep = QsFrames.decodeInstanceName(rawName) ?: return
                if (isSelfService(rawName, ep, null, instanceName, registeredInstanceName, endpointId, emptySet())) return
                resolvePeerService(mgr, serviceInfo, rawName, ep, nsdExecutor, gen)
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                if (nsdSessionGen.get() != gen) return
                val rawName = serviceInfo.serviceName ?: return
                val ep = QsFrames.decodeInstanceName(rawName)
                if (ep != null && peerMap.remove(ep) != null) {
                    publishPeers()
                }
                if (Build.VERSION.SDK_INT >= 34) {
                    val cb = serviceCallbacks.remove(rawName) as? NsdManager.ServiceInfoCallback
                    if (cb != null) runCatching { mgr.unregisterServiceInfoCallback(cb) }
                }
            }
        }
        discListener = dListener
        runCatching { mgr.discoverServices(QsFrames.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dListener) }
    }

    private fun resolvePeerService(
        mgr: NsdManager,
        info: NsdServiceInfo,
        rawName: String,
        ep: String,
        exec: Executor,
        gen: Long,
    ) {
        if (Build.VERSION.SDK_INT >= 34) {
            if (serviceCallbacks.containsKey(rawName)) return
            val cb = object : NsdManager.ServiceInfoCallback {
                override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                    serviceCallbacks.remove(rawName, this)
                }

                override fun onServiceUpdated(updated: NsdServiceInfo) {
                    if (!active || nsdSessionGen.get() != gen) return
                    handleResolvedPeer(rawName, ep, updated)
                }

                override fun onServiceLost() {
                    if (!active || nsdSessionGen.get() != gen) return
                    if (peerMap.remove(ep) != null) publishPeers()
                }

                override fun onServiceInfoCallbackUnregistered() {
                    serviceCallbacks.remove(rawName, this)
                }
            }
            serviceCallbacks[rawName] = cb
            runCatching { mgr.registerServiceInfoCallback(info, exec, cb) }
                .onFailure { serviceCallbacks.remove(rawName, cb) }
        } else {
            exec.execute {
                if (!active || nsdSessionGen.get() != gen) return@execute
                val latch = CountDownLatch(1)
                @Suppress("DEPRECATION")
                runCatching {
                    mgr.resolveService(info, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                            latch.countDown()
                        }

                        override fun onServiceResolved(resolved: NsdServiceInfo) {
                            try {
                                if (!active || nsdSessionGen.get() != gen) return
                                handleResolvedPeer(rawName, ep, resolved)
                            } finally {
                                latch.countDown()
                            }
                        }
                    })
                }.onFailure { latch.countDown() }
                runCatching { latch.await(3, TimeUnit.SECONDS) }
            }
        }
    }

    private fun handleResolvedPeer(rawName: String, ep: String, resolved: NsdServiceInfo) {
        val host = extractIpv4(resolved) ?: return
        if (isSelfService(rawName, ep, host, instanceName, registeredInstanceName, endpointId, localIpv4Addresses())) {
            if (peerMap.remove(ep) != null) publishPeers()
            return
        }
        val port = resolved.port
        if (port <= 0) return
        val nBytes = resolved.attributes["n"] ?: return
        val epInfo = decodeTxtEndpointInfo(nBytes) ?: return
        if (epInfo.hidden || epInfo.deviceName.isNullOrBlank()) return
        peerMap[ep] = QsPeer(ep, epInfo.deviceName, epInfo.deviceType, host, port)
        publishPeers()
    }

    private fun extractIpv4(info: NsdServiceInfo): String? {
        val fromAddresses = if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses.firstOrNull { it is Inet4Address }?.hostAddress
        } else null
        @Suppress("DEPRECATION")
        val fromHost = (info.host as? Inet4Address)?.hostAddress
        val fromTxt = info.attributes["IPv4"]?.let { String(it, StandardCharsets.UTF_8).trim() }
            ?.takeIf { IPV4_REGEX.matches(it) }
        return fromAddresses ?: fromHost ?: fromTxt
    }

    @SuppressLint("MissingPermission")
    private fun restartDiscovery() {
        val mgr = nsdManager ?: return
        val dl = discListener ?: return
        runCatching { mgr.stopServiceDiscovery(dl) }
        if (Build.VERSION.SDK_INT >= 34) {
            serviceCallbacks.entries.toList().forEach { (key, cb) ->
                (cb as? NsdManager.ServiceInfoCallback)?.let { runCatching { mgr.unregisterServiceInfoCallback(it) } }
                serviceCallbacks.remove(key, cb)
            }
        }
        serviceCallbacks.clear()
        runCatching { mgr.discoverServices(QsFrames.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, dl) }
    }

    private fun reresolvePeer(stale: QsPeer): QsPeer? {
        peerMap.remove(stale.endpointId)
        restartDiscovery()
        val deadline = SystemClock.elapsedRealtime() + 3_500L
        while (SystemClock.elapsedRealtime() < deadline && active && !sendCancelled) {
            val fresh = peerMap[stale.endpointId]
                ?: peerMap.values.firstOrNull { it.name == stale.name }
            if (fresh != null) return fresh
            try {
                Thread.sleep(150L)
            } catch (_: InterruptedException) {
                break
            }
        }
        return null
    }

    private fun stopNsd() {
        nsdSessionGen.incrementAndGet()
        val mgr = nsdManager
        if (mgr != null) {
            if (Build.VERSION.SDK_INT >= 34) {
                serviceCallbacks.entries.toList().forEach { (key, cb) ->
                    (cb as? NsdManager.ServiceInfoCallback)?.let { runCatching { mgr.unregisterServiceInfoCallback(it) } }
                    serviceCallbacks.remove(key, cb)
                }
            }
            serviceCallbacks.clear()
            discListener?.let { runCatching { mgr.stopServiceDiscovery(it) } }
            regListener?.let { runCatching { mgr.unregisterService(it) } }
        }
        discListener = null
        regListener = null
        nsdManager = null
        registeredInstanceName = ""
    }

    @SuppressLint("MissingPermission")
    private fun startBlePulse() {
        if (!hasBlePermission()) {
            Log.w(TAG, "BLE skipped: missing BLUETOOTH_ADVERTISE")
            return
        }
        runCatching {
            val bm = app.getSystemService(BluetoothManager::class.java) ?: return
            val adapter = bm.adapter ?: return
            if (!adapter.isEnabled) {
                Log.w(TAG, "BLE skipped: Bluetooth off")
                return
            }
            val adv = adapter.bluetoothLeAdvertiser ?: return
            bleAdvertiser = adv

            // 1. Receiver 0xFEF3 fast advertisement (required for stock Quick Share pickers)
            val fastSettings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .build()
            val emptyPrimary = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .build()
            val fastUuid = ParcelUuid(UUID.fromString(QsFrames.BLE_FAST_ADV_UUID))
            val fastScanResp = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceData(fastUuid, QsFrames.buildBleFastAdvertisement(endpointId, endpointInfoBytes, compactHidden = true))
                .build()
            val fastCb = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    Log.w(TAG, "BLE 0xFEF3 legacy fast-adv started")
                    blePulsing = active
                    notifyUi()
                }
                override fun onStartFailure(errorCode: Int) {
                    Log.w(TAG, "BLE 0xFEF3 legacy fast-adv failed: $errorCode")
                }
            }
            synchronized(bleCallbacks) { bleCallbacks += fastCb }
            adv.startAdvertising(fastSettings, emptyPrimary, fastScanResp, fastCb)

            // 1b. Extended BLE 5 advertisement with full visible name (best-effort)
            if (adapter.isLeExtendedAdvertisingSupported) {
                runCatching {
                    val extParams = AdvertisingSetParameters.Builder()
                        .setLegacyMode(false)
                        .setConnectable(false)
                        .setScannable(false)
                        .setInterval(AdvertisingSetParameters.INTERVAL_LOW)
                        .setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH)
                        .build()
                    val extData = AdvertiseData.Builder()
                        .setIncludeDeviceName(false)
                        .setIncludeTxPowerLevel(false)
                        .addServiceData(fastUuid, QsFrames.buildBleFastAdvertisement(endpointId, endpointInfoBytes, compactHidden = false))
                        .build()
                    val extCb = object : AdvertisingSetCallback() {
                        override fun onAdvertisingSetStarted(set: AdvertisingSet?, txPower: Int, status: Int) {
                            Log.w(TAG, "BLE 0xFEF3 extended-adv status=$status")
                            if (status == ADVERTISE_SUCCESS) {
                                blePulsing = active
                                notifyUi()
                            }
                        }
                    }
                    synchronized(bleExtCallbacks) { bleExtCallbacks += extCb }
                    adv.startAdvertisingSet(extParams, extData, null, null, null, extCb)
                }.onFailure {
                    Log.w(TAG, "BLE extended-adv exception: ${it.message}")
                }
            }

            // 2. Sender 0xFE2C wake-up pulse (23B with byte[3]=0x00 and endpointId hash)
            val triggerSettings = AdvertiseSettings.Builder()
                .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY)
                .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH)
                .setConnectable(true)
                .build()
            val triggerUuid = ParcelUuid(UUID.fromString(QsFrames.BLE_SERVICE_UUID))
            val triggerData = AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceData(triggerUuid, QsFrames.buildBleTriggerServiceData(endpointId))
                .build()
            val triggerCb = object : AdvertiseCallback() {
                override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                    Log.w(TAG, "BLE 0xFE2C wake pulse started")
                    blePulsing = active
                    notifyUi()
                }
                override fun onStartFailure(errorCode: Int) {
                    Log.w(TAG, "BLE 0xFE2C wake pulse failed: $errorCode")
                }
            }
            synchronized(bleCallbacks) { bleCallbacks += triggerCb }
            adv.startAdvertising(triggerSettings, triggerData, triggerCb)
        }.onFailure {
            Log.w(TAG, "BLE start exception: ${it.message}")
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopBlePulse() {
        val adv = bleAdvertiser
        if (adv != null) {
            val cbs = synchronized(bleCallbacks) { bleCallbacks.toList().also { bleCallbacks.clear() } }
            for (cb in cbs) runCatching { adv.stopAdvertising(cb) }
            val extCbs = synchronized(bleExtCallbacks) { bleExtCallbacks.toList().also { bleExtCallbacks.clear() } }
            for (cb in extCbs) runCatching { adv.stopAdvertisingSet(cb) }
        } else {
            synchronized(bleCallbacks) { bleCallbacks.clear() }
            synchronized(bleExtCallbacks) { bleExtCallbacks.clear() }
        }
        bleAdvertiser = null
        blePulsing = false
    }

    private fun decodeTxtEndpointInfo(raw: ByteArray): QsFrames.EndpointInfo? {
        val b64 = String(raw, StandardCharsets.UTF_8)
        return QsFrames.decodeEndpointInfoBase64(b64) ?: QsFrames.decodeEndpointInfo(raw)
    }

    private fun publishPeers() {
        peers = peerMap.values.sortedBy { it.name.lowercase() }
        notifyUi()
    }

    private fun connectPeerSocket(
        host: String,
        port: Int,
        timeoutMs: Int,
        onSocket: (Socket) -> Unit,
    ): Socket {
        val wifiNet = findWifiNetwork()
        if (wifiNet != null) {
            val s = runCatching { wifiNet.socketFactory.createSocket() }.getOrNull()
            if (s != null) {
                onSocket(s)
                try {
                    s.connect(InetSocketAddress(host, port), timeoutMs)
                    return s
                } catch (e: Exception) {
                    runCatching { s.close() }
                    Log.w(TAG, "Wi-Fi bind connect failed for $host:$port (${e.message}), falling back to default socket")
                }
            }
        }
        val fallback = Socket()
        onSocket(fallback)
        try {
            fallback.connect(InetSocketAddress(host, port), timeoutMs)
            return fallback
        } catch (e: Exception) {
            runCatching { fallback.close() }
            Log.w(TAG, "Default socket connect failed for $host:$port (${e.message})")
            throw e
        }
    }

    private fun hasActiveVpn(): Boolean = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
        cm.allNetworks.any { net ->
            cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }.getOrDefault(false)

    private fun findWifiNetwork(): Network? = runCatching {
        val cm = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching null
        cm.allNetworks.firstOrNull { net ->
            val caps = cm.getNetworkCapabilities(net) ?: return@firstOrNull false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        }
    }.getOrNull()

    private fun checkWifiConnected(): Boolean {
        if (ShareState.localAddresses().any { it.kind == "Wi-Fi" || it.kind == "Hotspot" }) return true
        return findWifiNetwork() != null
    }

    private fun resolveDeviceName(): String {
        val custom = DeviceNamePref.custom(app)
        if (custom.isNotEmpty()) return String(QsFrames.clampUtf8(custom), StandardCharsets.UTF_8)
        val model = Build.MODEL.orEmpty().trim()
        val global = runCatching {
            Settings.Global.getString(app.contentResolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()?.trim().orEmpty()
        val raw = when {
            global.isNotEmpty() && !global.equals(model, ignoreCase = true) -> global
            model.isNotEmpty() -> DeviceDb.lookup(app, model) ?: model
            else -> "AstraDrop"
        }
        return String(QsFrames.clampUtf8(raw), StandardCharsets.UTF_8)
    }

    private fun resolveUriSize(item: SharedItem): Long {
        if (item.size >= 0L) return item.size
        val afdLen = runCatching {
            app.contentResolver.openAssetFileDescriptor(item.uri, "r")?.use { it.length }
        }.getOrNull()
        if (afdLen != null && afdLen >= 0L) return afdLen
        return runCatching {
            app.contentResolver.openInputStream(item.uri)?.use { stream ->
                val buf = ByteArray(16_384)
                var sum = 0L
                while (true) {
                    val n = stream.read(buf)
                    if (n <= 0) break
                    sum += n
                }
                sum
            } ?: -1L
        }.getOrDefault(-1L)
    }

    private fun localIpv4Addresses(): Set<String> {
        val out = HashSet<String>()
        out += "127.0.0.1"
        ShareState.localAddresses().forEach { out += it.ip }
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return@runCatching
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address) {
                        addr.hostAddress?.let { out += it }
                    }
                }
            }
        }
        return out
    }

    @Volatile private var lastBleTry = 0L
    private val uiPending = java.util.concurrent.atomic.AtomicBoolean(false)

    /** Many state changes in a row (progress, BLE callbacks) draw once. */
    private fun notifyUi() {
        if (uiPending.compareAndSet(false, true)) main.post { uiPending.set(false); onStateChanged() }
    }

    companion object {
        private const val TAG = "AstraDrop.QS"
        private val IPV4_REGEX = Regex("^\\d+\\.\\d+\\.\\d+\\.\\d+$")

        internal fun isSelfService(
            rawName: String,
            peerEndpointId: String,
            peerHost: String?,
            localInstanceName: String,
            registeredInstanceName: String,
            localEndpointId: String,
            localIps: Set<String>,
        ): Boolean {
            if (rawName == localInstanceName) return true
            if (registeredInstanceName.isNotEmpty() && rawName == registeredInstanceName) return true
            if (peerEndpointId == localEndpointId) return true
            if (!peerHost.isNullOrEmpty() && peerHost in localIps) return true
            return false
        }
    }
}
