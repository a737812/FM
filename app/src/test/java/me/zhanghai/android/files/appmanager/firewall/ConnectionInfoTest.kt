/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConnectionInfoTest {
    private fun info(remote: String, proto: String = "tcp", host: String = "") =
        ConnectionInfo(10147, proto, remote, ConnectionStatus.ACTIVE, host = host)

    private fun socket(remote: String, state: String = "ESTABLISHED", proto: String = "tcp", local: Int = 40000) =
        LiveSocket(proto, state, 10147, "192.168.1.2:$local", remote, 1)

    private fun event(time: Long, remote: String, isBlocked: Boolean = false, host: String = "", proto: String = "tcp") =
        FirewallEvent(time, 10147, isBlocked, proto, remote, host = host)

    @Test
    fun saysWhatItTalks() {
        assertEquals("HTTPS, 443", info("1.2.3.4:443").service)
        assertEquals("QUIC, 443", info("1.2.3.4:443", "udp").service)
        assertEquals("TLS, 5228", info("1.2.3.4:5228").service)
        assertEquals("DNS, 53", info("1.2.3.4:53", "udp").service)
        assertEquals("HTTP, 80", info("1.2.3.4:80").service)
        assertEquals("HTTP, 9000", info("1.2.3.4:9000", host = "a.com/b").service)
        assertEquals("TCP, 40312", info("1.2.3.4:40312").service)
        assertEquals("ICMP", info("1.2.3.4:0", "icmp").service)
    }

    @Test
    fun saysWhoItTalksWithWithoutClutter() {
        val http = info("126.1.1.1:8080", host = "126.1.1.1/rule?=test737373")
        assertEquals("http://126.1.1.1:8080/rule?=test737373", http.target(null))
        assertEquals("play.googleapis.com", info("1.2.3.4:443", "udp", "play.googleapis.com").target(null))
        assertEquals("one.one.one.one", info("1.1.1.1:443").target("one.one.one.one"))
        assertEquals("1.1.1.1:443", info("1.1.1.1:443").target(null))
        assertEquals("[2606:4700::1]:443", info("[2606:4700::1]:443").target(null))
        assertEquals("2606:4700::1", info("[2606:4700::1]:0", "icmp").target(null))
        assertEquals("https://a.com", info("1.2.3.4:443", host = "a.com").url(null))
        assertEquals("http://a.com/b", info("1.2.3.4:80", host = "a.com/b").url(null))
        assertEquals("a.com:5228", info("1.2.3.4:5228", host = "a.com").url(null))
        // It is what was asked, and not the server.
        assertEquals("a.com", info("8.8.8.8:53", "udp", "a.com").url("dns.google"))
    }

    @Test
    fun onlyTheNewestEventOfAnOpenConnectionIsActive() {
        val events = listOf(
            event(30, "1.1.1.1:443", isBlocked = true), event(20, "1.1.1.1:443", host = "a.com"), event(10, "1.1.1.1:443"),
            event(5, "2.2.2.2:80")
        )
        val sockets = listOf(socket("[::ffff:1.1.1.1]:443", proto = "tcp6"), socket("2.2.2.2:80", "TIME_WAIT"), socket("3.3.3.3:443"))
        val all = ConnectionInfo.all(events, sockets)
        assertEquals(listOf("3.3.3.3:443", "1.1.1.1:443", "1.1.1.1:443", "1.1.1.1:443", "2.2.2.2:80"), all.map { it.endpoint })
        assertEquals(
            listOf(
                ConnectionStatus.ACTIVE, ConnectionStatus.BLOCKED, ConnectionStatus.ACTIVE, ConnectionStatus.CLOSED, ConnectionStatus.CLOSED
            ),
            all.map { it.status }
        )
        assertEquals(listOf(40000, 0, 40000, 0, 0), all.map { it.localPort })
        // Without root nobody knows whether they are still open.
        assertEquals(
            listOf(ConnectionStatus.BLOCKED, ConnectionStatus.ALLOWED), ConnectionInfo.all(events, null).map { it.status }.distinct()
        )
    }

    @Test
    fun aSocketKnowsWhatItsNewestEventSaid() {
        val events = listOf(event(20, "1.1.1.1:443", host = "new.com"), event(10, "1.1.1.1:443", host = "old.com"))
        val sockets = listOf(socket("1.1.1.1:443", local = 1), socket("1.1.1.1:443", "CLOSE_WAIT", local = 2), socket("9.9.9.9:443"))
        val infos = ConnectionInfo.ofSockets(sockets, events)
        assertEquals(listOf("new.com", "new.com", ""), infos.map { it.host })
        assertEquals(listOf(20L, 20L, 0L), infos.map { it.time })
        assertEquals(listOf(ConnectionStatus.ACTIVE, ConnectionStatus.CLOSED, ConnectionStatus.ACTIVE), infos.map { it.status })
    }

    @Test
    fun filtersAndSearches() {
        val web = info("1.2.3.4:443", host = "play.googleapis.com")
        val dns = info("8.8.8.8:53", "udp", "a.com").copy(uid = 1051)
        val elf = info("5.6.7.8:7844").copy(proc = "cloudflared", exe = "/data/local/tmp/cloudflared")
        fun accepted(filter: ConnectionFilter) = listOf(web, dns, elf).filter { filter.accepts(it) }
        assertEquals(listOf(web), accepted(ConnectionFilter.WEB))
        assertEquals(listOf(dns), accepted(ConnectionFilter.DNS))
        assertEquals(listOf(dns, elf), accepted(ConnectionFilter.ELF))
        assertEquals(3, accepted(ConnectionFilter.ALLOWED).size)
        assertEquals(0, accepted(ConnectionFilter.BLOCKED).size)

        assertTrue(web.matches("", "Play Store"))
        assertTrue(web.matches("GOOGLEAPIS 443", "Play Store"))
        assertTrue(web.matches("store", "Play Store", "com.android.vending", null))
        assertTrue(web.matches("1.2.3"))
        assertTrue(elf.matches("cloudflared"))
        assertFalse(web.matches("cloudflared", "Play Store"))
    }
}
