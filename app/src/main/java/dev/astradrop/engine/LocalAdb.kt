package dev.astradrop.engine

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.util.Log
import java.io.IOException
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Finds THIS phone's Wireless debugging services over mDNS: a service
 * only counts if its address belongs to one of our own network interfaces and its port is really
 * bound here. Other phones/TVs on the same Wi-Fi advertise the same service types and must be
 * ignored. Pairing and connecting then always go to 127.0.0.1:<port>, which keeps working when the
 * Wi-Fi address changes. Standard Android NsdManager only, so it works the same on every phone.
 */
object LocalAdb {
    private const val TAG = "AstraDrop.adb"
    const val TLS_CONNECT = "_adb-tls-connect._tcp"
    const val TLS_PAIRING = "_adb-tls-pairing._tcp"
    const val HOST = "127.0.0.1"

    fun isLocalAddress(host: String?): Boolean {
        if (host.isNullOrEmpty()) return false
        return runCatching {
            NetworkInterface.getNetworkInterfaces().asSequence().any { nif ->
                nif.inetAddresses.asSequence().any { it.hostAddress?.substringBefore('%') == host.substringBefore('%') }
            }
        }.getOrDefault(false)
    }

    /** True when something (adbd) already listens on 127.0.0.1:[port]. */
    fun isPortInUse(port: Int): Boolean = try {
        ServerSocket().use { it.bind(InetSocketAddress(HOST, port), 1) }
        false
    } catch (_: IOException) {
        true
    }

    fun isOwn(info: NsdServiceInfo): Boolean {
        @Suppress("DEPRECATION")
        val legacy = listOfNotNull(info.host?.hostAddress)
        val hosts = if (android.os.Build.VERSION.SDK_INT >= 34) info.hostAddresses.mapNotNull { it.hostAddress }.ifEmpty { legacy } else legacy
        return info.port > 0 && hosts.any { isLocalAddress(it) } && isPortInUse(info.port)
    }

    /**
     * Some phones (HyperOS seen) run Wireless debugging without advertising its connect port over
     * mDNS. Then: try every local port in the range adbd picks from, and keep the one that answers
     * an ADB hello with "STLS" (adbd's "switch to TLS"). Off the main thread; a few seconds.
     */
    fun scanConnectPort(): Int {
        val found = AtomicInteger(-1)
        val next = AtomicInteger(30000)
        val workers = (1..48).map {
            Thread {
                while (found.get() < 0) {
                    val p = next.getAndIncrement()
                    if (p > 65535) break
                    if (probeAdb(p)) found.compareAndSet(-1, p)
                }
            }.apply { isDaemon = true; start() }
        }
        workers.forEach { it.join(20_000) }
        return found.get()
    }

    private fun probeAdb(port: Int): Boolean = try {
        java.net.Socket().use { s ->
            s.connect(InetSocketAddress(HOST, port), 150)
            s.soTimeout = 400
            val payload = "host::\u0000".toByteArray()
            val b = java.nio.ByteBuffer.allocate(24 + payload.size).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val cnxn = 0x4e584e43
            b.putInt(cnxn).putInt(0x01000001).putInt(1024 * 1024).putInt(payload.size)
                .putInt(payload.sumOf { it.toInt() and 0xff }).putInt(cnxn xor -1).put(payload)
            s.getOutputStream().apply { write(b.array()); flush() }
            val r = ByteArray(4)
            var n = 0
            val ins = s.getInputStream()
            while (n < 4) { val k = ins.read(r, n, 4 - n); if (k < 0) break; n += k }
            n == 4 && String(r, Charsets.US_ASCII) == "STLS"
        }
    } catch (_: Exception) {
        false
    }

    /** Blocks until this phone advertises [type] (port) or [timeoutMs] passes (-1). Off the main thread. */
    fun findPort(ctx: Context, type: String, timeoutMs: Long): Int {
        val nsd = ctx.getSystemService(NsdManager::class.java) ?: return -1
        val result = AtomicInteger(-1)
        val done = CountDownLatch(1)
        val found = LinkedBlockingQueue<NsdServiceInfo>()

        val discovery = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { done.countDown() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onServiceLost(serviceInfo: NsdServiceInfo) {}
            override fun onServiceFound(serviceInfo: NsdServiceInfo) { found.offer(serviceInfo) }
        }
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, discovery)
        } catch (t: Throwable) {
            Log.w(TAG, "mDNS discovery failed", t)
            return -1
        }
        try {
            val until = System.currentTimeMillis() + timeoutMs
            while (done.count > 0 && System.currentTimeMillis() < until) {
                val info = found.poll(200, TimeUnit.MILLISECONDS) ?: continue
                val resolved = resolve(nsd, info, until) ?: continue
                if (isOwn(resolved)) { result.set(resolved.port); done.countDown() }
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(discovery) }
        }
        return result.get()
    }

    /**
     * Resolves one NSD service to its host and port, blocking up to [timeoutMs]. Android 14+:
     * ServiceInfoCallback; Android 13: the older resolveService (one at a time, hence synchronized).
     */
    fun resolveBlocking(nsd: NsdManager, info: NsdServiceInfo, timeoutMs: Long): NsdServiceInfo? =
        if (android.os.Build.VERSION.SDK_INT >= 34) resolve34(nsd, info, timeoutMs) else resolve33(nsd, info, timeoutMs)

    private fun resolve(nsd: NsdManager, info: NsdServiceInfo, until: Long): NsdServiceInfo? =
        resolveBlocking(nsd, info, (until - System.currentTimeMillis()).coerceIn(1L, 4000L))

    @android.annotation.TargetApi(34)
    private fun resolve34(nsd: NsdManager, info: NsdServiceInfo, timeoutMs: Long): NsdServiceInfo? {
        val latch = CountDownLatch(1)
        var out: NsdServiceInfo? = null
        val cb = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) { latch.countDown() }
            override fun onServiceUpdated(si: NsdServiceInfo) { out = si; latch.countDown() }
            override fun onServiceLost() {}
            override fun onServiceInfoCallbackUnregistered() {}
        }
        val registered = runCatching {
            nsd.registerServiceInfoCallback(info, java.util.concurrent.Executor { it.run() }, cb)
            true
        }.getOrDefault(false)
        if (!registered) return null
        try {
            latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        } finally {
            runCatching { nsd.unregisterServiceInfoCallback(cb) }
        }
        return out
    }

    private val legacyLock = Any()

    @Suppress("DEPRECATION")
    private fun resolve33(nsd: NsdManager, info: NsdServiceInfo, timeoutMs: Long): NsdServiceInfo? = synchronized(legacyLock) {
        val latch = CountDownLatch(1)
        var out: NsdServiceInfo? = null
        runCatching {
            nsd.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) { latch.countDown() }
                override fun onServiceResolved(serviceInfo: NsdServiceInfo) { out = serviceInfo; latch.countDown() }
            })
        }.onFailure { return@synchronized null }
        latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        out
    }
}
