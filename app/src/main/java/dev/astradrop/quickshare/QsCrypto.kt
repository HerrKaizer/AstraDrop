package dev.astradrop.quickshare

import java.math.BigInteger
import java.nio.charset.StandardCharsets
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.interfaces.ECPublicKey
import java.security.spec.ECFieldFp
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.Locale
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.math.abs

/**
 * Pure-JVM cryptographic primitives for Google Quick Share:
 * UKEY2 (P256_SHA512), D2D key derivation, SecureMessage (AES-256-CBC + HMAC-SHA256),
 * and the 4-digit visual confirmation PIN.
 */
object QsCrypto {
    private val rng = SecureRandom()

    private val p256Params: ECParameterSpec by lazy {
        val kp = generateP256KeyPair()
        (kp.public as ECPublicKey).params
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun sha512(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-512").digest(data)

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        return mac.doFinal(data)
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        require(length in 1..(32 * 255)) { "Invalid HKDF length: $length" }
        val prk = hmacSha256(if (salt.isEmpty()) ByteArray(32) else salt, ikm)
        val out = ByteArray(length)
        var t = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copyLen = minOf(t.size, length - offset)
            System.arraycopy(t, 0, out, offset, copyLen)
            offset += copyLen
            counter++
        }
        return out
    }

    /**
     * Derives the 4-digit confirmation PIN from the 32-byte UKEY2 authString
     * using Nearby's exact signed-byte polynomial hash mod 9973.
     */
    fun toFourDigitPin(authBytes: ByteArray): String {
        var hash = 0
        var mult = 1
        for (b in authBytes) {
            hash = (hash + b.toInt() * mult) % 9973
            mult = (mult * 31) % 9973
        }
        return String.format(Locale.US, "%04d", abs(hash))
    }

    fun generateP256KeyPair(): KeyPair {
        val gen = KeyPairGenerator.getInstance("EC")
        gen.initialize(ECGenParameterSpec("secp256r1"), rng)
        return gen.generateKeyPair()
    }

    fun encodeGenericPublicKey(pub: ECPublicKey): ByteArray {
        val x = toSignedTwosComplement(pub.w.affineX)
        val y = toSignedTwosComplement(pub.w.affineY)
        return ProtoWriter().apply {
            int32(1, 1) // PublicKeyType.EC_P256
            msg(2) {
                bytes(1, x)
                bytes(2, y)
            }
        }.toByteArray()
    }

    fun decodeGenericPublicKey(encoded: ByteArray): ECPublicKey {
        var type = 0
        var xBytes: ByteArray? = null
        var yBytes: ByteArray? = null
        val root = ProtoReader(encoded)
        while (true) {
            val tag = root.nextTag()
            if (tag == 0) break
            when (root.field(tag)) {
                1 -> type = root.readInt32()
                2 -> {
                    val ec = root.readSub()
                    while (true) {
                        val subTag = ec.nextTag()
                        if (subTag == 0) break
                        when (ec.field(subTag)) {
                            1 -> xBytes = ec.readBytes()
                            2 -> yBytes = ec.readBytes()
                            else -> ec.skip(ec.wire(subTag))
                        }
                    }
                }
                else -> root.skip(root.wire(tag))
            }
        }
        require(type == 1) { "Unsupported GenericPublicKey type: $type" }
        val xb = requireNotNull(xBytes) { "Missing P-256 x" }
        val yb = requireNotNull(yBytes) { "Missing P-256 y" }
        require(xb.size in 1..33 && yb.size in 1..33) { "Invalid P-256 coordinate length" }

        val x = BigInteger(1, xb)
        val y = BigInteger(1, yb)
        val params = p256Params
        val curve = params.curve
        val p = (curve.field as ECFieldFp).p
        require(x >= BigInteger.ZERO && x < p && y >= BigInteger.ZERO && y < p) { "Point out of field range" }
        val lhs = y.multiply(y).mod(p)
        val rhs = x.pow(3).add(curve.a.multiply(x)).add(curve.b).mod(p)
        require(lhs == rhs) { "Invalid EC point: not on P-256" }

        return KeyFactory.getInstance("EC")
            .generatePublic(ECPublicKeySpec(ECPoint(x, y), params)) as ECPublicKey
    }

