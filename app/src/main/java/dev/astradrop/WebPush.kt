package dev.astradrop

import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.net.HttpURLConnection
import java.net.URL
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.SecureRandom
import java.security.Signature
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPrivateKeySpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Standard Web Push (RFC 8030/8291/8292), sent straight from the phone to Apple's (or any browser's)
 * push service: no server of our own. The payload is encrypted for that one browser, and the request
 * is signed with this phone's own VAPID key, which the browser bound its subscription to.
 * Plain Java crypto only, so it runs in the JVM unit tests too.
 */
object WebPush {
    /** Where the small Home Screen web app lives (GitHub Pages, from /docs in the repo). */
    const val SITE = "https://herrkaizer.github.io/AstraDrop/"
    private const val SUBJECT = "https://github.com/HerrKaizer/AstraDrop"
    private const val RECORD_SIZE = 4096

    data class Sub(val endpoint: String, val p256dh: String, val auth: String)

    enum class Result { OK, GONE, FAILED }

    private val rnd = SecureRandom()
    private val b64u = Base64.getUrlEncoder().withoutPadding()

    fun b64(b: ByteArray): String = b64u.encodeToString(b)
    fun unb64(s: String): ByteArray = Base64.getUrlDecoder().decode(s.trim().trimEnd('=').replace('+', '-').replace('/', '_'))

