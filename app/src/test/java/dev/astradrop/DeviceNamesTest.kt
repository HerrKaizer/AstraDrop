package dev.astradrop

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class DeviceNamesTest {
    private val db = mapOf("SM-S931B" to "Samsung Galaxy S25", "SM-S928B" to "Samsung Galaxy S24 Ultra", "V2547A" to "vivo X300 Ultra")
    private val lookup: (String) -> String? = { db[it.uppercase()] }

    @Test
    fun modelCodeFromFullUserAgentGoesThroughTheDatabase() {
        val ua = "Mozilla/5.0 (Linux; Android 15; SM-S931B Build/AP3A.240905.015) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36"
        assertEquals("SM-S931B", DeviceNames.modelFromUa(ua))
        assertEquals("Samsung Galaxy S25", DeviceNames.resolve("Android phone", ua, null, 0, 0, 0f, false, lookup))
    }

    @Test
    fun chineseBrowsersPutTheLocaleBeforeTheModel() {
        val ua = "Mozilla/5.0 (Linux; U; Android 16; zh-CN; V2547A Build/BP2A.250605.031) AppleWebKit/537.36 VivoBrowser/14.2 Mobile Safari/537.36"
        assertEquals("V2547A", DeviceNames.modelFromUa(ua))
        assertEquals("vivo X300 Ultra", DeviceNames.resolve("Android phone", ua, null, 0, 0, 0f, false, lookup))
        assertEquals("Pixel 9", DeviceNames.modelFromUa("Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36"))
    }

    @Test
    fun reducedUserAgentNeedsClientHints() {
        val ua = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 Chrome/131 Mobile Safari/537.36"
        assertNull(DeviceNames.modelFromUa(ua))
        assertEquals("Samsung Galaxy S24 Ultra", DeviceNames.resolve("Android phone", ua, "SM-S928B", 0, 0, 0f, false, lookup))
    }

    @Test
    fun iphoneSizeClasses() {
        assertNull(DeviceNames.resolve("iPhone", null, null, 390, 844, 3f, true)) // stays "iPhone"
        assertEquals("iPhone Pro Max", DeviceNames.resolve("iPhone", null, null, 956, 440, 3f, true))
        assertEquals("iPhone Air", DeviceNames.resolve("iPhone", null, null, 420, 912, 3f, true))
        assertNull(DeviceNames.resolve("iPhone", null, null, 0, 0, 0f, true))
        assertEquals("iPad", DeviceNames.resolve("Mac", null, null, 1024, 1366, 2f, true))
    }

    /** The shipped table is a plain file the app can open by this exact name. */
    @Test
    fun tableShipsUncompressed() {
        val f = File("src/main/assets/devices.tsv")
        assertTrue(f.exists())
        assertTrue(f.useLines { lines -> lines.any { it == "V2547A\tvivo X300 Ultra" } })
    }
}
