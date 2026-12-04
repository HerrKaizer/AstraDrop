package dev.astradrop

import android.nfc.cardemulation.HostApduService
import android.os.Bundle

/**
 * Emulates an NFC Forum Type 4 Tag whose NDEF message is a single URI record
 * holding the current share link. iPhones read such tags in the background and
 * show a banner that opens the link in Safari.
 *
 * APDU flow from the reader:
 *   SELECT NDEF Tag Application (AID D2760000850101)
 *   SELECT Capability Container file E103, READ BINARY
 *   SELECT NDEF file E104, READ BINARY (2-byte length, then the message)
 */
class NdefHceService : HostApduService() {
    private var appSelected = false
    private var selectedFile: ByteArray? = null
    private var isNdefFile = false
    private var tappedThisSession = false
    private var wifiServed = false

    override fun processCommandApdu(apdu: ByteArray, extras: Bundle?): ByteArray {
        if (apdu.size < 4) return SW_WRONG_LENGTH
        val ins = apdu[1].toInt() and 0xFF
        val p1 = apdu[2].toInt() and 0xFF
        val p2 = apdu[3].toInt() and 0xFF

        return when (ins) {
            0xA4 -> select(apdu, p1)
            0xB0 -> readBinary(apdu, (p1 shl 8) or p2)
            else -> SW_INS_NOT_SUPPORTED
        }
    }

    private fun select(apdu: ByteArray, p1: Int): ByteArray {
        if (apdu.size < 5) return SW_WRONG_LENGTH
        val lc = apdu[4].toInt() and 0xFF
        if (apdu.size < 5 + lc) return SW_WRONG_LENGTH
        val data = apdu.copyOfRange(5, 5 + lc)

        if (p1 == 0x04) { // select by AID
            isNdefFile = false
            tappedThisSession = false
            return if (data.contentEquals(NDEF_AID) && (ShareState.url() != null || ShareState.wifiTag != null)) {
                appSelected = true
                selectedFile = null
                SW_OK
            } else {
                appSelected = false
                SW_FILE_NOT_FOUND
            }
        }
        if (p1 == 0x00 && appSelected && lc == 2) { // select by file id
            val fid = ((data[0].toInt() and 0xFF) shl 8) or (data[1].toInt() and 0xFF)
            isNdefFile = fid == 0xE104
            selectedFile = when (fid) {
                0xE103 -> CC_FILE
                0xE104 -> ndefFile()
                else -> null
            }
            return if (selectedFile != null) SW_OK else SW_FILE_NOT_FOUND
        }
        return SW_FILE_NOT_FOUND
    }

    private fun readBinary(apdu: ByteArray, offset: Int): ByteArray {
        val file = selectedFile ?: return SW_FILE_NOT_FOUND
        var le = if (apdu.size >= 5) apdu[4].toInt() and 0xFF else 0
        if (le == 0) le = 256
        if (offset > file.size) return SW_WRONG_P1P2
        val end = minOf(file.size, offset + le)
        if (wifiServed && end >= file.size) wifiGivenAt = android.os.SystemClock.elapsedRealtime()
        // a Wi-Fi handout isn't a visit: no tap effect, no device slot
        if (isNdefFile && !tappedThisSession && file.size > 2 && end >= file.size && !wifiServed) {
            tappedThisSession = true
            Devices.rotateIntoPool()
            ShareState.notifyTapped()
        }
        return file.copyOfRange(offset, end) + SW_OK
    }

    override fun onDeactivated(reason: Int) {
        appSelected = false
        selectedFile = null
        isNdefFile = false
        tappedThisSession = false
    }

    private fun ndefFile(): ByteArray? {
        // the next minute after a hand-out serves the link: that phone joined and taps again for the page
        val fresh = android.os.SystemClock.elapsedRealtime() - wifiGivenAt > 60_000L
        ShareState.wifiTag?.takeIf { fresh }?.let { (ssid, pass) -> wifiServed = true; return wifiFileFor(ssid, pass) }
        wifiServed = false
        val url = ShareState.url() ?: return null
        return ndefFileFor(url)
    }

