package dev.astradrop.quickshare

import java.nio.charset.StandardCharsets
import java.util.Base64

/**
 * Pure-JVM codecs for Quick Share mDNS instance names, EndpointInfo blobs,
 * Nearby Connections OfflineFrames, and Quick Share wire_format Frames.
 */
object QsFrames {
    const val SERVICE_TYPE = "_FC9F5ED42C8A._tcp"
    val SERVICE_ID_HASH = byteArrayOf(0xFC.toByte(), 0x9F.toByte(), 0x5E)

    const val BLE_SERVICE_UUID = "0000FE2C-0000-1000-8000-00805F9B34FB"
    const val BLE_FAST_ADV_UUID = "0000FEF3-0000-1000-8000-00805F9B34FB"
    val BLE_TRIGGER_PREFIX = byteArrayOf(
        0xFC.toByte(), 0x12, 0x8E.toByte(), 0x00, 0x42,
        0, 0, 0, 0, 0, 0, 0, 0, 0,
    )

    const val DEVICE_UNKNOWN = 0
    const val DEVICE_PHONE = 1
    const val DEVICE_TABLET = 2
    const val DEVICE_LAPTOP = 3
    const val DEVICE_CAR = 4
    const val DEVICE_FOLDABLE = 5
    const val DEVICE_XR = 6

    const val MEDIUM_WIFI_LAN = 5

    const val PAYLOAD_BYTES = 1
    const val PAYLOAD_FILE = 2
    const val PAYLOAD_STREAM = 3

    const val CHUNK_LAST = 1

    const val KEEP_ALIVE_INTERVAL_MS = 10_000
    const val KEEP_ALIVE_TIMEOUT_MS = 600_000

    private const val ENDPOINT_CHARS = "ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789"
    private const val MAX_DEVICE_NAME_BYTES = 19

    data class EndpointInfo(
        val deviceType: Int,
        val hidden: Boolean,
        val deviceName: String?,
    )

    data class QsFileMeta(
        val id: Long,
        val payloadId: Long,
        val name: String,
        val mime: String,
        val size: Long,
        val type: Int = fileTypeForMime(mime),
        val parentFolder: String = "",
    )

    data class QsTextMeta(
        val id: Long,
        val payloadId: Long,
        val title: String,
        val size: Long,
        val type: Int = if (title.startsWith("http://", true) || title.startsWith("https://", true)) 2 else 1,
    )

    sealed class OfflineParsed {
        data class ConnReq(
            val endpointId: String,
            val endpointName: String,
            val endpointInfo: EndpointInfo?,
            val mediums: List<Int>,
        ) : OfflineParsed()

        data class ConnResp(val accept: Boolean) : OfflineParsed()

        data class PayloadTransfer(
            val packetType: Int,
            val payloadId: Long,
            val payloadType: Int,
            val totalSize: Long,
            val flags: Int,
            val offset: Long,
            val body: ByteArray,
            val controlEvent: Int = 0,
        ) : OfflineParsed()

        data class KeepAlive(val ack: Boolean, val seqNum: Int) : OfflineParsed()
        data class Disconnect(val requestSafe: Boolean, val ackSafe: Boolean) : OfflineParsed()
        object Other : OfflineParsed()
    }

    sealed class ShareParsed {
        data class Introduction(
            val files: List<QsFileMeta>,
            val texts: List<QsTextMeta>,
        ) : ShareParsed()

        data class Response(val status: Int) : ShareParsed()
        object PairedKeyEncryption : ShareParsed()
        data class PairedKeyResult(val status: Int) : ShareParsed()
        object Cancel : ShareParsed()
        object Other : ShareParsed()
    }

    fun randomEndpointId(): String = buildString(4) {
        val bytes = QsCrypto.randomBytes(4)
        for (b in bytes) append(ENDPOINT_CHARS[(b.toInt() and 0xFF) % ENDPOINT_CHARS.length])
    }

