/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import me.zhanghai.android.files.webaccess.WebAccessAddresses.Kind
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.file.Files

/** The chat of the browser access and the addresses it offers (#46). */
class WebChatTest {
    private lateinit var base: File
    private lateinit var received: File
    private lateinit var chat: WebChat
    private lateinit var server: WebAccessServer
    private val code = "ABCD2345"

    @Before
    fun setUp() {
        base = Files.createTempDirectory("omchat").toFile()
        val root = File(base, "storage").apply { mkdirs() }
        received = File(root, "Download/OpenManager")
        chat = WebChat(received)
        server = WebAccessServer(root, code, "INDEX", "Test phone", null, chat)
        server.start(0..0)
    }

    @After
    fun tearDown() {
        server.stop()
        base.deleteRecursively()
    }

    private class Reply(val status: Int, val body: String, val disposition: String?, val type: String?)

    private fun call(method: String, path: String, query: String = "", key: String? = code, body: ByteArray? = null): Reply {
        val connection = URL("http://127.0.0.1:${server.port}$path?$query").openConnection() as HttpURLConnection
        connection.requestMethod = method
        key?.let { connection.setRequestProperty("X-OM-Key", it) }
        if (body != null) {
            connection.doOutput = true
            connection.setFixedLengthStreamingMode(body.size)
            connection.outputStream.use { it.write(body) }
        }
        val status = connection.responseCode
        val text = (if (status >= 400) connection.errorStream else connection.inputStream)
            ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        return Reply(status, text, connection.getHeaderField("Content-Disposition"), connection.contentType)
    }

    private fun sendFile(name: String, content: String): Reply =
        call("PUT", "/api/chat/up", "n=" + URLEncoder.encode(name, "UTF-8"), body = content.toByteArray())

    @Test
    fun everyEndpointNeedsTheCode() {
        chat.send(true, "secret")
        for ((method, path) in listOf(
            "GET" to "/api/chat", "POST" to "/api/chat", "PUT" to "/api/chat/up", "GET" to "/api/chat/dl"
        )) {
            val body = if (method == "GET") null else "x".toByteArray()
            assertEquals("$method $path", 401, call(method, path, "id=1&n=a.txt", key = null, body = body).status)
            assertEquals("$method $path", 401, call(method, path, "id=1&n=a.txt&k=WRONG", key = null, body = body).status)
        }
        assertEquals(1, chat.after(0).size)
        assertFalse(received.exists())
    }

    @Test
    fun messagesGoBothWays() {
        val heard = ArrayList<String>()
        chat.onMessage = { synchronized(heard) { heard.add(it.text) } }
        assertEquals(200, call("POST", "/api/chat", body = "hola ñ 😀".toByteArray()).status)
        chat.send(true, "reply")
        assertEquals(listOf("hola ñ 😀", "reply"), heard)
        assertEquals(listOf(false, true), chat.after(0).map { it.fromPhone })
        val all = call("GET", "/api/chat", "since=0")
        assertTrue(all.body, all.body.contains("\"last\":2") && all.body.contains("hola ñ 😀") && all.body.contains("\"phone\":true"))
        val new = call("GET", "/api/chat", "since=1").body
        assertFalse(new.contains("hola"))
        assertTrue(new.contains("reply"))
        assertTrue(call("GET", "/api/chat", "since=2").body.contains("\"messages\":[]"))
        // Without a chat there is nothing there.
        val plain = WebAccessServer(File(base, "storage"), code, "INDEX")
        server.stop()
        server = plain
        plain.start(0..0)
        assertEquals(404, call("GET", "/api/chat").status)
    }

    @Test
    fun textCannotBecomeMarkup() {
        val text = "</script><img src=x onerror=\"alert(1)\">&amp;\\"
        chat.send(true, text)
        val body = call("GET", "/api/chat").body
        assertFalse(body, body.contains('<') || body.contains('>') || body.contains('&'))
        assertTrue(body, body.contains("\\u003c/script\\u003e\\u003cimg src=x onerror=\\\"alert(1)\\\"\\u003e\\u0026amp;\\\\"))
        // The page only ever adds it as text.
        val page = listOf("src/main", "app/src/main").map { File(it, "assets/om_web/index.html") }.first { it.exists() }.readText()
        val add = page.substringAfter("function addMessage(m){").substringBefore("\nfunction poll")
        assertTrue(add.contains("createTextNode(m.text)") && add.contains("\"📄 \"+m.file"))
        assertFalse(add.contains("innerHTML") || add.contains("insertAdjacentHTML"))
    }

    @Test
    fun textsAndHistoryAreLimited() {
        assertNull(chat.send(true, " \n\u0000 "))
        assertEquals("a\nb\tc", chat.send(true, " a\r\nb\u0007\tc\u202E ")!!.text)
        assertEquals(400, call("POST", "/api/chat", body = "  ".toByteArray()).status)
        val longest = "ñ".repeat(WebChat.MAX_TEXT)
        assertEquals(200, call("POST", "/api/chat", body = longest.toByteArray()).status)
        assertEquals(413, call("POST", "/api/chat", body = (longest + "x").toByteArray()).status)
        assertEquals(413, call("POST", "/api/chat", body = ByteArray(WebChat.MAX_TEXT * 20) { 'x'.code.toByte() }).status)
        repeat(WebChat.MAX_MESSAGES + 50) { chat.send(true, "m$it") }
        assertEquals(WebChat.MAX_MESSAGES, chat.after(0).size)
        assertEquals("m${WebChat.MAX_MESSAGES + 49}", chat.after(0).last().text)
        chat.clear()
        assertTrue(chat.after(0).isEmpty())
    }