    fun ecdhSha256(priv: PrivateKey, peerPub: PublicKey): ByteArray {
        val ka = KeyAgreement.getInstance("ECDH")
        ka.init(priv)
        ka.doPhase(peerPub, true)
        val raw = ka.generateSecret()
        return sha256(toFixedUnsigned32(BigInteger(1, raw)))
    }

    private fun toSignedTwosComplement(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        if (raw.size >= 32) return raw
        return ByteArray(32).also { System.arraycopy(raw, 0, it, 32 - raw.size, raw.size) }
    }

    private fun toFixedUnsigned32(v: BigInteger): ByteArray {
        val raw = v.toByteArray()
        return when {
            raw.size == 32 -> raw
            raw.size > 32 -> raw.copyOfRange(raw.size - 32, raw.size)
            else -> ByteArray(32).also { System.arraycopy(raw, 0, it, 32 - raw.size, raw.size) }
        }
    }

    internal fun randomBytes(count: Int): ByteArray = ByteArray(count).also { rng.nextBytes(it) }

    internal fun randomInt(): Int = rng.nextInt()
}

data class Ukey2Result(
    val pin: String,
    val authBytes: ByteArray,
    val channel: SecureChannel,
)

/**
 * Implements the UKEY2 P256_SHA512 handshake state machine for either Client or Server role.
 */
class Ukey2Handshake(val role: Role) {
    enum class Role { CLIENT, SERVER }

    private val keyPair = QsCrypto.generateP256KeyPair()
    private var rawMsg1: ByteArray? = null
    private var rawMsg2: ByteArray? = null
    private var rawMsg3: ByteArray? = null
    private var theirCommitment: ByteArray? = null
    private var theirPub: ECPublicKey? = null

    fun buildClientInit(): ByteArray {
        check(role == Role.CLIENT)
        val pubBytes = QsCrypto.encodeGenericPublicKey(keyPair.public as ECPublicKey)
        val finishedData = ProtoWriter().apply {
            bytes(1, pubBytes)
        }.toByteArray()
        val msg3 = wrapUkey2(MSG_CLIENT_FINISH, finishedData)
        rawMsg3 = msg3

        val commitment = QsCrypto.sha512(msg3)
        val clientInitData = ProtoWriter().apply {
            int32(1, VERSION)
            bytes(2, QsCrypto.randomBytes(RANDOM_LEN))
            msg(3) {
                int32(1, CIPHER_P256_SHA512)
                bytes(2, commitment)
            }
            string(4, NEXT_PROTOCOL)
        }.toByteArray()
        return wrapUkey2(MSG_CLIENT_INIT, clientInitData).also { rawMsg1 = it }
    }