    companion object {
        private val NDEF_AID = byteArrayOf(0xD2.toByte(), 0x76, 0x00, 0x00, 0x85.toByte(), 0x01, 0x01)
        private val SW_OK = byteArrayOf(0x90.toByte(), 0x00)
        private val SW_FILE_NOT_FOUND = byteArrayOf(0x6A, 0x82.toByte())
        private val SW_WRONG_P1P2 = byteArrayOf(0x6B, 0x00)
        private val SW_WRONG_LENGTH = byteArrayOf(0x67, 0x00)
        private val SW_INS_NOT_SUPPORTED = byteArrayOf(0x6D, 0x00)

        private const val MAX_NDEF = 0x0400

        /** When the tag last handed out the hotspot (elapsedRealtime). */
        @Volatile private var wifiGivenAt = 0L

        /** Capability Container: version 2.0, read-only NDEF file E104 of up to 1 KB. */
        private val CC_FILE = byteArrayOf(
            0x00, 0x0F,             // CCLEN
            0x20,                   // mapping version 2.0
            0x00, 0x3B,             // MLe: max bytes per READ BINARY
            0x00, 0x34,             // MLc
            0x04, 0x06,             // NDEF File Control TLV
            0xE1.toByte(), 0x04,    // file id
            (MAX_NDEF shr 8).toByte(), (MAX_NDEF and 0xFF).toByte(),
            0x00,                   // read access: free
            0xFF.toByte(),          // write access: none
        )

        /**
         * NDEF file = 2-byte NLEN + one Wi-Fi record (MIME application/vnd.wfa.wsc, a WSC Credential).
         * Android's NFC app offers to join it; iPhones can't join Wi-Fi from a tag and scan the code.
         */
        fun wifiFileFor(ssid: String, pass: String): ByteArray {
            fun tlv(type: Int, v: ByteArray) = byteArrayOf((type shr 8).toByte(), type.toByte(), (v.size shr 8).toByte(), v.size.toByte()) + v
            fun u16(x: Int) = byteArrayOf((x shr 8).toByte(), x.toByte())
            val open = pass.isEmpty()
            val cred = tlv(0x1026, byteArrayOf(1)) +                               // network index
                tlv(0x1045, ssid.toByteArray(Charsets.UTF_8)) +                     // SSID
                tlv(0x1003, u16(if (open) 0x0001 else 0x0020)) +                    // auth: open / WPA2-PSK
                tlv(0x100F, u16(if (open) 0x0001 else 0x0008)) +                    // encryption: none / AES
                tlv(0x1027, pass.toByteArray(Charsets.UTF_8)) +                     // network key
                tlv(0x1020, ByteArray(6) { 0xFF.toByte() })                         // any MAC
            val payload = tlv(0x100E, cred)
            val type = "application/vnd.wfa.wsc".toByteArray(Charsets.US_ASCII)
            require(payload.size < 256) { "Wi-Fi details too long for a short record" }
            // MB=1 ME=1 SR=1 TNF=media(2) -> 0xD2
            val record = byteArrayOf(0xD2.toByte(), type.size.toByte(), payload.size.toByte()) + type + payload
            return byteArrayOf((record.size shr 8).toByte(), (record.size and 0xFF).toByte()) + record
        }

        /** NDEF file = 2-byte NLEN + one short URI record. */
        fun ndefFileFor(url: String): ByteArray {
            val prefixes = listOf("http://www." to 0x01, "https://www." to 0x02, "http://" to 0x03, "https://" to 0x04)
            val (prefix, code) = prefixes.firstOrNull { url.startsWith(it.first) } ?: ("" to 0x00)
            val payload = byteArrayOf(code.toByte()) + url.removePrefix(prefix).toByteArray(Charsets.UTF_8)
            require(payload.size < 256) { "URL too long for a short record" }
            // MB=1 ME=1 SR=1 TNF=well-known(1)  -> 0xD1, type length 1, payload length, type 'U'
            val record = byteArrayOf(0xD1.toByte(), 0x01, payload.size.toByte(), 0x55) + payload
            return byteArrayOf((record.size shr 8).toByte(), (record.size and 0xFF).toByte()) + record
        }
    }
}
