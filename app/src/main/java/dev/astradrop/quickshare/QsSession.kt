package dev.astradrop.quickshare

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.concurrent.CompletableFuture
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Pure-JVM framed TCP transport and inbound/outbound Quick Share session drivers.
 */
class FramedIo(private val socket: Socket) {
    private val input = DataInputStream(BufferedInputStream(socket.getInputStream(), 65_536))
    private val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream(), 65_536))
    private val writeLock = Any()

    fun readFrame(): ByteArray {
        val len = input.readInt()
        if (len <= 0 || len > MAX_FRAME_BYTES) {
            throw IllegalArgumentException("Invalid Quick Share frame length: $len")
        }
        val buf = ByteArray(len)
        input.readFully(buf)
        return buf
    }

    fun writeFrame(frame: ByteArray) = synchronized(writeLock) {
        output.writeInt(frame.size)
        output.write(frame)
        output.flush()
    }

    fun writeEncrypted(channel: SecureChannel, offlineFrame: ByteArray) = synchronized(writeLock) {
        val encrypted = channel.encrypt(offlineFrame)
        output.writeInt(encrypted.size)
        output.write(encrypted)
        output.flush()
    }

    fun close() {
        runCatching { socket.close() }
    }

    companion object {
        private const val MAX_FRAME_BYTES = 8 * 1024 * 1024
    }
}

private fun sendBytesPayload(channel: SecureChannel, io: FramedIo, payloadId: Long, data: ByteArray) {
    val chunk1 = QsFrames.encodePayloadTransfer(
        payloadId = payloadId,
        payloadType = QsFrames.PAYLOAD_BYTES,
        totalSize = data.size.toLong(),
        offset = 0L,
        body = data,
        lastChunk = false,
    )
    io.writeEncrypted(channel, chunk1)

    val chunk2 = QsFrames.encodePayloadTransfer(
        payloadId = payloadId,
        payloadType = QsFrames.PAYLOAD_BYTES,
        totalSize = data.size.toLong(),
        offset = data.size.toLong(),
        body = ByteArray(0),
        lastChunk = true,
    )
    io.writeEncrypted(channel, chunk2)
}

private class KeepAliveSender(
    private val channel: SecureChannel,
    private val io: FramedIo,
    private val cancelled: AtomicBoolean,
) {
    private val stopped = AtomicBoolean(false)
    @Volatile private var thread: Thread? = null

    fun start() {
        val t = Thread({
            while (!stopped.get() && !cancelled.get()) {
                try {
                    Thread.sleep(10_000L)
                } catch (_: InterruptedException) {
                    break
                }
                if (stopped.get() || cancelled.get()) break
                val ok = runCatching {
                    io.writeEncrypted(channel, QsFrames.encodeKeepAlive(ack = false))
                }.isSuccess
                if (!ok) break
            }
        }, "qs-keepalive").apply { isDaemon = true }
        thread = t
        t.start()
    }

    fun stop() {
        stopped.set(true)
        thread?.interrupt()
    }
}