    fun encodeInstanceName(endpointId: String): String {
        val idBytes = endpointId.toByteArray(StandardCharsets.US_ASCII)
        require(idBytes.size == 4) { "Endpoint ID must be 4 ASCII chars" }
        val raw = ByteArray(10)
        raw[0] = 0x23 // PCP_P2P_POINT_TO_POINT (version=1, pcp=3)
        System.arraycopy(idBytes, 0, raw, 1, 4)
        System.arraycopy(SERVICE_ID_HASH, 0, raw, 5, 3)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw)
    }

    fun decodeInstanceName(instanceName: String): String? {
        val decoded = runCatching { Base64.getUrlDecoder().decode(instanceName.trim()) }.getOrNull() ?: return null
        if (decoded.size < 8) return null
        if ((decoded[0].toInt() and 0x1F) !in 1..3) return null // P2P_STAR / CLUSTER / POINT_TO_POINT
        if (decoded[5] != SERVICE_ID_HASH[0] || decoded[6] != SERVICE_ID_HASH[1] || decoded[7] != SERVICE_ID_HASH[2]) {
            return null
        }
        return String(decoded, 1, 4, StandardCharsets.US_ASCII)
    }

    fun clampUtf8(text: String, maxBytes: Int = MAX_DEVICE_NAME_BYTES): ByteArray {
        val clean = text.trim().ifEmpty { "AstraDrop" }
        var i = 0
        var lastGood = 0
        while (i < clean.length) {
            val cp = clean.codePointAt(i)
            val charLen = Character.charCount(cp)
            val nextEnd = i + charLen
            if (clean.substring(0, nextEnd).toByteArray(StandardCharsets.UTF_8).size > maxBytes) break
            lastGood = nextEnd
            i = nextEnd
        }
        return clean.substring(0, lastGood).toByteArray(StandardCharsets.UTF_8)
    }

    fun encodeEndpointInfo(deviceName: String, deviceType: Int = DEVICE_PHONE): ByteArray {
        val nameBytes = clampUtf8(deviceName)
        val out = ByteArray(1 + 16 + 1 + nameBytes.size)
        out[0] = ((1 shl 5) or ((deviceType and 0x07) shl 1)).toByte()
        val saltAndKey = QsCrypto.randomBytes(16)
        System.arraycopy(saltAndKey, 0, out, 1, 16)
        out[17] = nameBytes.size.toByte()
        System.arraycopy(nameBytes, 0, out, 18, nameBytes.size)
        return out
    }

    fun decodeEndpointInfo(bytes: ByteArray): EndpointInfo? {
        if (bytes.size < 17) return null
        val b0 = bytes[0].toInt() and 0xFF
        val hidden = ((b0 ushr 4) and 0x01) == 1
        val deviceType = (b0 ushr 1) and 0x07
        if (hidden) return EndpointInfo(deviceType = deviceType, hidden = true, deviceName = null)
        if (bytes.size < 18) return null
        val len = bytes[17].toInt() and 0xFF
        if (18 + len > bytes.size) return null
        val name = String(bytes, 18, len, StandardCharsets.UTF_8)
        return EndpointInfo(deviceType = deviceType, hidden = false, deviceName = name)
    }

    fun decodeEndpointInfoBase64(encoded: String): EndpointInfo? {
        val bytes = runCatching { Base64.getUrlDecoder().decode(encoded.trim()) }.getOrNull() ?: return null
        return decodeEndpointInfo(bytes)
    }

    fun encodeEndpointInfoBase64(deviceName: String, deviceType: Int = DEVICE_PHONE): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(encodeEndpointInfo(deviceName, deviceType))

    fun buildBleTriggerServiceData(endpointId: String): ByteArray {
        require(endpointId.isNotEmpty()) { "endpointId must not be empty" }
        val out = ByteArray(BLE_TRIGGER_PREFIX.size + 1 + 8)
        System.arraycopy(BLE_TRIGGER_PREFIX, 0, out, 0, BLE_TRIGGER_PREFIX.size)
        out[BLE_TRIGGER_PREFIX.size] = QsCrypto.randomBytes(1)[0]
        val hash = QsCrypto.sha256(endpointId.toByteArray(StandardCharsets.UTF_8))
        System.arraycopy(hash, 0, out, BLE_TRIGGER_PREFIX.size + 1, 8)
        return out
    }

    fun buildBleFastAdvertisement(
        endpointId: String,
        endpointInfo: ByteArray,
        compactHidden: Boolean = true,
    ): ByteArray {
        val epBytes = endpointId.toByteArray(StandardCharsets.US_ASCII)
        require(epBytes.size == 4) { "Endpoint ID must be 4 ASCII chars" }
        require(endpointInfo.size >= 17) { "EndpointInfo too short: ${endpointInfo.size}" }
        val info = if (compactHidden) {
            ByteArray(17).also {
                System.arraycopy(endpointInfo, 0, it, 0, 17)
                it[0] = (it[0].toInt() or 0x10).toByte() // hidden bit so compact frame fits legacy 31B scan response
            }
        } else {
            endpointInfo
        }
        val body = ByteArray(1 + 4 + 1 + info.size)
        body[0] = 0x23
        System.arraycopy(epBytes, 0, body, 1, 4)
        body[5] = info.size.toByte()
        System.arraycopy(info, 0, body, 6, info.size)
        val deviceToken = QsCrypto.sha256(body)
        val out = ByteArray(2 + body.size + 2)
        out[0] = 0x4A
        out[1] = body.size.toByte()
        System.arraycopy(body, 0, out, 2, body.size)
        out[2 + body.size] = deviceToken[0]
        out[2 + body.size + 1] = deviceToken[1]
        return out
    }

    fun fileTypeForMime(mime: String): Int {
        val m = mime.lowercase()
        return when {
            m.startsWith("image/") -> 1
            m.startsWith("video/") -> 2
            m == "application/vnd.android.package-archive" -> 3
            m.startsWith("audio/") -> 4
            m == "text/vcard" || m == "text/x-vcard" -> 6
            m == "application/pdf" || m.startsWith("text/") ||
                m == "application/msword" || m.startsWith("application/vnd.openxmlformats-officedocument.") -> 5
            else -> 0
        }
    }

    fun deviceTypeLabel(type: Int): String = when (type) {
        DEVICE_PHONE -> "Phone"
        DEVICE_TABLET -> "Tablet"
        DEVICE_LAPTOP -> "Laptop"
        DEVICE_CAR -> "Car"
        DEVICE_FOLDABLE -> "Foldable"
        DEVICE_XR -> "XR"
        else -> "Device"
    }

    // ---- Nearby Connections OfflineFrame builders ----

    fun encodeConnectionRequest(
        endpointId: String,
        endpointInfo: ByteArray,
        mediums: List<Int> = listOf(MEDIUM_WIFI_LAN),
        nonce: Int = 0,
        supports5Ghz: Boolean = false,
    ): ByteArray {
        val legacyName = decodeEndpointInfo(endpointInfo)?.deviceName.orEmpty()
        return wrapOffline(1) {
            msg(2) {
                string(1, endpointId)
                string(2, legacyName)
                int32(4, nonce)
                for (m in mediums) int32(5, m)
                bytes(6, endpointInfo)
                msg(7) {
                    bool(1, supports5Ghz)
                    bool(4, false)
                    bool(5, false)
                    int32(6, -1)
                }
                int32(8, KEEP_ALIVE_INTERVAL_MS)
                int32(9, KEEP_ALIVE_TIMEOUT_MS)
                msg(12) {
                    string(1, endpointId)
                    int32(2, 1) // CONNECTIONS_ENDPOINT
                    bytes(4, endpointInfo)
                }
            }
        }
    }

    fun encodeConnectionResponse(accept: Boolean): ByteArray = wrapOffline(2) {
        msg(3) {
            int32(1, if (accept) 0 else 8004)
            int32(3, if (accept) 1 else 2)
            msg(4) { int32(1, 1) } // OsInfo.OsType.ANDROID
            int32(5, 0) // multiplex_socket_bitmask
            int32(7, 1) // safe_to_disconnect_version
            int32(9, KEEP_ALIVE_TIMEOUT_MS)
        }
    }

    fun encodePayloadTransfer(
        payloadId: Long,
        payloadType: Int,
        totalSize: Long,
        offset: Long,
        body: ByteArray,
        lastChunk: Boolean,
        fileName: String? = null,
        parentFolder: String? = null,
    ): ByteArray = wrapOffline(3) {
        msg(4) {
            int32(1, 1) // PacketType.DATA
            msg(2) {
                varint(1, payloadId)
                int32(2, payloadType)
                varint(3, totalSize)
                bool(4, false)
                if (!fileName.isNullOrEmpty()) string(5, fileName)
                if (!parentFolder.isNullOrEmpty()) string(6, parentFolder)
            }
            msg(3) {
                int32(1, if (lastChunk) CHUNK_LAST else 0)
                varint(2, offset)
                bytes(3, body)
            }
        }
    }

    fun encodePayloadCancel(payloadId: Long, offset: Long = 0L): ByteArray = wrapOffline(3) {
        msg(4) {
            int32(1, 2) // PacketType.CONTROL
            msg(2) {
                varint(1, payloadId)
                int32(2, PAYLOAD_FILE)
            }
            msg(4) {
                int32(1, 2) // PAYLOAD_CANCELED
                varint(2, offset)
            }
        }
    }

    fun encodeKeepAlive(ack: Boolean, seqNum: Int = 0): ByteArray = wrapOffline(5) {
        msg(6) {
            bool(1, ack)
            int32(2, seqNum)
        }
    }

    fun encodeDisconnection(requestSafe: Boolean = false, ackSafe: Boolean = false): ByteArray = wrapOffline(6) {
        msg(7) {
            bool(1, requestSafe)
            bool(2, ackSafe)
        }
    }

    fun parseOfflineFrame(bytes: ByteArray): OfflineParsed {
        var v1Reader: ProtoReader? = null
        val root = ProtoReader(bytes)
        while (true) {
            val tag = root.nextTag()
            if (tag == 0) break
            when (root.field(tag)) {
                2 -> v1Reader = root.readSub()
                else -> root.skip(root.wire(tag))
            }
        }
        val v1 = v1Reader ?: return OfflineParsed.Other
        var frameType = 0
        var req: ProtoReader? = null
        var resp: ProtoReader? = null
        var pt: ProtoReader? = null
        var ka: ProtoReader? = null
        var disc: ProtoReader? = null
        while (true) {
            val tag = v1.nextTag()
            if (tag == 0) break
            when (v1.field(tag)) {
                1 -> frameType = v1.readInt32()
                2 -> req = v1.readSub()
                3 -> resp = v1.readSub()
                4 -> pt = v1.readSub()
                6 -> ka = v1.readSub()
                7 -> disc = v1.readSub()
                else -> v1.skip(v1.wire(tag))
            }
        }
        return when (frameType) {
            1 -> parseConnReq(req)
            2 -> parseConnResp(resp)
            3 -> parsePayloadTransfer(pt)
            5 -> parseKeepAlive(ka)
            6 -> parseDisconnect(disc)
            else -> OfflineParsed.Other
        }
    }

    private fun parseConnReq(r: ProtoReader?): OfflineParsed {
        r ?: return OfflineParsed.Other
        var endpointId = ""
        var endpointName = ""
        var infoBytes: ByteArray? = null
        val mediums = mutableListOf<Int>()
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> endpointId = r.readString()
                2 -> endpointName = r.readString()
                5 -> mediums.add(r.readInt32())
                6 -> infoBytes = r.readBytes()
                else -> r.skip(r.wire(tag))
            }
        }
        return OfflineParsed.ConnReq(
            endpointId = endpointId,
            endpointName = endpointName,
            endpointInfo = infoBytes?.let { decodeEndpointInfo(it) },
            mediums = mediums,
        )
    }

    private fun parseConnResp(r: ProtoReader?): OfflineParsed {
        r ?: return OfflineParsed.Other
        var legacyStatus = 0
        var responseStatus = 0
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> legacyStatus = r.readInt32()
                3 -> responseStatus = r.readInt32()
                else -> r.skip(r.wire(tag))
            }
        }
        val accepted = if (responseStatus != 0) responseStatus == 1 else legacyStatus == 0
        return OfflineParsed.ConnResp(accepted)
    }

    private fun parsePayloadTransfer(r: ProtoReader?): OfflineParsed {
        r ?: return OfflineParsed.Other
        var packetType = 0
        var payloadId = 0L
        var payloadType = 0
        var totalSize = -1L
        var flags = 0
        var offset = 0L
        var body = ByteArray(0)
        var controlEvent = 0
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> packetType = r.readInt32()
                2 -> {
                    val h = r.readSub()
                    while (true) {
                        val ht = h.nextTag()
                        if (ht == 0) break
                        when (h.field(ht)) {
                            1 -> payloadId = h.readVarint()
                            2 -> payloadType = h.readInt32()
                            3 -> totalSize = h.readVarint()
                            else -> h.skip(h.wire(ht))
                        }
                    }
                }
                3 -> {
                    val c = r.readSub()
                    while (true) {
                        val ct = c.nextTag()
                        if (ct == 0) break
                        when (c.field(ct)) {
                            1 -> flags = c.readInt32()
                            2 -> offset = c.readVarint()
                            3 -> body = c.readBytes()
                            else -> c.skip(c.wire(ct))
                        }
                    }
                }
                4 -> {
                    val cm = r.readSub()
                    while (true) {
                        val mt = cm.nextTag()
                        if (mt == 0) break
                        when (cm.field(mt)) {
                            1 -> controlEvent = cm.readInt32()
                            else -> cm.skip(cm.wire(mt))
                        }
                    }
                }
                else -> r.skip(r.wire(tag))
            }
        }
        return OfflineParsed.PayloadTransfer(
            packetType = packetType,
            payloadId = payloadId,
            payloadType = payloadType,
            totalSize = totalSize,
            flags = flags,
            offset = offset,
            body = body,
            controlEvent = controlEvent,
        )
    }

    private fun parseKeepAlive(r: ProtoReader?): OfflineParsed {
        if (r == null) return OfflineParsed.KeepAlive(false, 0)
        var ack = false
        var seq = 0
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> ack = r.readBool()
                2 -> seq = r.readInt32()
                else -> r.skip(r.wire(tag))
            }
        }
        return OfflineParsed.KeepAlive(ack, seq)
    }

    private fun parseDisconnect(r: ProtoReader?): OfflineParsed {
        if (r == null) return OfflineParsed.Disconnect(false, false)
        var reqSafe = false
        var ackSafe = false
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> reqSafe = r.readBool()
                2 -> ackSafe = r.readBool()
                else -> r.skip(r.wire(tag))
            }
        }
        return OfflineParsed.Disconnect(reqSafe, ackSafe)
    }

    // ---- Quick Share wire_format.proto Frame builders ----

    fun encodePairedKeyEncryption(): ByteArray = wrapShare(3) {
        msg(4) {
            bytes(1, QsCrypto.randomBytes(72))
            bytes(2, QsCrypto.randomBytes(6))
        }
    }

    fun encodePairedKeyResult(status: Int = 3, osType: Int = 1): ByteArray = wrapShare(4) {
        msg(5) {
            int32(1, status) // UNABLE = 3
            int32(2, osType) // ANDROID = 1
        }
    }

    fun encodeIntroduction(files: List<QsFileMeta>, texts: List<QsTextMeta>): ByteArray = wrapShare(1) {
        msg(2) {
            for (f in files) {
                msg(1) {
                    string(1, f.name)
                    int32(2, f.type)
                    varint(3, f.payloadId)
                    varint(4, f.size)
                    string(5, f.mime)
                    varint(6, f.id)
                    if (f.parentFolder.isNotEmpty()) string(7, f.parentFolder)
                }
            }
            for (t in texts) {
                msg(2) {
                    string(2, t.title)
                    int32(3, t.type)
                    varint(4, t.payloadId)
                    varint(5, t.size)
                    varint(6, t.id)
                }
            }
            int32(8, 1) // SharingUseCase.NEARBY_SHARE
        }
    }

    fun encodeShareResponse(accept: Boolean): ByteArray = wrapShare(2) {
        msg(3) {
            int32(1, if (accept) 1 else 2) // ACCEPT = 1, REJECT = 2
        }
    }

    fun encodeCancel(): ByteArray = wrapShare(6) {}

    fun parseShareFrame(bytes: ByteArray): ShareParsed {
        var v1Reader: ProtoReader? = null
        val root = ProtoReader(bytes)
        while (true) {
            val tag = root.nextTag()
            if (tag == 0) break
            when (root.field(tag)) {
                2 -> v1Reader = root.readSub()
                else -> root.skip(root.wire(tag))
            }
        }
        val v1 = v1Reader ?: return ShareParsed.Other
        var frameType = 0
        var intro: ProtoReader? = null
        var resp: ProtoReader? = null
        var pkr: ProtoReader? = null
        while (true) {
            val tag = v1.nextTag()
            if (tag == 0) break
            when (v1.field(tag)) {
                1 -> frameType = v1.readInt32()
                2 -> intro = v1.readSub()
                3 -> resp = v1.readSub()
                5 -> pkr = v1.readSub()
                else -> v1.skip(v1.wire(tag))
            }
        }
        return when (frameType) {
            1 -> parseIntroduction(intro)
            2 -> parseShareResponse(resp)
            3 -> ShareParsed.PairedKeyEncryption
            4 -> parsePairedKeyResult(pkr)
            6 -> ShareParsed.Cancel
            else -> ShareParsed.Other
        }
    }

    private fun parseIntroduction(r: ProtoReader?): ShareParsed {
        r ?: return ShareParsed.Other
        val files = mutableListOf<QsFileMeta>()
        val texts = mutableListOf<QsTextMeta>()
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> files.add(parseFileMeta(r.readSub()))
                2 -> texts.add(parseTextMeta(r.readSub()))
                else -> r.skip(r.wire(tag))
            }
        }
        return ShareParsed.Introduction(files, texts)
    }

    private fun parseFileMeta(r: ProtoReader): QsFileMeta {
        var name = "file"
        var type = 0
        var payloadId = 0L
        var size = 0L
        var mime = "application/octet-stream"
        var id = 0L
        var parentFolder = ""
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> name = r.readString()
                2 -> type = r.readInt32()
                3 -> payloadId = r.readVarint()
                4 -> size = r.readVarint()
                5 -> mime = r.readString()
                6 -> id = r.readVarint()
                7 -> parentFolder = r.readString()
                else -> r.skip(r.wire(tag))
            }
        }
        return QsFileMeta(id, payloadId, name, mime, size, type, parentFolder)
    }

    private fun parseTextMeta(r: ProtoReader): QsTextMeta {
        var title = ""
        var type = 1
        var payloadId = 0L
        var size = 0L
        var id = 0L
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                2 -> title = r.readString()
                3 -> type = r.readInt32()
                4 -> payloadId = r.readVarint()
                5 -> size = r.readVarint()
                6 -> id = r.readVarint()
                else -> r.skip(r.wire(tag))
            }
        }
        return QsTextMeta(id, payloadId, title, size, type)
    }

    private fun parseShareResponse(r: ProtoReader?): ShareParsed {
        r ?: return ShareParsed.Response(0)
        var status = 0
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> status = r.readInt32()
                else -> r.skip(r.wire(tag))
            }
        }
        return ShareParsed.Response(status)
    }

    private fun parsePairedKeyResult(r: ProtoReader?): ShareParsed {
        if (r == null) return ShareParsed.PairedKeyResult(0)
        var status = 0
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> status = r.readInt32()
                else -> r.skip(r.wire(tag))
            }
        }
        return ShareParsed.PairedKeyResult(status)
    }

    private inline fun wrapOffline(v1Type: Int, crossinline block: ProtoWriter.() -> Unit): ByteArray =
        ProtoWriter().apply {
            int32(1, 1) // OfflineFrame.Version.V1
            msg(2) {
                int32(1, v1Type)
                block()
            }
        }.toByteArray()

    private inline fun wrapShare(v1Type: Int, crossinline block: ProtoWriter.() -> Unit): ByteArray =
        ProtoWriter().apply {
            int32(1, 1) // Frame.Version.V1
            msg(2) {
                int32(1, v1Type)
                block()
            }
        }.toByteArray()
}