    @Test
    fun filesOnlyGoToTheirFolderWithASafeName() {
        assertEquals(200, sendFile("../../evil.txt", "one").status)
        assertEquals("one", File(received, "evil.txt").readText())
        // Never replaced.
        assertEquals(200, sendFile("evil.txt", "two").status)
        assertEquals("one", File(received, "evil.txt").readText())
        assertEquals("two", File(received, "evil (2).txt").readText())
        assertEquals(setOf("evil.txt", "evil (2).txt"), received.list()!!.toSet())
        assertEquals(listOf("evil.txt", "evil (2).txt"), chat.after(0).map { it.attachment!!.name })
        assertEquals(File(received, "evil.txt").path, chat.after(0).first().attachment!!.location)
        assertFalse(File(base, "evil.txt").exists())
    }

    @Test
    fun filesOfTheChatAreDownloadedNeverShown() {
        chat.send(true, WebChat.Attachment("página.html", 5, null) { "<b>x".toByteArray().plus(10).inputStream() })
        val reply = call("GET", "/api/chat/dl", "id=1")
        assertEquals(200, reply.status)
        assertEquals("<b>x\n", reply.body)
        assertEquals("application/octet-stream", reply.type)
        assertTrue(reply.disposition!!.startsWith("attachment"))
        assertEquals(404, call("GET", "/api/chat/dl", "id=2").status)
        chat.send(true, WebChat.Attachment("gone", 5, null) { throw java.io.FileNotFoundException() })
        assertEquals(404, call("GET", "/api/chat/dl", "id=2").status)
    }

    @Test
    fun sharingSomeFilesTakesNoFiles() {
        server.stop()
        val readOnly = WebChat(null)
        server = WebAccessServer(File(base, "storage"), code, "INDEX", "Test phone", setOf("a"), readOnly)
        server.start(0..0)
        assertEquals(403, sendFile("a.txt", "x").status)
        assertEquals(200, call("POST", "/api/chat", body = "hi".toByteArray()).status)
        assertTrue(call("GET", "/api/chat").body.contains("\"files\":false"))
        assertFalse(received.exists())
    }

    @Test
    fun namesFromOutsideAreMadeSafe() {
        assertEquals("passwd", WebChat.safeName("/etc/passwd"))
        assertEquals("a.txt", WebChat.safeName("C:\\temp\\a.txt"))
        assertEquals("nomedia", WebChat.safeName("...nomedia"))
        assertEquals("a_b_.txt", WebChat.safeName("a<b?.txt "))
        assertEquals("photogpj.exe", WebChat.safeName("photo\u202Egpj.exe"))
        for (name in listOf("", "..", "/", " . ", "\u0000")) assertEquals("file", WebChat.safeName(name))
        val long = WebChat.safeName("😀".repeat(200) + ".jpeg")
        assertTrue(long.endsWith("😀.jpeg") && long.toByteArray().size <= 180)
    }

    @Test
    fun addressesOfEveryNetworkButTheMobileOne() {
        val found = listOf(
            "rmnet_data0" to "10.1.2.3", "wlan0" to "192.168.1.20", "ap0" to "192.168.43.1", "rndis0" to "192.168.42.129",
            "swlan0" to "192.168.43.1", "tun0" to "10.8.0.2"
        )
        assertEquals(
            listOf(
                "192.168.1.20" to Kind.WIFI, "192.168.43.1" to Kind.HOTSPOT, "192.168.42.129" to Kind.USB,
                "10.8.0.2" to Kind.OTHER
            ), WebAccessAddresses.choose(found, "192.168.1.20").map { it.host to it.kind }
        )
        // Not connected to any network: the Wi-Fi's own address is that of the hotspot.
        assertEquals(Kind.HOTSPOT, WebAccessAddresses.choose(listOf("wlan0" to "192.168.43.1"), null).single().kind)
        assertEquals(Kind.WIFI, WebAccessAddresses.kindOf("eth0", isWifiConnection = true))
        assertTrue(WebAccessAddresses.choose(listOf("ccmni1" to "10.0.0.5"), null).isEmpty())
    }

    @Test
    fun wifiCodesEscapeTheirSeparators() {
        assertEquals("WIFI:T:WPA;S:AndroidShare_1;P:abc123;;", WebAccessAddresses.wifiQrText("AndroidShare_1", "abc123"))
        assertEquals("WIFI:T:WPA;S:a\\;b\\:c;P:\\\\\\\"\\,;;", WebAccessAddresses.wifiQrText("a;b:c", "\\\","))
        assertEquals("WIFI:T:nopass;S:open;;", WebAccessAddresses.wifiQrText("open", null))
    }
}