class QsInboundSession(
    private val socket: Socket,
    private val sinkFactory: SinkFactory,
    private val onOffer: (IncomingOffer, (Boolean) -> Unit) -> Unit,
    private val onOfferCancelled: () -> Unit = {},
    private val onProgress: (doneBytes: Long, totalBytes: Long, currentName: String) -> Unit = { _, _, _ -> },
    private val onProgressDetail: ((doneBytes: Long, totalBytes: Long, currentName: String, itemIndex: Int, itemCount: Int) -> Unit)? = null,
) {
    interface FileSink {
        fun write(bytes: ByteArray, offset: Int, len: Int)
        fun finish()
        fun abort()
    }

    interface SinkFactory {
        fun openFile(meta: QsFrames.QsFileMeta): FileSink
    }

    data class IncomingOffer(
        val peerName: String,
        val deviceType: Int,
        val pin: String,
        val files: List<QsFrames.QsFileMeta>,
        val texts: List<QsFrames.QsTextMeta>,
        val totalBytes: Long,
    )

    data class InboundResult(
        val peerName: String,
        val filesReceived: Int,
        val texts: List<Pair<QsFrames.QsTextMeta, String>>,
    )

    sealed class InboundOutcome {
        data class Success(val result: InboundResult) : InboundOutcome()
        object ClosedBeforeAccept : InboundOutcome()
        object Cancelled : InboundOutcome()
        data class Failed(val peerName: String, val reason: String) : InboundOutcome()
    }

    private val cancelled = AtomicBoolean(false)

    fun cancel() {
        cancelled.set(true)
        runCatching { socket.close() }
    }

    fun run(): InboundResult? = (runOutcome() as? InboundOutcome.Success)?.result

    fun runOutcome(): InboundOutcome {
        val io = FramedIo(socket)
        var keepAlive: KeepAliveSender? = null
        val openSinks = LinkedHashMap<Long, Pair<QsFrames.QsFileMeta, FileSink>>()
        val written = HashMap<Long, Long>()
        var knownPeerName = "Android device"
        var acceptedTransfer = false
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 30_000

            // 1. Unencrypted ConnectionRequest + UKEY2 ClientInit
            val connReqFrame = QsFrames.parseOfflineFrame(io.readFrame())
            val connReq = connReqFrame as? QsFrames.OfflineParsed.ConnReq
                ?: throw IllegalStateException("Expected ConnectionRequest, got $connReqFrame")
            val peerName = connReq.endpointInfo?.deviceName?.takeIf { it.isNotBlank() }
                ?: connReq.endpointName.takeIf { it.isNotBlank() }
                ?: "Android device"
            knownPeerName = peerName
            val deviceType = connReq.endpointInfo?.deviceType ?: QsFrames.DEVICE_PHONE

            val ukey = Ukey2Handshake(Ukey2Handshake.Role.SERVER)
            ukey.handleClientInit(io.readFrame())
            io.writeFrame(ukey.buildServerInit())
            ukey.handleClientFinish(io.readFrame())

            // 2. Unencrypted ConnectionResponse (send ours, read theirs)
            io.writeFrame(QsFrames.encodeConnectionResponse(accept = true))
            val peerResp = QsFrames.parseOfflineFrame(io.readFrame())
            if (peerResp !is QsFrames.OfflineParsed.ConnResp || !peerResp.accept) {
                return InboundOutcome.ClosedBeforeAccept
            }

            val ukeyRes = ukey.deriveResult()
            val ch = ukeyRes.channel
            keepAlive = KeepAliveSender(ch, io, cancelled).also { it.start() }

            // 3. Encrypted PairedKey exchange -> Introduction
            val bytesBufs = HashMap<Long, ByteArrayOutputStream>()
            var sentPke = false
            var sentPkr = false
            var intro: QsFrames.ShareParsed.Introduction? = null

            fun sendOurPke() {
                if (!sentPke) {
                    sentPke = true
                    sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodePairedKeyEncryption())
                }
            }
            fun sendOurPkr() {
                if (!sentPkr) {
                    sentPkr = true
                    sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodePairedKeyResult())
                }
            }
            sendOurPke()

            while (!cancelled.get() && intro == null) {
                val frame = QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                when (frame) {
                    is QsFrames.OfflineParsed.KeepAlive -> {
                        if (!frame.ack) io.writeEncrypted(ch, QsFrames.encodeKeepAlive(ack = true, frame.seqNum))
                    }
                    is QsFrames.OfflineParsed.Disconnect -> {
                        if (frame.requestSafe) runCatching { io.writeEncrypted(ch, QsFrames.encodeDisconnection(ackSafe = true)) }
                        return InboundOutcome.ClosedBeforeAccept
                    }
                    is QsFrames.OfflineParsed.PayloadTransfer -> {
                        val assembled = acceptBytesChunk(frame, bytesBufs) ?: continue
                        when (val sf = QsFrames.parseShareFrame(assembled)) {
                            QsFrames.ShareParsed.PairedKeyEncryption -> sendOurPkr()
                            is QsFrames.ShareParsed.PairedKeyResult -> sendOurPkr()
                            is QsFrames.ShareParsed.Introduction -> intro = sf
                            QsFrames.ShareParsed.Cancel -> return InboundOutcome.ClosedBeforeAccept
                            else -> {}
                        }
                    }
                    else -> {}
                }
            }
            val parsedIntro = intro ?: return if (cancelled.get()) InboundOutcome.Cancelled else InboundOutcome.ClosedBeforeAccept
            if (parsedIntro.files.isEmpty() && parsedIntro.texts.isEmpty()) {
                sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodeShareResponse(false))
                return InboundOutcome.ClosedBeforeAccept
            }

            // 4. Ask user consent while keeping KeepAlive responsive and listening for sender cancel
            val totalBytes = parsedIntro.files.sumOf { it.size.coerceAtLeast(0L) } +
                parsedIntro.texts.sumOf { it.size.coerceAtLeast(0L) }
            val offer = IncomingOffer(
                peerName = peerName,
                deviceType = deviceType,
                pin = ukeyRes.pin,
                files = parsedIntro.files,
                texts = parsedIntro.texts,
                totalBytes = totalBytes,
            )
            val decision = CompletableFuture<Boolean>()
            onOffer(offer) { accepted -> decision.complete(accepted) }

            val deadline = System.currentTimeMillis() + 60_000L
            socket.soTimeout = 400
            while (!cancelled.get() && !decision.isDone) {
                if (System.currentTimeMillis() >= deadline) {
                    decision.complete(false)
                    break
                }
                try {
                    val frame = QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                    when (frame) {
                        is QsFrames.OfflineParsed.KeepAlive -> {
                            if (!frame.ack) io.writeEncrypted(ch, QsFrames.encodeKeepAlive(ack = true, frame.seqNum))
                        }
                        is QsFrames.OfflineParsed.Disconnect -> {
                            if (frame.requestSafe) runCatching { io.writeEncrypted(ch, QsFrames.encodeDisconnection(ackSafe = true)) }
                            onOfferCancelled()
                            return InboundOutcome.ClosedBeforeAccept
                        }
                        is QsFrames.OfflineParsed.PayloadTransfer -> {
                            val assembled = acceptBytesChunk(frame, bytesBufs)
                            if (assembled != null && QsFrames.parseShareFrame(assembled) is QsFrames.ShareParsed.Cancel) {
                                onOfferCancelled()
                                return InboundOutcome.ClosedBeforeAccept
                            }
                        }
                        else -> {}
                    }
                } catch (_: SocketTimeoutException) {
                }
            }
            if (cancelled.get()) {
                onOfferCancelled()
                return InboundOutcome.Cancelled
            }

            val accepted = runCatching { decision.get() }.getOrDefault(false)
            socket.soTimeout = 60_000
            sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodeShareResponse(accepted))
            if (!accepted) {
                waitForOptionalDisconnect(ch, io)
                return InboundOutcome.ClosedBeforeAccept
            }
            acceptedTransfer = true

            // 5. Receive FILE and text BYTES payloads
            val pendingFiles = parsedIntro.files.associateBy { it.payloadId }.toMutableMap()
            val pendingTexts = parsedIntro.texts.associateBy { it.payloadId }.toMutableMap()
            val receivedTexts = mutableListOf<Pair<QsFrames.QsTextMeta, String>>()
            val totalItems = parsedIntro.files.size + parsedIntro.texts.size
            var filesDone = 0
            var doneBytes = 0L
            var activeName = parsedIntro.files.firstOrNull()?.name ?: parsedIntro.texts.firstOrNull()?.title ?: peerName
            fun reportProgress(name: String) {
                onProgress(doneBytes, totalBytes, name)
                val idx = (filesDone + receivedTexts.size + 1).coerceAtMost(totalItems.coerceAtLeast(1))
                onProgressDetail?.invoke(doneBytes, totalBytes, name, if (totalItems > 0) idx else 0, totalItems)
            }
            reportProgress(activeName)

            while (!cancelled.get() && (pendingFiles.isNotEmpty() || pendingTexts.isNotEmpty())) {
                val frame = try {
                    QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                } catch (_: EOFException) {
                    break
                }
                when (frame) {
                    is QsFrames.OfflineParsed.KeepAlive -> {
                        if (!frame.ack) io.writeEncrypted(ch, QsFrames.encodeKeepAlive(ack = true, frame.seqNum))
                    }
                    is QsFrames.OfflineParsed.Disconnect -> {
                        if (frame.requestSafe) runCatching { io.writeEncrypted(ch, QsFrames.encodeDisconnection(ackSafe = true)) }
                        break
                    }
                    is QsFrames.OfflineParsed.PayloadTransfer -> {
                        if (frame.packetType == 2 && frame.controlEvent == 2) {
                            throw IllegalStateException("Sender cancelled")
                        }
                        if (frame.packetType != 1) continue
                        val pid = frame.payloadId
                        val fileMeta = pendingFiles[pid]
                        if (fileMeta != null && frame.payloadType == QsFrames.PAYLOAD_FILE) {
                            val pair = openSinks.getOrPut(pid) { fileMeta to sinkFactory.openFile(fileMeta) }
                            val sink = pair.second
                            val have = written[pid] ?: 0L
                            if (frame.offset != have) throw IllegalStateException("Out-of-order data for ${fileMeta.name}")
                            if (fileMeta.size >= 0 && have + frame.body.size > fileMeta.size) throw IllegalStateException("More data than offered for ${fileMeta.name}")
                            written[pid] = have + frame.body.size
                            if (frame.body.isNotEmpty()) {
                                sink.write(frame.body, 0, frame.body.size)
                                doneBytes += frame.body.size
                                activeName = fileMeta.name
                                reportProgress(activeName)
                            }
                            if ((frame.flags and QsFrames.CHUNK_LAST) != 0) {
                                if (fileMeta.size >= 0 && written[pid] != fileMeta.size) throw IllegalStateException("Incomplete ${fileMeta.name}")
                                sink.finish()
                                openSinks.remove(pid)
                                pendingFiles.remove(pid)
                                filesDone++
                                reportProgress(fileMeta.name)
                            }
                            continue
                        }
                        val textMeta = pendingTexts[pid]
                        if (textMeta != null && frame.payloadType == QsFrames.PAYLOAD_BYTES) {
                            val data = acceptBytesChunk(frame, bytesBufs) ?: continue
                            doneBytes += data.size
                            val text = String(data, StandardCharsets.UTF_8)
                            receivedTexts.add(textMeta to text)
                            pendingTexts.remove(pid)
                            reportProgress(textMeta.title)
                            continue
                        }
                        val extraBytes = acceptBytesChunk(frame, bytesBufs)
                        if (extraBytes != null && QsFrames.parseShareFrame(extraBytes) is QsFrames.ShareParsed.Cancel) {
                            throw IllegalStateException("Sender cancelled")
                        }
                    }
                    else -> {}
                }
            }

            if (cancelled.get()) {
                openSinks.values.forEach { runCatching { it.second.abort() } }
                openSinks.clear()
                return InboundOutcome.Cancelled
            }
            if (pendingFiles.isNotEmpty() || pendingTexts.isNotEmpty()) {
                openSinks.values.forEach { runCatching { it.second.abort() } }
                openSinks.clear()
                return InboundOutcome.Failed(knownPeerName, "Transfer interrupted")
            }

            waitForOptionalDisconnect(ch, io)
            return InboundOutcome.Success(InboundResult(peerName = peerName, filesReceived = filesDone, texts = receivedTexts))
        } catch (e: Exception) {
            return when {
                cancelled.get() -> InboundOutcome.Cancelled
                !acceptedTransfer -> InboundOutcome.ClosedBeforeAccept
                else -> InboundOutcome.Failed(knownPeerName, e.message ?: e.javaClass.simpleName)
            }
        } finally {
            keepAlive?.stop()
            openSinks.values.forEach { runCatching { it.second.abort() } }
            openSinks.clear()
            io.close()
        }
    }

    private fun waitForOptionalDisconnect(ch: SecureChannel, io: FramedIo) {
        runCatching {
            socket.soTimeout = 700
            while (!cancelled.get()) {
                val frame = QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                when (frame) {
                    is QsFrames.OfflineParsed.KeepAlive -> {
                        if (!frame.ack) io.writeEncrypted(ch, QsFrames.encodeKeepAlive(ack = true, frame.seqNum))
                    }
                    is QsFrames.OfflineParsed.Disconnect -> {
                        if (frame.requestSafe) io.writeEncrypted(ch, QsFrames.encodeDisconnection(ackSafe = true))
                        break
                    }
                    else -> {}
                }
            }
        }
    }
}

