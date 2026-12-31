package me.zhanghai.android.files.appmanager.watch

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WatchLogTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun event(ns: Int, rest: String) = "{\"ns\":$ns,\"pid\":5,\"tid\":6,\"uid\":10123,\"thread\":\"main\",$rest}\n"
    private fun open(ns: Int, path: String, mode: String = "read") =
        event(ns, "\"kind\":\"open\",\"path\":\"$path\",\"mode\":\"$mode\",\"create\":false")

    @Test
    fun `the same thing is one row, whatever the pieces it arrives in`() {
        val file = folder.newFile()
        val all = "{\"kind\":\"ready\",\"kernel\":\"6.1\",\"can_see\":{\"open\":{\"seen\":true},\"binder\":{\"seen\":false}}}\n" +
            open(1, "/a") + open(2, "/ñ 日") + open(3, "/a") + open(4, "/a", "write") + "not JSON\n" +
            event(5, "\"kind\":\"rename\",\"path\":\"/a\",\"to\":\"/b\"") + "{\"kind\":\"lost\",\"count\":7}\n{\"kind\":\"end\",\"why\":\"size\"}\n"
        val log = WatchLog()
        for (byte in all.toByteArray()) {
            file.appendBytes(byteArrayOf(byte))
            assertTrue(log.read(file, 0))
        }
        assertFalse(log.read(file, 0))
        assertEquals(
            listOf("rename /a /b 1", "open /a write 1", "open /a read 2", "open /ñ 日 read 1"),
            log.rows(null, "").map { "${it.kind} ${it.text} ${it.detail} ${it.count}" }
        )
        assertEquals(listOf("binder"), log.notSeen)
        assertEquals(7, log.lost)
        assertEquals("size", log.ended)
        assertEquals(5, log.total)
    }

    @Test
    fun `calls are totals, also after the kernel forgets them`() {
        val file = folder.newFile()
        val log = WatchLog()
        for ((i, count) in listOf(3, 10, 2, 4).withIndex()) {
            file.appendText("{\"kind\":\"binder\",\"uid\":1,\"interface\":\"a.IB\",\"code\":4,\"count\":$count}\n")
            log.read(file, i.toLong())
        }
        val row = log.rows(WatchLog.Group.SERVICES, "").single()
        assertEquals(14, row.count)
        assertEquals("4", row.detail)
        assertEquals(3, row.lastNs)
    }

    @Test
    fun `addresses go to the network, and programs of the phone do not`() {
        val file = folder.newFile()
        fun to(family: String, address: String) = event(1, "\"kind\":\"connect\",\"family\":\"$family\",\"address\":\"$address\",\"port\":443")
        file.writeText(to("ipv4", "1.2.3.4") + to("ipv6", "2001:db8::1") + to("ipv6", "::ffff:1.2.3.4") + to("unix", "/dev/socket/logdw") + to("unix", "") + event(1, "\"kind\":\"connect\",\"family\":\"16\""))
        val log = WatchLog().apply { read(file, 0) }
        assertEquals(setOf("1.2.3.4:443", "[2001:db8::1]:443"), log.rows(WatchLog.Group.NETWORK, "").map { it.text }.toSet())
        assertEquals(2, log.rows(WatchLog.Group.NETWORK, "1.2.3").single().count)
        assertEquals("/dev/socket/logdw", log.rows(WatchLog.Group.SERVICES, "").single().text)
    }

    @Test
    fun `the name of a TLS connection goes to the network`() {
        val file = folder.newFile()
        fun hello(ns: Int, host: String) = event(ns, "\"kind\":\"tls_sni\",\"host\":\"$host\"")
        // With private DNS only the resolver is seen, and not what is asked.
        file.writeText(
            "{\"kind\":\"ready\",\"kernel\":\"6.6\",\"can_see\":{\"tls_sni\":{\"seen\":true},\"tls_sni_write\":{\"seen\":true},\"binder\":{\"seen\":false}}}\n" +
                event(1, "\"kind\":\"connect\",\"family\":\"ipv4\",\"address\":\"1.1.1.1\",\"port\":853") + hello(2, "api.example.com") + hello(3, "api.example.com") + hello(4, "cdn.example.com")
        )
        val log = WatchLog().apply { read(file, 0) }
        assertEquals(listOf("cdn.example.com 1", "api.example.com 2", "1.1.1.1:853 1"), log.rows(WatchLog.Group.NETWORK, "").map { "${it.text} ${it.count}" })
        assertEquals("tls_sni", log.rows(null, "API.example").single().kind)
        assertEquals(listOf("binder"), log.notSeen)
    }

    @Test
    fun `a new recording starts again and an error is told`() {
        val file = folder.newFile()
        val log = WatchLog()
        file.writeText(open(1, "/a") + open(2, "/b"))
        log.read(file, 0)
        file.writeText("{\"error\":\"needs root\"}\n")
        assertTrue(log.read(file, 0))
        assertEquals("needs root", log.error)
        assertEquals(0, log.rows(null, "").size)
        assertNull(log.ended)
    }

    @Test
    fun `it does not grow without end`() {
        val file = folder.newFile()
        file.bufferedWriter().use { w -> for (i in 0..WatchLog.MAX_ROWS) w.write(open(i, "/$i")) }
        val log = WatchLog()
        while (log.read(file, 0, 100_000)) Unit
        assertEquals(WatchLog.MAX_ROWS, log.rows(null, "").size)
        assertTrue(log.isFull)
    }
}
