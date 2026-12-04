package dev.astradrop

/** Wi-Fi QR text the iPhone camera understands (join a hotspot by scanning). */
object WifiQr {
    fun text(ssid: String, pass: String?): String {
        fun e(s: String) = s.replace("\\", "\\\\").replace(";", "\\;").replace(",", "\\,").replace(":", "\\:").replace("\"", "\\\"")
        return if (pass.isNullOrEmpty()) "WIFI:T:nopass;S:${e(ssid)};;" else "WIFI:T:WPA;S:${e(ssid)};P:${e(pass)};;"
    }
}