class QsOutboundSession(
    private val host: String,
    private val port: Int,
    private val localEndpointId: String,
    private val localEndpointInfo: ByteArray,
    private val files: List<SendFile>,
    private val texts: List<SendText>,
    private val onPinReady: (String) -> Unit,
    private val onProgress: (doneBytes: Long, totalBytes: Long, currentName: String) -> Unit = { _, _, _ -> },
    private val socketConnector: (
        host: String,
        port: Int,
        timeoutMs: Int,
        onSocket: (Socket) -> Unit,
    ) -> Socket = { h, p, t, onSock ->
        Socket().also(onSock).apply { connect(InetSocketAddress(h, p), t) }
    },
    private val onProgressDetail: ((doneBytes: Long, totalBytes: Long, currentName: String, itemIndex: Int, itemCount: Int) -> Unit)? = null,
) {
    data class SendFile(
        val meta: QsFrames.QsFileMeta,
        val openStream: () -> InputStream,
    )

    data class SendText(
        val meta: QsFrames.QsTextMeta,
        val text: String,
    )

    sealed class Outcome {
        object Success : Outcome()
        object Rejected : Outcome()
        object Cancelled : Outcome()
        data class Failed(val reason: String, val preHandshake: Boolean = false) : Outcome()
    }

    private val cancelled = AtomicBoolean(false)
    @Volatile private var activeSocket: Socket? = null

    fun cancel() {
        cancelled.set(true)
        runCatching { activeSocket?.close() }
    }

    fun run(): Outcome {
        val socket = try {
            socketConnector(host, port, 10_000) { activeSocket = it }
        } catch (e: Exception) {
            return if (cancelled.get()) Outcome.Cancelled else Outcome.Failed(e.message ?: "Connect failed", preHandshake = true)
        }
        activeSocket = socket
        if (cancelled.get()) {
            runCatching { socket.close() }
            return Outcome.Cancelled
        }
        var keepAlive: KeepAliveSender? = null
        val io: FramedIo
        try {
            socket.tcpNoDelay = true
            socket.soTimeout = 60_000
            io = FramedIo(socket)
        } catch (e: Exception) {
            runCatching { socket.close() }
            return if (cancelled.get()) Outcome.Cancelled else Outcome.Failed(e.message ?: "Connect failed", preHandshake = true)
        }

        var pinShown = false
        try {
            // 1. Unencrypted ConnectionRequest + UKEY2 ClientInit
            io.writeFrame(QsFrames.encodeConnectionRequest(localEndpointId, localEndpointInfo, nonce = QsCrypto.randomInt()))
            val ukey = Ukey2Handshake(Ukey2Handshake.Role.CLIENT)
            io.writeFrame(ukey.buildClientInit())
            ukey.handleServerInit(io.readFrame())
            io.writeFrame(ukey.buildClientFinish())

            // 2. Unencrypted ConnectionResponse (send ours before reading peer's to avoid simultaneous-wait deadlock)
            io.writeFrame(QsFrames.encodeConnectionResponse(accept = true))
            val peerResp = QsFrames.parseOfflineFrame(io.readFrame())
            if (peerResp !is QsFrames.OfflineParsed.ConnResp || !peerResp.accept) {
                return Outcome.Failed("Peer refused connection")
            }

            val ukeyRes = ukey.deriveResult()
            val ch = ukeyRes.channel
            keepAlive = KeepAliveSender(ch, io, cancelled).also { it.start() }

            // 3. Encrypted PairedKey exchange
            sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodePairedKeyEncryption())

            val bytesBufs = HashMap<Long, ByteArrayOutputStream>()
            var seenPke = false
            var seenPkr = false
            var sentPkr = false
            while (!cancelled.get() && (!seenPke || !seenPkr)) {
                val frame = QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                when (frame) {
                    is QsFrames.OfflineParsed.KeepAlive -> {
                        if (!frame.ack) io.writeEncrypted(ch, QsFrames.encodeKeepAlive(ack = true, frame.seqNum))
                    }
                    is QsFrames.OfflineParsed.Disconnect -> return Outcome.Cancelled
                    is QsFrames.OfflineParsed.PayloadTransfer -> {
                        val assembled = acceptBytesChunk(frame, bytesBufs) ?: continue
                        when (QsFrames.parseShareFrame(assembled)) {
                            QsFrames.ShareParsed.PairedKeyEncryption -> {
                                seenPke = true
                                if (!sentPkr) {
                                    sentPkr = true
                                    sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodePairedKeyResult())
                                }
                            }
                            is QsFrames.ShareParsed.PairedKeyResult -> {
                                seenPkr = true
                                if (!sentPkr) {
                                    sentPkr = true
                                    sendBytesPayload(ch, io, nextPayloadId(), QsFrames.encodePairedKeyResult())
                                }
                            }
                            QsFrames.ShareParsed.Cancel -> return Outcome.Cancelled
                            else -> {}
                        }
                    }
                    else -> {}
                }
            }
            if (cancelled.get()) return Outcome.Cancelled

            // 4. Surface PIN and send Introduction
            pinShown = true
            onPinReady(ukeyRes.pin)
            val intro = QsFrames.encodeIntroduction(files.map { it.meta }, texts.map { it.meta })
            sendBytesPayload(ch, io, nextPayloadId(), intro)

            // 5. Wait for receiver ShareResponse (ACCEPT / REJECT)
            var accepted: Boolean? = null
            while (!cancelled.get() && accepted == null) {
                val frame = QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                when (frame) {
                    is QsFrames.OfflineParsed.KeepAlive -> {
                        if (!frame.ack) io.writeEncrypted(ch, QsFrames.encodeKeepAlive(ack = true, frame.seqNum))
                    }
                    is QsFrames.OfflineParsed.Disconnect -> return Outcome.Cancelled
                    is QsFrames.OfflineParsed.PayloadTransfer -> {
                        val assembled = acceptBytesChunk(frame, bytesBufs) ?: continue
                        when (val sf = QsFrames.parseShareFrame(assembled)) {
                            is QsFrames.ShareParsed.Response -> accepted = sf.status == 1
                            QsFrames.ShareParsed.Cancel -> return Outcome.Cancelled
                            else -> {}
                        }
                    }
                    else -> {}
                }
            }
            if (cancelled.get()) return Outcome.Cancelled
            if (accepted != true) {
                sendSafeDisconnect(ch, io, socket)
                return Outcome.Rejected
            }

            // 6. Stream FILE and text payloads
            val totalBytes = files.sumOf { it.meta.size.coerceAtLeast(0L) } +
                texts.sumOf { it.meta.size.coerceAtLeast(0L) }
            val totalItems = files.size + texts.size
            var itemIdx = 0
            var doneBytes = 0L
            val buf = ByteArray(65_536)

            for (f in files) {
                if (cancelled.get()) return Outcome.Cancelled
                itemIdx++
                onProgress(doneBytes, totalBytes, f.meta.name)
                onProgressDetail?.invoke(doneBytes, totalBytes, f.meta.name, itemIdx, totalItems)
                var offset = 0L
                f.openStream().use { stream ->
                    while (!cancelled.get()) {
                        val n = stream.read(buf)
                        if (n <= 0) break
                        val chunk = if (n == buf.size) buf.copyOf() else buf.copyOf(n)
                        val frame = QsFrames.encodePayloadTransfer(
                            payloadId = f.meta.payloadId,
                            payloadType = QsFrames.PAYLOAD_FILE,
                            totalSize = f.meta.size,
                            offset = offset,
                            body = chunk,
                            lastChunk = false,
                            fileName = f.meta.name,
                            parentFolder = f.meta.parentFolder.takeIf { it.isNotEmpty() },
                        )
                        io.writeEncrypted(ch, frame)
                        offset += n
                        doneBytes += n
                        onProgress(doneBytes, totalBytes, f.meta.name)
                        onProgressDetail?.invoke(doneBytes, totalBytes, f.meta.name, itemIdx, totalItems)
                    }
                }
                if (cancelled.get()) {
                    runCatching { io.writeEncrypted(ch, QsFrames.encodePayloadCancel(f.meta.payloadId, offset)) }
                    return Outcome.Cancelled
                }
                val term = QsFrames.encodePayloadTransfer(
                    payloadId = f.meta.payloadId,
                    payloadType = QsFrames.PAYLOAD_FILE,
                    totalSize = f.meta.size,
                    offset = offset,
                    body = ByteArray(0),
                    lastChunk = true,
                    fileName = f.meta.name,
                    parentFolder = f.meta.parentFolder.takeIf { it.isNotEmpty() },
                )
                io.writeEncrypted(ch, term)
            }

            for (t in texts) {
                if (cancelled.get()) return Outcome.Cancelled
                itemIdx++
                val bytes = t.text.toByteArray(StandardCharsets.UTF_8)
                sendBytesPayload(ch, io, t.meta.payloadId, bytes)
                doneBytes += bytes.size
                onProgress(doneBytes, totalBytes, t.meta.title)
                onProgressDetail?.invoke(doneBytes, totalBytes, t.meta.title, itemIdx, totalItems)
            }

            sendSafeDisconnect(ch, io, socket)
            return Outcome.Success
        } catch (e: Exception) {
            return if (cancelled.get()) Outcome.Cancelled else Outcome.Failed(e.message ?: e.javaClass.simpleName, preHandshake = !pinShown)
        } finally {
            keepAlive?.stop()
            io.close()
        }
    }

    private fun sendSafeDisconnect(ch: SecureChannel, io: FramedIo, socket: Socket) {
        runCatching {
            io.writeEncrypted(ch, QsFrames.encodeDisconnection(requestSafe = true, ackSafe = false))
            socket.soTimeout = 500
            while (!cancelled.get()) {
                val frame = QsFrames.parseOfflineFrame(ch.decrypt(io.readFrame()))
                if (frame is QsFrames.OfflineParsed.Disconnect) break
            }
        }
    }
}

private fun acceptBytesChunk(
    frame: QsFrames.OfflineParsed.PayloadTransfer,
    buffers: MutableMap<Long, ByteArrayOutputStream>,
): ByteArray? {
    if (frame.packetType != 1 || frame.payloadType != QsFrames.PAYLOAD_BYTES) return null
    val bos = buffers.getOrPut(frame.payloadId) { ByteArrayOutputStream() }
    if (frame.body.isNotEmpty()) {
        if (bos.size() + frame.body.size > 1_048_576) {
            buffers.remove(frame.payloadId)
            throw IllegalStateException("Control payload too large")
        }
        bos.write(frame.body)
    }
    if ((frame.flags and QsFrames.CHUNK_LAST) != 0) {
        buffers.remove(frame.payloadId)
        return bos.toByteArray()
    }
    return null
}

private val payloadCounter = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
private fun nextPayloadId(): Long = payloadCounter.incrementAndGet() and 0x7FFF_FFFF_FFFF_FFFFL