    private val p256: ECParameterSpec by lazy {
        AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }
            .getParameterSpec(ECParameterSpec::class.java)
    }

    fun newKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1"), rnd) }.generateKeyPair()

    /** The 65-byte uncompressed point (0x04 | X | Y) that browsers use for keys. */
    fun rawPublic(k: ECPublicKey): ByteArray {
        val out = ByteArray(65)
        out[0] = 4
        fixed32(k.w.affineX).copyInto(out, 1)
        fixed32(k.w.affineY).copyInto(out, 33)
        return out
    }

    fun publicFromRaw(raw: ByteArray): ECPublicKey {
        require(raw.size == 65 && raw[0] == 4.toByte()) { "not an uncompressed P-256 key" }
        val pt = ECPoint(BigInteger(1, raw.copyOfRange(1, 33)), BigInteger(1, raw.copyOfRange(33, 65)))
        return KeyFactory.getInstance("EC").generatePublic(ECPublicKeySpec(pt, p256)) as ECPublicKey
    }

    fun privateFromRaw(d: ByteArray): ECPrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, d), p256)) as ECPrivateKey

    fun privateFromPkcs8(der: ByteArray): ECPrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(java.security.spec.PKCS8EncodedKeySpec(der)) as ECPrivateKey

    private fun fixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        return when {
            b.size == 32 -> b
            b.size > 32 -> b.copyOfRange(b.size - 32, b.size)
            else -> ByteArray(32 - b.size) + b
        }
    }

    private fun hmac(key: ByteArray, vararg data: ByteArray): ByteArray {
        val m = Mac.getInstance("HmacSHA256")
        m.init(SecretKeySpec(key, "HmacSHA256"))
        data.forEach { m.update(it) }
        return m.doFinal()
    }

    /**
     * RFC 8291 "aes128gcm" body for one record: salt | rs | idlen | sender key | ciphertext.
     * [sender] is a fresh key pair per message; [salt] 16 random bytes (both fixed only in tests).
     */
    fun encrypt(plain: ByteArray, uaPublic: ByteArray, authSecret: ByteArray, sender: KeyPair, salt: ByteArray): ByteArray {
        val asPublic = rawPublic(sender.public as ECPublicKey)
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(sender.private)
        ka.doPhase(publicFromRaw(uaPublic), true)
        val ecdh = ka.generateSecret()
        val prkKey = hmac(authSecret, ecdh)
        val keyInfo = "WebPush: info".toByteArray() + byteArrayOf(0) + uaPublic + asPublic
        val ikm = hmac(prkKey, keyInfo, byteArrayOf(1))
        val prk = hmac(salt, ikm)
        val cek = hmac(prk, "Content-Encoding: aes128gcm".toByteArray() + byteArrayOf(0), byteArrayOf(1)).copyOf(16)
        val nonce = hmac(prk, "Content-Encoding: nonce".toByteArray() + byteArrayOf(0), byteArrayOf(1)).copyOf(12)
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, SecretKeySpec(cek, "AES"), GCMParameterSpec(128, nonce))
        val ct = c.doFinal(plain + byteArrayOf(2)) // 0x02: the last (and only) record, no padding
        val out = ByteArrayOutputStream()
        out.write(salt)
        out.write(byteArrayOf(0, 0, (RECORD_SIZE shr 8).toByte(), RECORD_SIZE.toByte()))
        out.write(asPublic.size)
        out.write(asPublic)
        out.write(ct)
        return out.toByteArray()
    }

    /** The VAPID token for [endpoint]'s push service: ES256 over {aud, exp, sub}. */
    fun vapidJwt(endpoint: String, key: ECPrivateKey, nowSec: Long = System.currentTimeMillis() / 1000): String {
        val u = URL(endpoint)
        val aud = u.protocol + "://" + u.host + if (u.port != -1 && u.port != u.defaultPort) ":${u.port}" else ""
        val head = b64("""{"typ":"JWT","alg":"ES256"}""".toByteArray())
        val claims = b64("""{"aud":"$aud","exp":${nowSec + 12 * 3600},"sub":"$SUBJECT"}""".toByteArray())
        val signing = "$head.$claims"
        val s = Signature.getInstance("SHA256withECDSA")
        s.initSign(key)
        s.update(signing.toByteArray())
        return signing + "." + b64(derToJose(s.sign()))
    }

    /** Java signs ECDSA as DER; JWT wants the bare 64-byte R | S. */
    internal fun derToJose(der: ByteArray): ByteArray {
        var i = 2
        if (der[1].toInt() and 0x80 != 0) i += der[1].toInt() and 0x7f
        require(der[i] == 0x02.toByte())
        val rLen = der[i + 1].toInt() and 0xff
        val r = BigInteger(1, der.copyOfRange(i + 2, i + 2 + rLen))
        i += 2 + rLen
        require(der[i] == 0x02.toByte())
        val sLen = der[i + 1].toInt() and 0xff
        val s = BigInteger(1, der.copyOfRange(i + 2, i + 2 + sLen))
        return fixed32(r) + fixed32(s)
    }

    /**
     * Sends [payload] (small JSON) to [sub]. Network: run off the main thread.
     * GONE = the browser dropped the subscription (app removed, notifications turned off).
     */
    fun send(sub: Sub, payload: String, vapidPrivate: ECPrivateKey, vapidPublic: ByteArray, ttlSec: Int = 600): Result {
        return try {
            val salt = ByteArray(16).also { rnd.nextBytes(it) }
            val body = encrypt(payload.toByteArray(), unb64(sub.p256dh), unb64(sub.auth), newKeyPair(), salt)
            val c = URL(sub.endpoint).openConnection() as HttpURLConnection
            c.requestMethod = "POST"
            c.connectTimeout = 10_000
            c.readTimeout = 15_000
            c.doOutput = true
            c.setRequestProperty("TTL", ttlSec.toString())
            c.setRequestProperty("Urgency", "high")
            c.setRequestProperty("Content-Encoding", "aes128gcm")
            c.setRequestProperty("Content-Type", "application/octet-stream")
            c.setRequestProperty("Authorization", "vapid t=${vapidJwt(sub.endpoint, vapidPrivate)}, k=${b64(vapidPublic)}")
            c.setFixedLengthStreamingMode(body.size)
            c.outputStream.use { it.write(body) }
            val code = c.responseCode
            runCatching { (if (code >= 400) c.errorStream else c.inputStream)?.use { it.readBytes() } }
            c.disconnect()
            when (code) {
                in 200..299 -> Result.OK
                404, 410 -> Result.GONE
                else -> {
                    android.util.Log.w("AstraDrop", "web push: HTTP $code")
                    Result.FAILED
                }
            }
        } catch (e: Exception) {
            runCatching { android.util.Log.w("AstraDrop", "web push failed", e) }
            Result.FAILED
        }
    }
}
