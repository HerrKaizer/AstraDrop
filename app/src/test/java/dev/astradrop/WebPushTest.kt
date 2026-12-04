package dev.astradrop

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyPair
import java.security.Signature
import java.security.interfaces.ECPublicKey

class WebPushTest {
    // RFC 8291, section 5 (the worked example)
    private val plain = "When I grow up, I want to be a watermelon"
    private val auth = "BTBZMqHH6r4Tts7J_aSIgg"
    private val uaPublic = "BCVxsr7N_eNgVRqvHtD0zTZsEc6-VV-JvLexhqUzORcxaOzi6-AYWXvTBHm4bjyPjs7Vd8pZGH6SRpkNtoIAiw4"
    private val asPublic = "BP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A8"
    private val asPrivate = "yfWPiYE-n46HLnH0KqZOF1fJJU3MYrct3AELtAQ-oRw"
    private val salt = "DGv6ra1nlYgDCS1FRnbzlw"
    private val expected = "DGv6ra1nlYgDCS1FRnbzlwAAEABBBP4z9KsN6nGRTbVYI_c7VJSPQTBtkgcy27mlmlMoZIIgDll6e3vCYLocInmYWAmS6TlzAC8wEqKK6PBru3jl7A_yl95bQpu6cVPTpK4Mqgkf1CXztLVBSt2Ks3oZwbuwXPXLWyouBWLVWGNWQexSgSxsj_Qulcy4a-fN"

    @Test fun encryptMatchesRfc8291Example() {
        val sender = KeyPair(WebPush.publicFromRaw(WebPush.unb64(asPublic)), WebPush.privateFromRaw(WebPush.unb64(asPrivate)))
        val body = WebPush.encrypt(plain.toByteArray(), WebPush.unb64(uaPublic), WebPush.unb64(auth), sender, WebPush.unb64(salt))
        assertEquals(expected, WebPush.b64(body))
    }

    @Test fun rawPublicRoundTrips() {
        val kp = WebPush.newKeyPair()
        val raw = WebPush.rawPublic(kp.public as ECPublicKey)
        assertEquals(65, raw.size)
        assertArrayEquals(raw, WebPush.rawPublic(WebPush.publicFromRaw(raw)))
    }

    @Test fun vapidJwtVerifies() {
        val kp = WebPush.newKeyPair()
        val jwt = WebPush.vapidJwt("https://web.push.apple.com/QGuQyavXutnMH4qD1PKBV8V", kp.private as java.security.interfaces.ECPrivateKey, 1_000_000)
        val parts = jwt.split('.')
        assertEquals(3, parts.size)
        val claims = String(WebPush.unb64(parts[1]))
        assertTrue(claims, claims.contains("\"aud\":\"https://web.push.apple.com\""))
        assertTrue(claims, claims.contains("\"exp\":1043200"))
        val sig = WebPush.unb64(parts[2])
        assertEquals(64, sig.size)
        // back to DER and check it with the public key
        fun der(i: ByteArray): ByteArray { var b = i.dropWhile { it == 0.toByte() }.toByteArray(); if (b.isEmpty() || b[0] < 0) b = byteArrayOf(0) + b; return byteArrayOf(2, b.size.toByte()) + b }
        val body = der(sig.copyOfRange(0, 32)) + der(sig.copyOfRange(32, 64))
        val d = byteArrayOf(0x30, body.size.toByte()) + body
        val v = Signature.getInstance("SHA256withECDSA")
        v.initVerify(kp.public)
        v.update("${parts[0]}.${parts[1]}".toByteArray())
        assertTrue(v.verify(d))
    }
}
