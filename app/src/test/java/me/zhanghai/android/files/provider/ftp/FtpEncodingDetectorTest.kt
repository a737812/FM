package me.zhanghai.android.files.provider.ftp

import me.zhanghai.android.files.provider.ftp.client.Authenticator
import me.zhanghai.android.files.provider.ftp.client.Authority
import me.zhanghai.android.files.provider.ftp.client.Client
import me.zhanghai.android.files.provider.ftp.client.FtpEncodingDetector
import me.zhanghai.android.files.provider.ftp.client.Mode
import me.zhanghai.android.files.provider.ftp.client.Protocol
import me.zhanghai.android.files.provider.ftp.client.deepestAsciiDirectory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.Charset
import java.util.Collections
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class FtpEncodingDetectorTest {
    private val servers = mutableListOf<FakeFtpServer>()

    @After
    fun tearDown() {
        servers.forEach { it.close() }
    }

    private fun detect(
        names: List<String>,
        encoding: String,
        locale: Locale = Locale.ENGLISH
    ): String? =
        FtpEncodingDetector.detect(names.joinToString("\r\n").toByteArray(charset(encoding)), locale)

    @Test
    fun asciiTellsNothing() {
        assertNull(detect(listOf("a.txt", "Program Files"), "US-ASCII"))
        assertNull(FtpEncodingDetector.detect(ByteArray(0)))
    }

    @Test
    fun utf8IsStrict() {
        assertTrue(FtpEncodingDetector.isStrictUtf8("电影 é Я 😀".toByteArray()))
        assertFalse(FtpEncodingDetector.isStrictUtf8("电影".toByteArray(charset("GBK"))))
        // Cut in the middle of a character.
        assertFalse(FtpEncodingDetector.isStrictUtf8("电".toByteArray().copyOf(2)))
        // Overlong slash, and half of a surrogate pair.
        assertFalse(FtpEncodingDetector.isStrictUtf8(bytes(0xC0, 0xAF)))
        assertFalse(FtpEncodingDetector.isStrictUtf8(bytes(0xED, 0xA0, 0x80)))
    }

    @Test
    fun utf8IsUtf8InEveryLanguage() {
        val names = listOf("电影", "テスト", "Документы", "Müller", "문서", "a.txt")
        for (language in listOf("en", "zh", "ja", "ko", "ru", "es")) {
            assertEquals("UTF-8", detect(names, "UTF-8", Locale(language)))
        }
    }

    @Test
    fun chineseWindowsNames() {
        val names = listOf("电影", "音乐", "新建文件夹", "工作报告（最终版）.docx", "照片2024.jpg")
        assertEquals("GB18030", detect(names, "GBK"))
        assertEquals("GB18030", detect(names, "GB18030"))
        assertEquals("GB18030", detect(names, "GBK", Locale.SIMPLIFIED_CHINESE))
        // The language of the phone only breaks ties.
        assertEquals("GB18030", detect(names, "GBK", Locale("ru")))
        assertEquals("GB18030", detect(names, "GBK", Locale.JAPAN))
        assertEquals("GB18030", detect(listOf("电影"), "GBK"))
    }

    @Test
    fun chineseListings() {
        val unix = "drwxr-xr-x 1 ftp ftp            0 Jan 01  2024 电影\r\n" +
            "-rw-r--r-- 1 ftp ftp         1024 Jan 01  2024 说明.txt\r\n" +
            "-rw-r--r-- 1 ftp ftp         1024 Jan 01  2024 readme.txt\r\n"
        val windows = "01-01-24  10:00AM       <DIR>          下载\r\n" +
            "01-01-24  10:00AM                 1024 课程表.xlsx\r\n"
        val machine = "type=dir;modify=20240101000000; 软件\r\n" +
            "type=file;size=5;modify=20240101000000; 使用手册.pdf\r\n"
        for (listing in listOf(unix, windows, machine)) {
            assertEquals(
                "GB18030",
                FtpEncodingDetector.detect(listing.toByteArray(charset("GBK")), Locale.ENGLISH)
            )
        }
    }

    @Test
    fun fourByteGb18030() {
        assertEquals("GB18030", detect(listOf("电影㐀.txt", "音乐"), "GB18030"))
    }

    @Test
    fun mixedAsciiAndCjk() {
        val names = listOf("Photo_北京_2024-01.jpg", "backup.zip", "v1.2测试版setup.exe", "README")
        assertEquals("GB18030", detect(names, "GBK"))
        assertEquals("UTF-8", detect(names, "UTF-8"))
    }

    @Test
    fun traditionalChineseNames() {
        val names = listOf("電影", "音樂", "下載", "我的文件", "會議記錄.doc")
        assertEquals("Big5", detect(names, "Big5"))
        assertEquals("Big5", detect(names, "Big5", Locale.TRADITIONAL_CHINESE))
    }

    @Test
    fun japaneseNames() {
        val names = listOf("ドキュメント", "新しいフォルダー", "写真", "日本語のファイル.txt")
        assertEquals("Shift_JIS", detect(names, "Shift_JIS"))
        assertEquals("Shift_JIS", detect(names, "Shift_JIS", Locale.JAPAN))
    }

    @Test
    fun koreanNames() {
        val names = listOf("음악", "사진", "다운로드", "문서", "영화")
        assertEquals("EUC-KR", detect(names, "EUC-KR"))
        assertEquals("EUC-KR", detect(listOf("문서"), "EUC-KR", Locale.KOREA))
    }

    @Test
    fun cyrillicNames() {
        val names = listOf("Документы", "Музыка", "Новая папка", "Фото 2024.jpg", "отчёт.doc")
        assertEquals("windows-1251", detect(names, "windows-1251"))
        assertEquals("windows-1251", detect(names, "windows-1251", Locale("ru")))
        assertEquals("windows-1251", detect(listOf("ДОКУМЕНТЫ"), "windows-1251"))
    }

    @Test
    fun westernNames() {
        val names = listOf("Música", "Año nuevo.txt", "déjà vu.mp3", "Größe.doc", "Übung")
        assertEquals("windows-1252", detect(names, "windows-1252"))
    }

    @Test
    fun aBrokenNameDoesNotGarbleAUtf8Server() {
        val lines = listOf("电影", "音乐", "照片").map { it.toByteArray() } +
            "旧文件".toByteArray(charset("GBK"))
        assertEquals("UTF-8", FtpEncodingDetector.detect(lines, Locale.SIMPLIFIED_CHINESE))
    }

    @Test
    fun aCutNameDoesNotHideTheEncoding() {
        val lines = listOf("电影", "音乐", "照片", "新建文件夹")
            .map { it.toByteArray(charset("GBK")) } + bytes(0xB5, 0xE7, 0xD3)
        assertEquals("GB18030", FtpEncodingDetector.detect(lines, Locale.ENGLISH))
    }

    @Test
    fun deepestAsciiDirectories() {
        assertEquals("/", "/电影/a".deepestAsciiDirectory())
        assertEquals("/d", "/d/电影/a".deepestAsciiDirectory())
        assertEquals("/d", "/d/my电影".deepestAsciiDirectory())
        assertEquals("/d/e", "/d/e".deepestAsciiDirectory())
    }

    @Test(timeout = 30_000)
    fun aServerThatNeedsToBeAskedSendsUtf8() {
        val server = serve(utf8Reply = "200 UTF8 on")
        assertEquals(NAMES, list(server.authority("UTF-8"), "/"))
        assertTrue("OPTS UTF8 ON" in server.commands)
        assertEquals("Nothing to find out", 1, server.connections.get())
        assertEquals(NAMES, list(server.authority("AUTO"), "/"))
    }

    @Test(timeout = 30_000)
    fun aServerWithoutUtf8IsDetected() {
        for (encoding in listOf("UTF-8", "AUTO")) {
            val server = serve(utf8Reply = "501 no")
            val authority = server.authority(encoding)
            assertEquals(NAMES, list(authority, "/"))
            // Commands go in the same encoding as the listing.
            assertEquals("hello", read(authority, "/电影/说明.txt"))
            assertTrue("RETR /电影/说明.txt" in server.commands)
            // And it's only found out once.
            val connections = server.connections.get()
            assertEquals(NAMES, list(authority, "/"))
            assertEquals(connections, server.connections.get())
        }
    }

    @Test(timeout = 30_000)
    fun aPathIsSentInTheRightEncodingWithoutListingItFirst() {
        for (encoding in listOf("UTF-8", "AUTO")) {
            val server = serve(utf8Reply = "501 no")
            assertEquals("hello", read(server.authority(encoding), "/电影/说明.txt"))
            assertTrue("RETR /电影/说明.txt" in server.commands)
        }
    }

    @Test(timeout = 30_000)
    fun aServerThatAcceptsUtf8ButDoesNotSendItIsOnlyDetectedByAuto() {
        val server = serve(utf8Reply = "200 ok", isUtf8Honored = false)
        assertEquals(NAMES, list(server.authority("AUTO"), "/"))
        assertTrue(list(server.authority("UTF-8"), "/").any { '\uFFFD' in it })
    }

    @Test(timeout = 30_000)
    fun aChosenEncodingIsFinal() {
        val server = serve(utf8Reply = "200 ok")
        assertEquals(NAMES, list(server.authority("GBK"), "/"))
        assertFalse(server.commands.any { it.startsWith("OPTS") })
        // Even if it's wrong.
        assertFalse("电影" in list(server.authority("ISO-8859-1"), "/"))
    }

    private fun serve(utf8Reply: String, isUtf8Honored: Boolean = true): FakeFtpServer =
        FakeFtpServer(utf8Reply, isUtf8Honored).also { servers += it }

    private fun list(authority: Authority, path: String): List<String> {
        Client.authenticator = PASSWORDS
        return Client.listDirectory(TestPath(authority, path))
            .map { it.remotePath.substringAfterLast('/') }
    }

    private fun read(authority: Authority, path: String): String {
        Client.authenticator = PASSWORDS
        return Client.retrieveFile(TestPath(authority, path)).use { String(it.readBytes()) }
    }

    private class TestPath(
        override val authority: Authority,
        override val remotePath: String
    ) : Client.Path {
        override fun resolve(other: String): Client.Path =
            TestPath(authority, "${remotePath.removeSuffix("/")}/$other")
    }

    /**
     * A Chinese PC: everything is GBK until the client asks for UTF-8, if it's able to.
     */
    private class FakeFtpServer(
        private val utf8Reply: String,
        private val isUtf8Honored: Boolean
    ) {
        private val loopback = InetAddress.getByName("127.0.0.1")
        private val server = ServerSocket(0, 5, loopback)
        private val sockets = Collections.synchronizedList(mutableListOf<Socket>())

        /** As the server understood them. */
        val commands: MutableList<String> = Collections.synchronizedList(mutableListOf<String>())
        val connections = AtomicInteger()

        init {
            thread(isDaemon = true) {
                try {
                    while (true) {
                        val socket = server.accept().also { sockets += it }
                        connections.incrementAndGet()
                        thread(isDaemon = true) {
                            try {
                                socket.use { serve(it) }
                            } catch (e: IOException) {
                                // The client left.
                            }
                        }
                    }
                } catch (e: IOException) {
                    // The test is over.
                }
            }
        }

        fun authority(encoding: String): Authority =
            Authority(
                Protocol.FTP, "127.0.0.1", server.localPort, "user", Mode.PASSIVE, encoding
            )

        fun close() {
            server.close()
            synchronized(sockets) { sockets.forEach { it.close() } }
        }

        private fun serve(socket: Socket) {
            val output = socket.getOutputStream()
            fun reply(line: String) {
                output.write("$line\r\n".toByteArray(Charsets.US_ASCII))
                output.flush()
            }

            var names: Charset = charset("GBK")
            var dataServer: ServerSocket? = null
            fun send(data: ByteArray) {
                reply("150 here it comes")
                dataServer!!.use { listener ->
                    listener.accept().use { it.getOutputStream().write(data) }
                }
                reply("226 done")
            }

            reply("220 ready")
            val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
            while (true) {
                val line = input.readLine() ?: return
                val command = String(line.toByteArray(Charsets.ISO_8859_1), names)
                commands += command
                when (command.substringBefore(' ')) {
                    "USER" -> reply("331 password")
                    "PASS" -> reply("230 welcome")
                    "OPTS" -> {
                        if (utf8Reply.startsWith("2") && isUtf8Honored) {
                            names = Charsets.UTF_8
                        }
                        reply(utf8Reply)
                    }
                    "TYPE", "NOOP" -> reply("200 ok")
                    "SYST" -> reply("215 UNIX Type: L8")
                    "PASV" -> {
                        val newServer = ServerSocket(0, 1, loopback)
                        dataServer = newServer
                        val port = newServer.localPort
                        reply("227 Entering Passive Mode (127,0,0,1,${port / 256},${port % 256})")
                    }
                    "LIST" -> {
                        val listing = NAMES.joinToString("") {
                            "-rw-r--r-- 1 ftp ftp 5 Jan 01 2024 $it\r\n"
                        }
                        send(listing.toByteArray(names))
                    }
                    "RETR" -> send("hello".toByteArray())
                    "QUIT" -> {
                        reply("221 bye")
                        return
                    }
                    else -> reply("500 unknown command")
                }
            }
        }
    }

    companion object {
        private val NAMES = listOf("电影", "音乐", "新建文件夹", "readme.txt")

        private val PASSWORDS = object : Authenticator {
            override fun getPassword(authority: Authority): String = "password"
        }

        private fun bytes(vararg values: Int): ByteArray =
            ByteArray(values.size) { values[it].toByte() }
    }
}