    fun handleClientInit(bytes: ByteArray) {
        check(role == Role.SERVER)
        val (msgType, msgData) = unwrapUkey2(bytes)
        require(msgType == MSG_CLIENT_INIT) { "Expected CLIENT_INIT, got $msgType" }
        var version = 0
        var random: ByteArray? = null
        var nextProto: String? = null
        var p256Commitment: ByteArray? = null
        val r = ProtoReader(msgData)
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> version = r.readInt32()
                2 -> random = r.readBytes()
                3 -> {
                    var cipher = 0
                    var comm: ByteArray? = null
                    val c = r.readSub()
                    while (true) {
                        val ct = c.nextTag()
                        if (ct == 0) break
                        when (c.field(ct)) {
                            1 -> cipher = c.readInt32()
                            2 -> comm = c.readBytes()
                            else -> c.skip(c.wire(ct))
                        }
                    }
                    if (cipher == CIPHER_P256_SHA512) p256Commitment = comm
                }
                4 -> nextProto = r.readString()
                else -> r.skip(r.wire(tag))
            }
        }
        require(version == VERSION) { "Unsupported UKEY2 version: $version" }
        require(random?.size == RANDOM_LEN) { "Invalid UKEY2 client random" }
        require(nextProto == NEXT_PROTOCOL) { "Unsupported next protocol: $nextProto" }
        theirCommitment = requireNotNull(p256Commitment) { "Missing P256_SHA512 commitment" }
        rawMsg1 = bytes
    }

    fun buildServerInit(): ByteArray {
        check(role == Role.SERVER)
        val pubBytes = QsCrypto.encodeGenericPublicKey(keyPair.public as ECPublicKey)
        val serverInitData = ProtoWriter().apply {
            int32(1, VERSION)
            bytes(2, QsCrypto.randomBytes(RANDOM_LEN))
            int32(3, CIPHER_P256_SHA512)
            bytes(4, pubBytes)
        }.toByteArray()
        return wrapUkey2(MSG_SERVER_INIT, serverInitData).also { rawMsg2 = it }
    }

    fun handleServerInit(bytes: ByteArray) {
        check(role == Role.CLIENT)
        val (msgType, msgData) = unwrapUkey2(bytes)
        require(msgType == MSG_SERVER_INIT) { "Expected SERVER_INIT, got $msgType" }
        var version = 0
        var random: ByteArray? = null
        var cipher = 0
        var pubBytes: ByteArray? = null
        val r = ProtoReader(msgData)
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> version = r.readInt32()
                2 -> random = r.readBytes()
                3 -> cipher = r.readInt32()
                4 -> pubBytes = r.readBytes()
                else -> r.skip(r.wire(tag))
            }
        }
        require(version == VERSION) { "Unsupported UKEY2 version: $version" }
        require(random?.size == RANDOM_LEN) { "Invalid UKEY2 server random" }
        require(cipher == CIPHER_P256_SHA512) { "Unsupported handshake cipher: $cipher" }
        theirPub = QsCrypto.decodeGenericPublicKey(requireNotNull(pubBytes) { "Missing server public key" })
        rawMsg2 = bytes
    }

    fun buildClientFinish(): ByteArray {
        check(role == Role.CLIENT)
        return requireNotNull(rawMsg3) { "ClientInit must be called first" }
    }

    fun handleClientFinish(bytes: ByteArray) {
        check(role == Role.SERVER)
        val expectedComm = requireNotNull(theirCommitment) { "ClientInit missing" }
        require(MessageDigest.isEqual(QsCrypto.sha512(bytes), expectedComm)) { "UKEY2 commitment mismatch" }
        val (msgType, msgData) = unwrapUkey2(bytes)
        require(msgType == MSG_CLIENT_FINISH) { "Expected CLIENT_FINISH, got $msgType" }
        var pubBytes: ByteArray? = null
        val r = ProtoReader(msgData)
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> pubBytes = r.readBytes()
                else -> r.skip(r.wire(tag))
            }
        }
        theirPub = QsCrypto.decodeGenericPublicKey(requireNotNull(pubBytes) { "Missing client public key" })
    }

    fun deriveResult(): Ukey2Result {
        val m1 = requireNotNull(rawMsg1) { "Missing message 1" }
        val m2 = requireNotNull(rawMsg2) { "Missing message 2" }
        val peer = requireNotNull(theirPub) { "Missing peer public key" }

        val dhs = QsCrypto.ecdhSha256(keyPair.private, peer)
        val info = ByteArray(m1.size + m2.size).also {
            System.arraycopy(m1, 0, it, 0, m1.size)
            System.arraycopy(m2, 0, it, m1.size, m2.size)
        }

        val authBytes = QsCrypto.hkdfSha256(dhs, AUTH_SALT, info, 32)
        val pin = QsCrypto.toFourDigitPin(authBytes)
        val nextSecret = QsCrypto.hkdfSha256(dhs, NEXT_SALT, info, 32)

        val d2dSalt = QsCrypto.sha256(D2D_SALT_SRC)
        val d2dClient = QsCrypto.hkdfSha256(nextSecret, d2dSalt, CLIENT_INFO, 32)
        val d2dServer = QsCrypto.hkdfSha256(nextSecret, d2dSalt, SERVER_INFO, 32)

        val smSalt = QsCrypto.sha256(SM_SALT_SRC)
        val clientEnc = QsCrypto.hkdfSha256(d2dClient, smSalt, ENC_INFO, 32)
        val clientMac = QsCrypto.hkdfSha256(d2dClient, smSalt, SIG_INFO, 32)
        val serverEnc = QsCrypto.hkdfSha256(d2dServer, smSalt, ENC_INFO, 32)
        val serverMac = QsCrypto.hkdfSha256(d2dServer, smSalt, SIG_INFO, 32)

        val channel = if (role == Role.CLIENT) {
            SecureChannel(clientEnc, clientMac, serverEnc, serverMac)
        } else {
            SecureChannel(serverEnc, serverMac, clientEnc, clientMac)
        }
        return Ukey2Result(pin = pin, authBytes = authBytes, channel = channel)
    }

    private fun wrapUkey2(type: Int, data: ByteArray): ByteArray = ProtoWriter().apply {
        int32(1, type)
        bytes(2, data)
    }.toByteArray()

    private fun unwrapUkey2(bytes: ByteArray): Pair<Int, ByteArray> {
        var type = 0
        var data = ByteArray(0)
        val r = ProtoReader(bytes)
        while (true) {
            val tag = r.nextTag()
            if (tag == 0) break
            when (r.field(tag)) {
                1 -> type = r.readInt32()
                2 -> data = r.readBytes()
                else -> r.skip(r.wire(tag))
            }
        }
        return type to data
    }

    companion object {
        const val VERSION = 1
        const val RANDOM_LEN = 32
        const val CIPHER_P256_SHA512 = 100
        const val NEXT_PROTOCOL = "AES_256_CBC-HMAC_SHA256"

        const val MSG_ALERT = 1
        const val MSG_CLIENT_INIT = 2
        const val MSG_SERVER_INIT = 3
        const val MSG_CLIENT_FINISH = 4

        private val AUTH_SALT = "UKEY2 v1 auth".toByteArray(StandardCharsets.US_ASCII)
        private val NEXT_SALT = "UKEY2 v1 next".toByteArray(StandardCharsets.US_ASCII)
        private val D2D_SALT_SRC = "D2D".toByteArray(StandardCharsets.US_ASCII)
        private val SM_SALT_SRC = "SecureMessage".toByteArray(StandardCharsets.US_ASCII)
        private val CLIENT_INFO = "client".toByteArray(StandardCharsets.US_ASCII)
        private val SERVER_INFO = "server".toByteArray(StandardCharsets.US_ASCII)
        private val ENC_INFO = "ENC:2".toByteArray(StandardCharsets.US_ASCII)
        private val SIG_INFO = "SIG:1".toByteArray(StandardCharsets.US_ASCII)
    }
}

