package dev.astradrop

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.net.Socket
import java.util.zip.GZIPInputStream

class HttpServerTest {
    private class FakePrefs : SharedPreferences {
        private val m = HashMap<String, Any?>()
        override fun getAll(): MutableMap<String, *> = m
        override fun getString(key: String?, defValue: String?): String? = m[key] as? String ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = m[key] as? Int ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = m[key] as? Long ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = m[key] as? Float ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = m[key] as? Boolean ?: defValue
        override fun contains(key: String?): Boolean = m.containsKey(key)
        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val ops = ArrayList<() -> Unit>()
            override fun putString(k: String?, v: String?) = apply { if (k != null) ops += { m[k] = v } }
            override fun putStringSet(k: String?, v: MutableSet<String>?) = this
            override fun putInt(k: String?, v: Int) = apply { if (k != null) ops += { m[k] = v } }
            override fun putLong(k: String?, v: Long) = apply { if (k != null) ops += { m[k] = v } }
            override fun putFloat(k: String?, v: Float) = apply { if (k != null) ops += { m[k] = v } }
            override fun putBoolean(k: String?, v: Boolean) = apply { if (k != null) ops += { m[k] = v } }
            override fun remove(k: String?) = apply { if (k != null) ops += { m.remove(k) } }
            override fun clear() = apply { ops += { m.clear() } }
            override fun commit(): Boolean { ops.forEach { it() }; return true }
            override fun apply() { commit() }
        }
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) {}
    }

    private lateinit var srv: HttpServer
    private lateinit var testCtx: Context
    private lateinit var tmpDir: File
    private var port = 0
    private val texts = mutableListOf<String>()
    private var cookie = ""

    @Before
    fun setUp() {
        ShareState.items.clear()
        ShareState.texts.clear()
        Devices.clear()
        ShareState.running = true
        tmpDir = File.createTempFile("astradrop-test", "").apply { delete(); mkdirs() }
        val prefs = FakePrefs()
        testCtx = object : ContextWrapper(null) {
            override fun getSharedPreferences(name: String?, mode: Int): SharedPreferences = prefs
            override fun getCacheDir(): File = File(tmpDir, "cache").apply { mkdirs() }
            override fun getFilesDir(): File = File(tmpDir, "files").apply { mkdirs() }
        }
        srv = HttpServer(testCtx, onText = { t, _ -> texts += t }) { _, _ -> }
        port = srv.start(0)
        cookie = join()
    }

    @After
    fun tearDown() {
        srv.stop()
        tmpDir.deleteRecursively()
    }

    private fun exchangeRaw(raw: ByteArray): ByteArray = Socket("127.0.0.1", port).use { s ->
        s.soTimeout = 5000
        s.getOutputStream().write(raw)
        s.getInputStream().readBytes()
    }

    private fun exchangeRaw(raw: String): ByteArray = exchangeRaw(raw.toByteArray())
    private fun exchange(raw: String): String = exchangeRaw(raw).toString(Charsets.UTF_8)

    /** Opens the link with its one-time ticket, as a tap or scan does; returns the cookie header line to send. */
    private fun join(ticket: String = Devices.ticket): String {
        val r = exchange("GET /${ShareState.token}/?k=$ticket HTTP/1.1\r\nHost: x\r\nUser-Agent: iPhone\r\nConnection: close\r\n\r\n")
        assertTrue(r, r.startsWith("HTTP/1.1 302"))
        val c = Regex("Set-Cookie: ([^;\r\n]+)").find(r)?.groupValues?.get(1) ?: return ""
        return "Cookie: $c\r\n"
    }

    @Test
    fun twoRequestsShareOneConnection() {
        val t = ShareState.token
        val resp = exchange(
            "GET /$t/ HTTP/1.1\r\nHost: x\r\n$cookie\r\n" +
                "GET /$t/ HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n"
        )
        assertEquals(2, Regex("HTTP/1.1 200 OK").findAll(resp).count())
        assertTrue("first response keeps the connection open", resp.contains("Connection: keep-alive"))
        assertTrue("last response closes it", resp.contains("Connection: close"))
        assertTrue("page text comes from the translations (English without them)", resp.contains("Send to Android"))
        assertTrue(resp.contains("<html lang=\"en\">"))
        assertTrue(resp.contains("<title>AstraDrop</title>"))
        assertTrue(resp.contains("<h1>AstraDrop</h1>"))
        // keep a copy of the page so it can be looked at
        File("build/astradrop-index.html").writeText(resp.substringAfter("\r\n\r\n").substringBefore("HTTP/1.1 200 OK"))
    }

    @Test
    fun stateRouteReturnsJsonForOpenPages() {
        val t = ShareState.token
        val r = exchange("GET /$t/state HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        assertTrue(r, r.startsWith("HTTP/1.1 200"))
        for (k in listOf("\"sig\"", "\"items\"", "\"texts\"", "\"countLabel\"")) assertTrue(k + " in " + r, r.contains(k))
        val noCookie = exchange("GET /$t/state HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(noCookie.startsWith("HTTP/1.1 403"))
    }

    @Test
    fun wrongTokenGetsExpiredPage() {
        val resp = exchange("GET /nope/ HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(resp.startsWith("HTTP/1.1 404"))
        assertTrue(resp.contains("This link has expired"))
        assertTrue(resp.contains("<title>AstraDrop</title>"))
    }

    @Test
    fun withoutTheCookieNothingOpens() {
        val t = ShareState.token
        val page = exchange("GET /$t/ HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(page.startsWith("HTTP/1.1 403"))
        assertTrue(page.contains("This link has expired"))
        val ids = exchange("GET /$t/ids HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(ids.startsWith("HTTP/1.1 403"))
    }

    @Test
    fun aTicketWorksOnce() {
        val used = Devices.ticket
        val c = join(used)
        assertTrue("a fresh ticket lets a second phone in", c.isNotEmpty())
        assertTrue("the ticket changes once used", Devices.ticket != used)
        val again = exchange("GET /${ShareState.token}/?k=$used HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue("a used ticket opens nothing", again.startsWith("HTTP/1.1 403"))
        assertEquals(2, Devices.all().size)
    }

    @Test
    fun removedDeviceIsLockedOut() {
        Devices.remove(Devices.all().first().id)
        val r = exchange("GET /${ShareState.token}/ids HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        assertTrue(r.startsWith("HTTP/1.1 403"))
    }

    @Test
    fun zipWithNothingSharedSays404() {
        val resp = exchange("GET /${ShareState.token}/z HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        assertTrue(resp.startsWith("HTTP/1.1 404"))
        assertTrue(resp.contains("No files to download"))
    }

    @Test
    fun textFromTheIphoneArrives() {
        val body = "Привет https://example.com".toByteArray(Charsets.UTF_8)
        val head = "POST /${ShareState.token}/x HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        val r = exchangeRaw(head.toByteArray() + body).toString(Charsets.UTF_8)
        assertTrue(r, r.startsWith("HTTP/1.1 200"))
        assertEquals(listOf("Привет https://example.com"), texts)
    }

    @Test
    fun textForTheIphoneIsOnThePage() {
        ShareState.addText("see https://example.com/a?b=1 <now>")
        val r = exchange("GET /${ShareState.token}/ HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        assertTrue(r.contains("<a href=\"https://example.com/a?b=1\""))
        assertTrue("text is escaped", r.contains("&lt;now&gt;") && !r.contains("<now>"))
        assertTrue(r.contains("onclick=\"cp(this)\""))
    }

    @Test
    fun unreadBodyClosesConnection() {
        val resp = exchange("POST /nope/ HTTP/1.1\r\nHost: x\r\nContent-Length: 5\r\n\r\nhello")
        assertTrue(resp.contains("Connection: close"))
    }

    @Test
    fun gzipCompressesIndexPage() {
        val t = ShareState.token
        val plain = exchange("GET /$t/ HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        val raw = exchangeRaw("GET /$t/ HTTP/1.1\r\nHost: x\r\n${cookie}Accept-Encoding: gzip, deflate\r\nConnection: close\r\n\r\n")
        val sep = raw.indices.first { i ->
            i + 3 < raw.size && raw[i] == '\r'.code.toByte() && raw[i + 1] == '\n'.code.toByte() &&
                raw[i + 2] == '\r'.code.toByte() && raw[i + 3] == '\n'.code.toByte()
        }
        val hdr = raw.copyOfRange(0, sep).toString(Charsets.UTF_8)
        val body = raw.copyOfRange(sep + 4, raw.size)
        val plainBody = plain.substringAfter("\r\n\r\n").toByteArray(Charsets.UTF_8)
        assertTrue(hdr.contains("Content-Encoding: gzip"))
        assertTrue("gzip body (${body.size}) should be < 55% of plain (${plainBody.size})", body.size * 100 < plainBody.size * 55)
        val decoded = GZIPInputStream(ByteArrayInputStream(body)).readBytes().toString(Charsets.UTF_8)
        assertTrue(decoded.contains("<title>AstraDrop</title>"))
        assertTrue(decoded.contains("<h1>AstraDrop</h1>"))
        assertTrue("no wallpaper any more", !decoded.contains("/w/d"))
    }

    @Test
    fun wallpaperRouteIsGone() {
        val r = exchange("GET /w/d HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(!r.startsWith("HTTP/1.1 200") && !r.startsWith("HTTP/1.1 304"))
    }

    @Test
    fun chunkedUploadSupportsResumeAndCancel() {
        val t = ShareState.token
        val init = exchange("POST /$t/up/init?n=vid.mp4&s=10 HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: 0\r\nConnection: close\r\n\r\n")
        assertTrue(init, init.startsWith("HTTP/1.1 200"))
        val id = Regex("\"id\":\"([^\"]+)\"").find(init)!!.groupValues[1]

        val part1 = "hello".toByteArray()
        val c1 = exchangeRaw(
            ("POST /$t/up/chunk?id=$id&off=0 HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: ${part1.size}\r\nConnection: close\r\n\r\n").toByteArray() + part1
        ).toString(Charsets.UTF_8)
        assertTrue(c1, c1.startsWith("HTTP/1.1 200") && c1.contains("\"offset\":5"))

        val resume = exchange("POST /$t/up/init?n=vid.mp4&s=10&id=$id HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: 0\r\nConnection: close\r\n\r\n")
        assertTrue(resume, resume.contains("\"offset\":5"))

        val cancel = exchange("POST /$t/up/cancel?id=$id HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: 0\r\nConnection: close\r\n\r\n")
        assertTrue(cancel, cancel.startsWith("HTTP/1.1 200"))
        assertFalse(File(testCtx.cacheDir, "uploads/$id.part").exists())
    }

    @Test
    fun pinModeGatesRootAndIssuesCookie() {
        PinPref.set(testCtx, "2468")
        val page = exchange("GET / HTTP/1.1\r\nHost: x\r\nConnection: close\r\n\r\n")
        assertTrue(page, page.startsWith("HTTP/1.1 200") && page.contains("Enter PIN"))

        val bad = exchange("POST /pin HTTP/1.1\r\nHost: x\r\nContent-Length: 4\r\nConnection: close\r\n\r\n0000")
        assertTrue(bad, bad.startsWith("HTTP/1.1 403"))

        val good = exchange("POST /pin HTTP/1.1\r\nHost: x\r\nContent-Length: 4\r\nConnection: close\r\n\r\n2468")
        assertTrue(good, good.startsWith("HTTP/1.1 200") && good.contains("Set-Cookie: ad=") && good.contains("\"ok\":true"))
    }

    @Test
    fun saveFolderSanitizesPathChars() {
        assertEquals("MyPhotos", SaveFolderPref.sanitize("  /My:Photos*? "))
        assertEquals("AstraDrop", SaveFolderPref.sanitize("///"))
    }

    @Test
    fun videoCompressScalesEvenDimensions() {
        assertEquals(1920 to 1080, VideoCompressPref.scaledSize(3840, 2160, 1920))
        assertEquals(1280 to 720, VideoCompressPref.scaledSize(3840, 2160, 1280))
        assertEquals(1080 to 1920, VideoCompressPref.scaledSize(2160, 3840, 1920))
        assertEquals(1280 to 720, VideoCompressPref.scaledSize(1280, 720, 1920))
    }

    @Test
    fun pngMimeResolutionFromExtension() {
        assertEquals("image/png", ShareState.resolveMime(null, "shot.png"))
        assertEquals("image/png", ShareState.resolveMime("application/octet-stream", "shot.PNG"))
        assertEquals("image/png", ShareState.resolveMime("*/*", "transparent.png"))
        assertEquals("image/jpeg", ShareState.resolveMime("image/jpeg", "photo.bin"))
        assertEquals("image/webp", ShareState.resolveMime(null, "pic.webp"))
    }

    @Test
    fun headAndBotRequestsDoNotBurnTicket() {
        val t = ShareState.token
        val ticket = Devices.ticket
        val headResp = exchange("HEAD /$t/?k=$ticket HTTP/1.1\r\nHost: x\r\nUser-Agent: iPhone\r\nConnection: close\r\n\r\n")
        assertTrue(headResp, headResp.startsWith("HTTP/1.1 200"))
        val botResp = exchange("GET /$t/?k=$ticket HTTP/1.1\r\nHost: x\r\nUser-Agent: WhatsApp/2.23\r\nConnection: close\r\n\r\n")
        assertTrue(botResp, botResp.startsWith("HTTP/1.1 200"))
        assertFalse(botResp.contains("Set-Cookie:"))

        val c = join(ticket)
        assertTrue(c.startsWith("Cookie: ad="))
    }

    @Test
    fun pooledTicketsAllowSimultaneousPhones() {
        val firstTicket = Devices.ticket
        Devices.rotateIntoPool()
        val secondTicket = Devices.ticket
        assertFalse(firstTicket == secondTicket)

        val c1 = join(firstTicket)
        val c2 = join(secondTicket)
        assertTrue(c1.startsWith("Cookie: ad="))
        assertTrue(c2.startsWith("Cookie: ad="))
        assertFalse(c1 == c2)
        assertEquals(3, Devices.all().size)
    }

    @Test
    fun copyUrlDoesNotInvalidateQrTicket() {
        ShareState.host = "192.168.1.5"
        ShareState.port = port
        val qrBefore = ShareState.url()!!
        val copied = ShareState.copyUrl()!!
        val qrAfter = ShareState.url()!!
        assertEquals(qrBefore, qrAfter)
        assertFalse(copied == qrBefore)

        val copiedTicket = copied.substringAfter("?k=")
        val qrTicket = qrBefore.substringAfter("?k=")
        assertTrue(join(copiedTicket).startsWith("Cookie: ad="))
        assertTrue(join(qrTicket).startsWith("Cookie: ad="))
    }

    @Test
    fun webTextsAreIsolatedPerDevice() {
        val c2 = join(Devices.issueTicket())
        val t = ShareState.token
        val r1 = exchange("POST /$t/x HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: 7\r\nConnection: close\r\n\r\nfromOne")
        assertTrue(r1, r1.startsWith("HTTP/1.1 200"))
        val r2 = exchange("POST /$t/x HTTP/1.1\r\nHost: x\r\n${c2}Content-Length: 7\r\nConnection: close\r\n\r\nfromTwo")
        assertTrue(r2, r2.startsWith("HTTP/1.1 200"))

        val page1 = exchange("GET /$t/ HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        val page2 = exchange("GET /$t/ HTTP/1.1\r\nHost: x\r\n${c2}Connection: close\r\n\r\n")
        assertTrue(page1.contains("fromOne"))
        assertFalse(page1.contains("fromTwo"))
        assertTrue(page2.contains("fromTwo"))
        assertFalse(page2.contains("fromOne"))
    }

    @Test
    fun pinPageExposesInputAndOneTimeCodeUnlocks() {
        val code = PinPref.newOneTime()
        val page = exchange("GET / HTTP/1.1\r\nHost: x\r\nUser-Agent: Chrome\r\nConnection: close\r\n\r\n")
        assertTrue(page, page.startsWith("HTTP/1.1 200"))
        assertTrue(page, page.contains("id=\"pin\""))
        assertFalse(page, page.contains(".up input{display:none}"))
        assertTrue(page, page.contains(".up input[type=file]{display:none}"))

        val unlock = exchange(
            "POST /pin HTTP/1.1\r\nHost: x\r\nUser-Agent: Chrome\r\nContent-Length: ${code.length}\r\nConnection: close\r\n\r\n$code"
        )
        assertTrue(unlock, unlock.startsWith("HTTP/1.1 200"))
        assertTrue(unlock, unlock.contains("Set-Cookie: ad="))
        assertTrue(unlock, unlock.contains("\"ok\":true"))
        assertTrue(unlock, unlock.contains("\"url\":\"/${ShareState.token}/\""))
    }

    @Test
    fun dragDropIsScopedToUploadBox() {
        val t = ShareState.token
        val page = exchange("GET /$t/ HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        assertTrue(page, page.startsWith("HTTP/1.1 200"))
        assertTrue(page, page.contains("box.addEventListener('drop'"))
        assertTrue(page, page.contains("box.contains(e.target)"))
        assertTrue(page, page.contains("dropEffect='none'"))
        assertFalse(page, page.contains("document.addEventListener('drop',function(e){dragN=0;box.classList.remove('drag');if(e.dataTransfer"))
        assertFalse(page, page.contains("content:\" ›\""))
        assertTrue(page, page.contains(".tip summary{cursor:pointer;font-weight:600;color:var(--link);list-style:none;display:inline-flex;align-items:center;gap:7px}"))
    }

    @Test
    fun folderUploadAcceptsRelativePathAndDropScriptWalksDirectories() {
        assertEquals("Trip/Day 1/Day 2", HttpServer.cleanFolder("Trip\\Day 1/../Day 2"))
        assertEquals("Vacation/Photos", HttpServer.cleanFolder("/./Vacation/../Photos/"))
        assertEquals("", HttpServer.cleanFolder("../.."))

        val t = ShareState.token
        val page = exchange("GET /$t/ HTTP/1.1\r\nHost: x\r\n${cookie}Connection: close\r\n\r\n")
        assertTrue(page, page.startsWith("HTTP/1.1 200"))
        assertTrue(page, page.contains("webkitGetAsEntry"))
        assertTrue(page, page.contains("createReader"))
        assertTrue(page, page.contains("readEntries"))
        assertTrue(page, page.contains("&p="))
        assertTrue(page, page.contains("No files found in folder"))

        val initResp = exchange("POST /$t/up/init?n=note.txt&m=text/plain&s=5&p=Work%2FNotes HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: 0\r\nConnection: close\r\n\r\n")
        assertTrue(initResp, initResp.startsWith("HTTP/1.1 200"))
        val id = Regex("\"id\":\"([^\"]+)\"").find(initResp)?.groupValues?.get(1) ?: ""
        assertTrue("Expected staged upload id in $initResp", id.isNotEmpty())
        val chunkResp = exchange("POST /$t/up/chunk?id=$id&off=0 HTTP/1.1\r\nHost: x\r\n${cookie}Content-Length: 5\r\nConnection: close\r\n\r\nhello")
        assertTrue(chunkResp, chunkResp.startsWith("HTTP/1.1 200"))
        assertTrue(chunkResp, chunkResp.contains("\"offset\":5"))
    }

    @Test
    fun iphonePairsForPushAndBannerGoes() {
        val t = ShareState.token
        fun get(path: String, host: String = "x", ck: String = "") =
            exchange("GET $path HTTP/1.1\r\nHost: $host\r\n${ck}Connection: close\r\n\r\n")
        val page = get("/$t/", "192.168.1.5:8080", cookie)
        assertTrue(page, page.contains("id=\"pairb\""))
        val frag = Regex("herrkaizer\\.github\\.io/AstraDrop/#([A-Za-z0-9_-]+)").find(page)!!.groupValues[1]
        val j = org.json.JSONObject(String(WebPush.unb64(frag)))
        assertEquals("http://192.168.1.5:8080/pp", j.getString("u"))
        assertEquals(65, WebPush.unb64(j.getString("k")).size)
        val ua = WebPush.b64(WebPush.rawPublic(WebPush.newKeyPair().public as java.security.interfaces.ECPublicKey))
        val auth = WebPush.b64(ByteArray(16) { it.toByte() })
        val e = java.net.URLEncoder.encode("https://web.push.apple.com/QGuQyavXutnMH4qD1PKBV8", "UTF-8")
        val bad = get("/pp?c=nope&e=$e&p=$ua&a=$auth")
        assertTrue(bad, bad.startsWith("HTTP/1.1 403"))
        val code = j.getString("c")
        val ok = get("/pp?c=$code&e=$e&p=$ua&a=$auth")
        assertTrue(ok, ok.startsWith("HTTP/1.1 200"))
        val peers = PushPeers.all(testCtx)
        assertEquals(1, peers.size)
        assertEquals("https://web.push.apple.com/QGuQyavXutnMH4qD1PKBV8", peers[0].sub.endpoint)
        // the code works once only
        assertTrue(get("/pp?c=$code&e=$e&p=$ua&a=$auth").startsWith("HTTP/1.1 403"))
        assertFalse(get("/$t/", "192.168.1.5:8080", cookie).contains("id=\"pairb\""))
        PushPeers.remove(testCtx, peers[0].id)
    }
}
