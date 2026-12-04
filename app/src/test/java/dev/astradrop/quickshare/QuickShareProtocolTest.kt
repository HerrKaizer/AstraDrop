package dev.astradrop.quickshare

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.ServerSocket
import java.nio.charset.StandardCharsets
import java.security.interfaces.ECPublicKey
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

class QuickShareProtocolTest {

    @Test
    fun protoWireRoundTripAndUnknownFields() {
        val wire = ProtoWriter().apply {
            int32(1, 150)
            varint(2, 9876543210L)
            string(3, "AstraDrop")
            bytes(4, byteArrayOf(1, 2, 3, 4))
            bool(5, true)
            msg(6) {
                int32(1, -1)
                string(2, "nested")
            }
            // unknown field with wire type 2 to verify skipping
            string(99, "skip-me")
        }.toByteArray()

        val r = ProtoReader(wire)
        var f1 = 0
        var f2 = 0L
        var f3 = ""
        var f4 = ByteArray(0)
        var f5 = false
        var sub1 = 0
        var sub2 = ""

        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> f1 = r.readInt32()
                2 -> f2 = r.readVarint()
                3 -> f3 = r.readString()
                4 -> f4 = r.readBytes()
                5 -> f5 = r.readBool()
                6 -> {
                    val sub = r.readSub()
                    while (true) {
                        val st = sub.nextTag()
                        if (st == 0) break
                        when (sub.field(st)) {
                            1 -> sub1 = sub.readInt32()
                            2 -> sub2 = sub.readString()
                            else -> sub.skip(sub.wire(st))
                        }
                    }
                }
                else -> r.skip(r.wire(tag))
            }
        }

        assertEquals(150, f1)
        assertEquals(9876543210L, f2)
        assertEquals("AstraDrop", f3)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), f4)
        assertTrue(f5)
        assertEquals(-1, sub1)
        assertEquals("nested", sub2)
    }

    @Test
    fun hkdfRfc5869TestCase1() {
        val ikm = ByteArray(22) { 0x0b }
        val salt = ByteArray(13) { it.toByte() }
        val info = ByteArray(10) { (0xf0 + it).toByte() }
        val okm = QsCrypto.hkdfSha256(ikm, salt, info, 42)
        val expected = hex("3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865")
        assertArrayEquals(expected, okm)
    }

    @Test
    fun fourDigitPinUsesSignedBytes() {
        assertEquals("0000", QsCrypto.toFourDigitPin(ByteArray(0)))
        // Signed 0xFF is -1 -> abs(-1 % 9973) = 1 -> "0001" (unsigned 255 would yield "0255")
        assertEquals("0001", QsCrypto.toFourDigitPin(byteArrayOf((-1).toByte())))
        val sample = ByteArray(32) { i -> (i * 17 - 100).toByte() }
        val pin = QsCrypto.toFourDigitPin(sample)
        assertEquals(4, pin.length)
        assertTrue(pin.all { it.isDigit() })
    }

    @Test
    fun p256GenericPublicKeyRoundTripAndInvalidCurveCheck() {
        val kp = QsCrypto.generateP256KeyPair()
        val pub = kp.public as ECPublicKey
        val encoded = QsCrypto.encodeGenericPublicKey(pub)
        val decoded = QsCrypto.decodeGenericPublicKey(encoded)
        assertEquals(pub.w.affineX, decoded.w.affineX)
        assertEquals(pub.w.affineY, decoded.w.affineY)

        // Flip y coordinate by +1 so the point no longer lies on P-256
        val badY = pub.w.affineY.add(BigInteger.ONE).toByteArray()
        val badEncoded = ProtoWriter().apply {
            int32(1, 1)
            msg(2) {
                bytes(1, pub.w.affineX.toByteArray())
                bytes(2, badY)
            }
        }.toByteArray()
        try {
            QsCrypto.decodeGenericPublicKey(badEncoded)
            fail("Expected invalid curve point to be rejected")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun ukey2HandshakeAndSecureChannelLoopback() {
        val client = Ukey2Handshake(Ukey2Handshake.Role.CLIENT)
        val server = Ukey2Handshake(Ukey2Handshake.Role.SERVER)

        val m1 = client.buildClientInit()
        server.handleClientInit(m1)
        val m2 = server.buildServerInit()
        client.handleServerInit(m2)
        val m3 = client.buildClientFinish()
        server.handleClientFinish(m3)

        val cRes = client.deriveResult()
        val sRes = server.deriveResult()
        assertEquals(cRes.pin, sRes.pin)
        assertArrayEquals(cRes.authBytes, sRes.authBytes)

        val msg1 = "hello server".toByteArray(StandardCharsets.UTF_8)
        val enc1 = cRes.channel.encrypt(msg1)
        assertArrayEquals(msg1, sRes.channel.decrypt(enc1))

        val msg2 = "hello client".toByteArray(StandardCharsets.UTF_8)
        val enc2 = sRes.channel.encrypt(msg2)
        assertArrayEquals(msg2, cRes.channel.decrypt(enc2))

        // Replay must fail sequence check
        try {
            cRes.channel.decrypt(enc2)
            fail("Replay should fail sequence check")
        } catch (_: IllegalArgumentException) {
        }

        // Tamper signature must fail HMAC check
        val enc3 = cRes.channel.encrypt(byteArrayOf(1, 2, 3))
        enc3[enc3.lastIndex] = (enc3[enc3.lastIndex].toInt() xor 0xFF).toByte()
        try {
            sRes.channel.decrypt(enc3)
            fail("Tampered frame should fail HMAC")
        } catch (_: IllegalArgumentException) {
        }
    }

    @Test
    fun instanceNameAndEndpointInfoUtf8Clamping() {
        val ep = "AB12"
        val inst = QsFrames.encodeInstanceName(ep)
        assertEquals(ep, QsFrames.decodeInstanceName(inst))
        assertNull(QsFrames.decodeInstanceName("not-valid"))

        val info = QsFrames.encodeEndpointInfo("Pixel 9 Pro", QsFrames.DEVICE_PHONE)
        val parsed = QsFrames.decodeEndpointInfo(info)
        assertNotNull(parsed)
        assertEquals("Pixel 9 Pro", parsed!!.deviceName)
        assertEquals(QsFrames.DEVICE_PHONE, parsed.deviceType)
        assertEquals(false, parsed.hidden)

        // CJK + emoji truncation must stay <= 19 UTF-8 bytes without broken characters
        val longMixed = "我的手机📱🔥ExtraLongDeviceName"
        val clamped = QsFrames.clampUtf8(longMixed, 19)
        assertTrue(clamped.size <= 19)
        val decodedStr = String(clamped, StandardCharsets.UTF_8)
        assertTrue(!decodedStr.contains('\uFFFD'))
        assertTrue(longMixed.startsWith(decodedStr))
    }

    @Test
    fun bleTriggerAndFastAdvertisementFormats() {
        val trigger = QsFrames.buildBleTriggerServiceData("AB12")
        assertEquals(23, trigger.size)
        assertEquals(0xFC.toByte(), trigger[0])
        assertEquals(0x12.toByte(), trigger[1])
        assertEquals(0x8E.toByte(), trigger[2])
        assertEquals(0x00.toByte(), trigger[3])
        assertEquals(0x42.toByte(), trigger[4])
        val expectedTail = QsCrypto.sha256("AB12".toByteArray(StandardCharsets.UTF_8)).copyOf(8)
        assertArrayEquals(expectedTail, trigger.copyOfRange(15, 23))

        val epInfo = QsFrames.encodeEndpointInfo("vivo X300 Ultra", QsFrames.DEVICE_PHONE)
        val compact = QsFrames.buildBleFastAdvertisement("AB12", epInfo, compactHidden = true)
        assertEquals(27, compact.size)
        assertEquals(0x4A.toByte(), compact[0])
        assertEquals(23.toByte(), compact[1])
        assertEquals(0x23.toByte(), compact[2])
        assertEquals("AB12", String(compact, 3, 4, StandardCharsets.US_ASCII))
        assertEquals(17.toByte(), compact[7])
        assertEquals((epInfo[0].toInt() or 0x10).toByte(), compact[8])
        assertArrayEquals(epInfo.copyOfRange(1, 17), compact.copyOfRange(9, 25))
        val expectedToken = QsCrypto.sha256(compact.copyOfRange(2, 25)).copyOf(2)
        assertArrayEquals(expectedToken, compact.copyOfRange(25, 27))

        val visible = QsFrames.buildBleFastAdvertisement("AB12", epInfo, compactHidden = false)
        assertEquals(2 + 6 + epInfo.size + 2, visible.size)
        assertEquals(0x4A.toByte(), visible[0])
        assertEquals(epInfo.size.toByte(), visible[7])
        assertArrayEquals(epInfo, visible.copyOfRange(8, 8 + epInfo.size))
    }

    @Test
    fun sessionFullFileAndTextTransferLoopback() {
        val payloadSize = 180 * 1024
        val fileBytes = ByteArray(payloadSize) { i -> ((i * 31 + 7) and 0xFF).toByte() }
        val urlText = "https://astradrop.dev/hello"

        val receivedFiles = HashMap<Long, ByteArray>()
        val serverPin = AtomicReference<String>("")
        val clientPin = AtomicReference<String>("")

        val ss = ServerSocket(0)
        val exec = Executors.newFixedThreadPool(2)
        try {
            val serverFuture = exec.submit<QsInboundSession.InboundResult?> {
                val sock = ss.accept()
                val sinkFactory = object : QsInboundSession.SinkFactory {
                    override fun openFile(meta: QsFrames.QsFileMeta): QsInboundSession.FileSink {
                        val bos = ByteArrayOutputStream()
                        return object : QsInboundSession.FileSink {
                            override fun write(bytes: ByteArray, offset: Int, len: Int) {
                                bos.write(bytes, offset, len)
                            }
                            override fun finish() {
                                receivedFiles[meta.payloadId] = bos.toByteArray()
                            }
                            override fun abort() {}
                        }
                    }
                }
                QsInboundSession(
                    socket = sock,
                    sinkFactory = sinkFactory,
                    onOffer = { offer, respond ->
                        serverPin.set(offer.pin)
                        respond(true)
                    },
                ).run()
            }

            val clientFuture = exec.submit<QsOutboundSession.Outcome> {
                val fileMeta = QsFrames.QsFileMeta(
                    id = 1L,
                    payloadId = 101L,
                    name = "sample.bin",
                    mime = "application/octet-stream",
                    size = fileBytes.size.toLong(),
                )
                val textBytes = urlText.toByteArray(StandardCharsets.UTF_8)
                val textMeta = QsFrames.QsTextMeta(
                    id = 2L,
                    payloadId = 102L,
                    title = urlText,
                    size = textBytes.size.toLong(),
                )
                QsOutboundSession(
                    host = "127.0.0.1",
                    port = ss.localPort,
                    localEndpointId = "T3ST",
                    localEndpointInfo = QsFrames.encodeEndpointInfo("SenderPhone"),
                    files = listOf(QsOutboundSession.SendFile(fileMeta) { ByteArrayInputStream(fileBytes) }),
                    texts = listOf(QsOutboundSession.SendText(textMeta, urlText)),
                    onPinReady = { clientPin.set(it) },
                ).run()
            }

            val outRes = clientFuture.get(15, TimeUnit.SECONDS)
            val inRes = serverFuture.get(15, TimeUnit.SECONDS)

            assertEquals(QsOutboundSession.Outcome.Success, outRes)
            assertNotNull(inRes)
            assertEquals("SenderPhone", inRes!!.peerName)
            assertEquals(1, inRes.filesReceived)
            assertEquals(1, inRes.texts.size)
            assertEquals(urlText, inRes.texts[0].second)
            assertEquals(4, serverPin.get().length)
            assertEquals(serverPin.get(), clientPin.get())
            assertArrayEquals(fileBytes, receivedFiles[101L])
        } finally {
            runCatching { ss.close() }
            exec.shutdownNow()
        }
    }

    @Test
    fun sessionRejectLoopback() {
        val ss = ServerSocket(0)
        val exec = Executors.newFixedThreadPool(2)
        try {
            val serverFuture = exec.submit<QsInboundSession.InboundResult?> {
                val sock = ss.accept()
                val sinkFactory = object : QsInboundSession.SinkFactory {
                    override fun openFile(meta: QsFrames.QsFileMeta): QsInboundSession.FileSink =
                        throw AssertionError("Should not open sink when declined")
                }
                QsInboundSession(
                    socket = sock,
                    sinkFactory = sinkFactory,
                    onOffer = { _, respond -> respond(false) },
                ).run()
            }

            val clientFuture = exec.submit<QsOutboundSession.Outcome> {
                val textMeta = QsFrames.QsTextMeta(id = 1L, payloadId = 201L, title = "hi", size = 2L)
                QsOutboundSession(
                    host = "127.0.0.1",
                    port = ss.localPort,
                    localEndpointId = "T3ST",
                    localEndpointInfo = QsFrames.encodeEndpointInfo("SenderPhone"),
                    files = emptyList(),
                    texts = listOf(QsOutboundSession.SendText(textMeta, "hi")),
                    onPinReady = {},
                ).run()
            }

            assertEquals(QsOutboundSession.Outcome.Rejected, clientFuture.get(15, TimeUnit.SECONDS))
            assertNull(serverFuture.get(15, TimeUnit.SECONDS))
        } finally {
            runCatching { ss.close() }
            exec.shutdownNow()
        }
    }

    @Test
    fun selfServiceFilterDetectsOwnNameEndpointAndLocalIps() {
        val localIps = setOf("127.0.0.1", "192.168.0.101")
        assertTrue(
            QsEngine.isSelfService(
                rawName = "I1234567890AAA",
                peerEndpointId = "OTHR",
                peerHost = "192.168.0.55",
                localInstanceName = "I1234567890AAA",
                registeredInstanceName = "",
                localEndpointId = "ABCD",
                localIps = localIps,
            ),
        )
        assertTrue(
            QsEngine.isSelfService(
                rawName = "I1234567890AAA (1)",
                peerEndpointId = "OTHR",
                peerHost = "192.168.0.55",
                localInstanceName = "I1234567890AAA",
                registeredInstanceName = "I1234567890AAA (1)",
                localEndpointId = "ABCD",
                localIps = localIps,
            ),
        )
        assertTrue(
            QsEngine.isSelfService(
                rawName = "I9999999999AAA",
                peerEndpointId = "ABCD",
                peerHost = "192.168.0.55",
                localInstanceName = "I1234567890AAA",
                registeredInstanceName = "I1234567890AAA",
                localEndpointId = "ABCD",
                localIps = localIps,
            ),
        )
        assertTrue(
            QsEngine.isSelfService(
                rawName = "I9999999999AAA",
                peerEndpointId = "OTHR",
                peerHost = "127.0.0.1",
                localInstanceName = "I1234567890AAA",
                registeredInstanceName = "I1234567890AAA",
                localEndpointId = "ABCD",
                localIps = localIps,
            ),
        )
        assertTrue(
            QsEngine.isSelfService(
                rawName = "I9999999999AAA",
                peerEndpointId = "OTHR",
                peerHost = "192.168.0.101",
                localInstanceName = "I1234567890AAA",
                registeredInstanceName = "I1234567890AAA",
                localEndpointId = "ABCD",
                localIps = localIps,
            ),
        )
        assertFalse(
            QsEngine.isSelfService(
                rawName = "I9999999999AAA",
                peerEndpointId = "OTHR",
                peerHost = "192.168.0.55",
                localInstanceName = "I1234567890AAA",
                registeredInstanceName = "I1234567890AAA",
                localEndpointId = "ABCD",
                localIps = localIps,
            ),
        )
    }

    @Test
    fun encodedP256CoordinatesUsePositiveTwosComplement() {
        repeat(50) {
            val kp = QsCrypto.generateP256KeyPair()
            val pub = kp.public as ECPublicKey
            val encoded = QsCrypto.encodeGenericPublicKey(pub)
            var xBytes: ByteArray? = null
            var yBytes: ByteArray? = null
            val root = ProtoReader(encoded)
            while (true) {
                val tag = root.nextTag()
                if (tag == 0) break
                if (root.field(tag) == 2) {
                    val ec = root.readSub()
                    while (true) {
                        val sub = ec.nextTag()
                        if (sub == 0) break
                        when (ec.field(sub)) {
                            1 -> xBytes = ec.readBytes()
                            2 -> yBytes = ec.readBytes()
                            else -> ec.skip(ec.wire(sub))
                        }
                    }
                } else {
                    root.skip(root.wire(tag))
                }
            }
            val xb = xBytes!!
            val yb = yBytes!!
            assertTrue("x must have length >= 32", xb.size >= 32)
            assertTrue("y must have length >= 32", yb.size >= 32)
            assertTrue("x must be positive in signed two's complement", BigInteger(xb) > BigInteger.ZERO)
            assertTrue("y must be positive in signed two's complement", BigInteger(yb) > BigInteger.ZERO)
            val decoded = QsCrypto.decodeGenericPublicKey(encoded)
            assertEquals(pub.w.affineX, decoded.w.affineX)
            assertEquals(pub.w.affineY, decoded.w.affineY)
        }
    }

    @Test
    fun inboundMidStreamDropReportsFailedOutcome() {
        val exec = Executors.newCachedThreadPool()
        val ss = ServerSocket(0)
        try {
            val aborted = java.util.concurrent.atomic.AtomicBoolean(false)
            val serverFuture = exec.submit<QsInboundSession.InboundOutcome> {
                val sock = ss.accept()
                val sinkFactory = object : QsInboundSession.SinkFactory {
                    override fun openFile(meta: QsFrames.QsFileMeta): QsInboundSession.FileSink {
                        return object : QsInboundSession.FileSink {
                            override fun write(bytes: ByteArray, offset: Int, len: Int) {}
                            override fun finish() {}
                            override fun abort() { aborted.set(true) }
                        }
                    }
                }
                QsInboundSession(
                    socket = sock,
                    sinkFactory = sinkFactory,
                    onOffer = { _, respond -> respond(true) },
                ).runOutcome()
            }

            val clientFuture = exec.submit<QsOutboundSession.Outcome> {
                val fileMeta = QsFrames.QsFileMeta(
                    id = 1L,
                    payloadId = 777L,
                    name = "big.bin",
                    mime = "application/octet-stream",
                    size = 200_000L,
                )
                val failStream = object : java.io.InputStream() {
                    private var sent = 0
                    override fun read(): Int = throw java.io.IOException("Simulated mid-stream drop")
                    override fun read(b: ByteArray, off: Int, len: Int): Int {
                        if (sent == 0) {
                            val chunk = minOf(len, 16_384)
                            sent += chunk
                            return chunk
                        }
                        throw java.io.IOException("Simulated mid-stream drop")
                    }
                }
                QsOutboundSession(
                    host = "127.0.0.1",
                    port = ss.localPort,
                    localEndpointId = "DROP",
                    localEndpointInfo = QsFrames.encodeEndpointInfo("DropSender"),
                    files = listOf(QsOutboundSession.SendFile(fileMeta) { failStream }),
                    texts = emptyList(),
                    onPinReady = {},
                ).run()
            }

            val outRes = clientFuture.get(15, TimeUnit.SECONDS)
            val inRes = serverFuture.get(15, TimeUnit.SECONDS)

            assertTrue("Expected outbound failure, got $outRes", outRes is QsOutboundSession.Outcome.Failed)
            assertTrue("Expected inbound Failed outcome, got $inRes", inRes is QsInboundSession.InboundOutcome.Failed)
            val failed = inRes as QsInboundSession.InboundOutcome.Failed
            assertEquals("DropSender", failed.peerName)
            assertTrue("Expected incomplete file sink to abort", aborted.get())
        } finally {
            runCatching { ss.close() }
            exec.shutdownNow()
        }
    }

    private fun hex(s: String): ByteArray {
        val out = ByteArray(s.length / 2)
        for (i in out.indices) {
            out[i] = s.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
        return out
    }
}