/**
 * Bidirectional encrypted channel implementing SecureMessage (AES-256-CBC + HMAC-SHA256)
 * wrapping DeviceToDeviceMessage sequence numbers.
 */
class SecureChannel(
    encKey: ByteArray,
    private val sendHmacKey: ByteArray,
    decKey: ByteArray,
    private val recvHmacKey: ByteArray,
) {
    private val encKeySpec = SecretKeySpec(encKey, "AES")
    private val decKeySpec = SecretKeySpec(decKey, "AES")
    private val sendLock = Any()
    private val recvLock = Any()
    private var sendSeq = 0
    private var recvSeq = 0

    fun encrypt(offlineFrame: ByteArray): ByteArray = synchronized(sendLock) {
        sendSeq++
        val d2d = ProtoWriter().apply {
            bytes(1, offlineFrame)
            int32(2, sendSeq)
        }.toByteArray()

        val iv = QsCrypto.randomBytes(16)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.ENCRYPT_MODE, encKeySpec, IvParameterSpec(iv))
        val body = cipher.doFinal(d2d)

        val pubMeta = ProtoWriter().apply {
            int32(1, D2D_METADATA_TYPE)
            int32(2, 1)
        }.toByteArray()

        val headerAndBody = ProtoWriter().apply {
            msg(1) {
                int32(1, SIG_HMAC_SHA256)
                int32(2, ENC_AES_256_CBC)
                bytes(5, iv)
                bytes(6, pubMeta)
            }
            bytes(2, body)
        }.toByteArray()

        val sig = QsCrypto.hmacSha256(sendHmacKey, headerAndBody)
        ProtoWriter().apply {
            bytes(1, headerAndBody)
            bytes(2, sig)
        }.toByteArray()
    }

    fun decrypt(secureMsg: ByteArray): ByteArray = synchronized(recvLock) {
        var habBytes: ByteArray? = null
        var sig: ByteArray? = null
        val root = ProtoReader(secureMsg)
        while (true) {
            val tag = root.nextTag()
            if (tag == 0) break
            when (root.field(tag)) {
                1 -> habBytes = root.readBytes()
                2 -> sig = root.readBytes()
                else -> root.skip(root.wire(tag))
            }
        }
        val hab = requireNotNull(habBytes) { "Missing header_and_body" }
        val actualSig = requireNotNull(sig) { "Missing signature" }
        val expectedSig = QsCrypto.hmacSha256(recvHmacKey, hab)
        require(MessageDigest.isEqual(expectedSig, actualSig)) { "SecureMessage HMAC mismatch" }

        var sigScheme = 0
        var encScheme = 0
        var iv: ByteArray? = null
        var cipherBody: ByteArray? = null
        val hr = ProtoReader(hab)
        while (true) {
            val tag = hr.nextTag()
            if (tag == 0) break
            when (hr.field(tag)) {
                1 -> {
                    val h = hr.readSub()
                    while (true) {
                        val ht = h.nextTag()
                        if (ht == 0) break
                        when (h.field(ht)) {
                            1 -> sigScheme = h.readInt32()
                            2 -> encScheme = h.readInt32()
                            5 -> iv = h.readBytes()
                            else -> h.skip(h.wire(ht))
                        }
                    }
                }
                2 -> cipherBody = hr.readBytes()
                else -> hr.skip(hr.wire(tag))
            }
        }
        require(sigScheme == SIG_HMAC_SHA256) { "Unexpected sig scheme: $sigScheme" }
        require(encScheme == ENC_AES_256_CBC) { "Unexpected enc scheme: $encScheme" }
        val ivBytes = requireNotNull(iv).also { require(it.size == 16) { "Invalid IV size" } }
        val encBytes = requireNotNull(cipherBody) { "Missing ciphertext body" }

        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, decKeySpec, IvParameterSpec(ivBytes))
        val d2dBytes = cipher.doFinal(encBytes)

        var innerMsg: ByteArray? = null
        var seq = -1
        val dr = ProtoReader(d2dBytes)
        while (true) {
            val tag = dr.nextTag()
            if (tag == 0) break
            when (dr.field(tag)) {
                1 -> innerMsg = dr.readBytes()
                2 -> seq = dr.readInt32()
                else -> dr.skip(dr.wire(tag))
            }
        }
        val nextSeq = ++recvSeq
        require(seq == nextSeq) { "Sequence number mismatch: expected $nextSeq, got $seq" }
        requireNotNull(innerMsg) { "Missing inner DeviceToDeviceMessage" }
    }

    companion object {
        private const val SIG_HMAC_SHA256 = 1
        private const val ENC_AES_256_CBC = 2
        private const val D2D_METADATA_TYPE = 13
    }
}
