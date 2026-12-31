/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FirewallEventLogTest {
    private val brave = 10180
    private val game = 10147
    private val now = 1_700_000_000_000

    private fun event(time: Long, uid: Int = game, isBlocked: Boolean = true, remote: String = "1.1.1.1:443", host: String = "") =
        FirewallEvent(time, uid, isBlocked, "tcp", remote, "wlan0", host)

    private fun socket(uid: Int, remote: String, proto: String = "tcp", state: String = "ESTABLISHED") =
        LiveSocket(proto, state, uid, "192.168.1.5:40000", remote, 0)

    // region The kernel

    private fun kernel(boot: String, vararg events: String) =
        JSONObject("""{"ok":true,"boot":"$boot","events":[${events.joinToString(",")}]}""")

    private fun blocked(at: Long, time: Long, remote: String) =
        """{"time":$time,"at":$at,"uid":$game,"action":"blocked","proto":"tcp","remote":"$remote","iface":"wlan0"}"""

    @Test
    fun readsWhatTheKernelBlocked() {
        val log = FirewallEventLog()
        val answer = kernel("a", blocked(5, now, "142.250.98.188:443"), blocked(6, now + 5000, "[2606:4700:4700::1111]:443"))
        assertEquals(2, log.addKernel(answer))
        val (second, first) = log.events()
        assertEquals(FirewallEvent(now, game, true, "tcp", "142.250.98.188:443", "wlan0"), first)
        assertEquals("142.250.98.188", first.address)
        assertEquals(443, first.port)
        assertEquals("2606:4700:4700::1111", second.address)
        assertEquals("[2606:4700:4700::1111]:443", second.destination)
    }

    @Test
    fun theSameLineOfTheKernelCountsOnlyOnce() {
        val log = FirewallEventLog()
        assertEquals(1, log.addKernel(kernel("a", blocked(5, now, "1.1.1.1:443"))))
        // The hour that the kernel says moves a little each time that the phone sleeps.
        assertEquals(1, log.addKernel(kernel("a", blocked(5, now + 60_000, "1.1.1.1:443"), blocked(9, now + 90_000, "1.1.1.1:443"))))
        // Also after closing the app.
        val back = FirewallEventLog.fromJson(log.toJson())
        assertEquals(0, back.addKernel(kernel("a", blocked(5, now + 70_000, "1.1.1.1:443"), blocked(9, now + 99_000, "1.1.1.1:443"))))
        // After a restart of the phone its clock starts again.
        assertEquals(1, back.addKernel(kernel("b", blocked(2, now + 200_000, "1.1.1.1:443"))))
        assertEquals(3, back.events().size)
    }

    @Test
    fun anAnswerThatIsNotWholeIsNotACrash() {
        val log = FirewallEventLog()
        assertEquals(0, log.addKernel(JSONObject("""{"ok":false,"error":"no root"}""")))
        assertEquals(0, log.addKernel(JSONObject("""{"ok":true}""")))
        assertEquals(
            0,
            log.addKernel(kernel("a", "7", "{}", blocked(1, now, "evil.example:443"), blocked(2, 0, "1.1.1.1:443")))
        )
        assertTrue(log.events().isEmpty())
    }

    // endregion

    // region The list

    @Test
    fun keepsOnlyTheLastOnes() {
        val log = FirewallEventLog()
        for (i in 0 until 1500) assertTrue(log.add(event(now + i, remote = "1.1.1.1:${i + 1}")))
        val events = log.events()
        assertEquals(1000, FirewallEventLog.CAPACITY)
        assertEquals(FirewallEventLog.CAPACITY, events.size)
        assertEquals(1500, events.first().port)
        assertEquals(501, events.last().port)
        // Older than all of them: there is no place for it.
        assertFalse(log.add(event(now - 1, remote = "1.1.1.1:9999")))
        assertEquals(FirewallEventLog.CAPACITY, log.events().size)
    }

    @Test
    fun anAppThatInsistsIsOneEvent() {
        val log = FirewallEventLog()
        assertTrue(log.add(event(now)))
        assertFalse(log.add(event(now + 1999)))
        assertTrue(log.add(event(now + 2000)))
        // Another app, another place, another name or another end are something else.
        assertTrue(log.add(event(now, uid = brave)))
        assertTrue(log.add(event(now, remote = "1.1.1.1:80")))
        assertTrue(log.add(event(now, host = "example.com")))
        assertTrue(log.add(event(now, isBlocked = false)))
        assertEquals(6, log.events().size)
    }

    @Test
    fun theyAreInOrderWhoeverTellsThem() {
        val log = FirewallEventLog(capacity = 3)
        for (i in listOf(3, 1, 4, 2)) log.add(event(now + i * 10_000L))
        assertEquals(listOf(4L, 3L, 2L), log.events().map { (it.time - now) / 10_000 })
    }

    @Test
    fun choosesTheBlockedTheAllowedOrThoseOfOneApp() {
        val log = FirewallEventLog()
        log.add(event(now, brave, false))
        log.add(event(now + 1, game, true))
        log.add(event(now + 2, brave, true))
        assertEquals(3, log.events().size)
        assertEquals(listOf(brave, game), log.events(FirewallEventFilter.BLOCKED).map { it.uid })
        assertEquals(listOf(now), log.events(FirewallEventFilter.ALLOWED).map { it.time })
        assertEquals(listOf(true, false), log.events(uid = brave).map { it.isBlocked })
        assertTrue(log.events(FirewallEventFilter.ALLOWED, game).isEmpty())
    }

    @Test
    fun aNewConnectionIsAnAllowedEvent() {
        val log = FirewallEventLog()
        val first = listOf(
            socket(brave, "1.1.1.1:443"), socket(brave, "[::ffff:8.8.8.8]:443", "tcp6"),
            // None of these is a conversation with another computer.
            socket(brave, "9.9.9.9:443", state = "SYN_SENT"), socket(brave, "127.0.0.1:80"), socket(brave, "0.0.0.0:0", state = "LISTEN")
        )
        assertEquals(2, log.addOpen(first, now))
        assertEquals(setOf("1.1.1.1:443", "8.8.8.8:443"), log.events(FirewallEventFilter.ALLOWED).map { it.remote }.toSet())
        assertEquals(setOf("tcp"), log.events().map { it.proto }.toSet())
        // It goes on open.
        assertEquals(0, log.addOpen(first, now + 60_000))
        // It was closed and opened again.
        assertEquals(0, log.addOpen(emptyList(), now + 70_000))
        assertEquals(2, log.addOpen(first, now + 80_000))
        // The app was closed meanwhile: the same ones are not news.
        assertEquals(0, FirewallEventLog.fromJson(log.toJson()).addOpen(first, now + 90_000))
    }

    @Test
    fun talkingOverUdpIsAnAllowedEventToo() {
        val log = FirewallEventLog()
        val sockets = listOf(
            socket(brave, "142.250.98.188:443", "udp"), socket(brave, "[2606:4700:4700::1111]:443", "udp6", "UNCONNECTED"),
            // These wait for anybody, or are inside the phone.
            socket(brave, "0.0.0.0:0", "udp", "UNCONNECTED"), socket(brave, "[::]:0", "udp6", "UNCONNECTED"),
            socket(brave, "127.0.0.1:53", "udp"), socket(brave, "[::1]:53", "udp6")
        )
        assertEquals(2, log.addOpen(sockets, now))
        assertEquals(setOf("142.250.98.188:443", "[2606:4700:4700::1111]:443"), log.events().map { it.remote }.toSet())
        assertTrue(log.events().all { it.proto == "udp" && !it.isBlocked })
        assertEquals(0, log.addOpen(sockets, now + 60_000))
    }

    @Test
    fun knowsWhichProgramItWas() {
        val log = FirewallEventLog()
        val exe = "/data/data/com.termux/files/usr/bin/cloudflared"
        log.addOpen(listOf(socket(game, "1.1.1.1:7844", "udp").copy(proc = "cloudflared", exe = exe)), now)
        val event = log.events().single()
        assertEquals(listOf("cloudflared", exe, "ESTABLISHED"), listOf(event.proc, event.exe, event.state))
        log.addKernel(
            kernel(
                "a", """{"time":${now + 9000},"at":5,"uid":$game,"action":"allowed","proto":"tcp","remote":"1.0.0.1:443","proc":"curl",
                    "exe":"/system/bin/curl","bytes":5000000000,"state":"SYN_SENT"}"""
            )
        )
        assertEquals(
            FirewallEvent(now + 9000, game, false, "tcp", "1.0.0.1:443", proc = "curl", exe = "/system/bin/curl", bytes = 5_000_000_000, state = "SYN_SENT"),
            log.events().first()
        )
        assertEquals(log.events(), FirewallEventLog.fromJson(JSONObject(log.toJson().toString())).events())
    }

    @Test
    fun theyComeBackTheSame() {
        val log = FirewallEventLog()
        log.add(event(now, brave, false, "[2606:4700:4700::1111]:443"))
        log.add(event(now + 1, FirewallEvent.NO_UID, true, "10.111.222.2:53", "example.com"))
        val json = log.toJson().toString()
        assertEquals(log.events(), FirewallEventLog.fromJson(JSONObject(json)).events())
        assertTrue(FirewallEventLog.fromJson(JSONObject("""{"events":[{"time":1},3,null]}""")).events().isEmpty())
    }

    // endregion

    // region The packets of the VPN

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun ports(source: Int, destination: Int) = bytes(source shr 8, source, destination shr 8, destination)

    private fun ipv4(protocol: Int, destination: ByteArray, body: ByteArray, options: Int = 0, fragment: Int = 0): ByteArray {
        val header = ByteArray(20 + options)
        header[0] = (0x40 or header.size / 4).toByte()
        header[6] = (fragment shr 8).toByte()
        header[7] = fragment.toByte()
        header[9] = protocol.toByte()
        bytes(10, 111, 222, 1).copyInto(header, 12)
        destination.copyInto(header, 16)
        return header + body
    }

    private fun ipv6(next: Int, destination: String, body: ByteArray): ByteArray {
        val header = ByteArray(40)
        header[0] = 0x60
        header[6] = next.toByte()
        IpCountryLookup.parse("fd00:6f6d:6677::1")!!.copyInto(header, 8)
        IpCountryLookup.parse(destination)!!.copyInto(header, 24)
        return header + body
    }

    private fun question(name: String, flags: Int = 0x01): ByteArray =
        ports(5000, 53) + ByteArray(4) + bytes(0x12, 0x34, flags, 0, 0, 1, 0, 0, 0, 0, 0, 0) +
            name.split('.').fold(ByteArray(0)) { all, label -> all + label.length.toByte() + label.toByteArray() } + bytes(0, 0, 1, 0, 1)

    private fun parse(packet: ByteArray) = TunPacket.parse(packet, packet.size)

    @Test
    fun readsToWhomAPacketOfIpv4Goes() {
        val google = bytes(142, 250, 98, 188)
        val tcp = parse(ipv4(6, google, ports(40000, 443) + ByteArray(16)))!!
        assertEquals("tcp", tcp.proto)
        assertEquals("142.250.98.188:443", tcp.remote)
        assertEquals(40000, tcp.sourcePort)
        assertEquals("10.111.222.1", NetworkStatsAggregator.addressText(tcp.source))
        assertTrue(tcp.hasOneDestination)
        assertEquals("142.250.98.188:443", parse(ipv4(17, google, ports(1, 443) + ByteArray(4), options = 8))!!.remote)
        val ping = parse(ipv4(1, google, bytes(8, 0, 0, 0)))!!
        assertEquals("icmp" to "142.250.98.188:0", ping.proto to ping.remote)
        // The rest of a packet in pieces does not say the port again.
        assertEquals(0, parse(ipv4(17, google, ports(40000, 443), fragment = 0x2010))!!.destinationPort)
        assertFalse(parse(ipv4(17, bytes(224, 0, 0, 251), ports(5353, 5353)))!!.hasOneDestination)
    }

    @Test
    fun readsToWhomAPacketOfIpv6Goes() {
        val cloudflare = "2606:4700:4700::1111"
        val tcp = parse(ipv6(6, cloudflare, ports(40000, 443) + ByteArray(16)))!!
        assertEquals("tcp" to "[$cloudflare]:443", tcp.proto to tcp.remote)
        assertEquals("fd00:6f6d:6677::1", NetworkStatsAggregator.addressText(tcp.source))
        // One header of 8 bytes, another of 16, and then what matters.
        val extensions = bytes(60, 0, 0, 0, 0, 0, 0, 0) + bytes(17, 1) + ByteArray(14)
        assertEquals("udp" to 443, parse(ipv6(0, cloudflare, extensions + ports(1, 443) + ByteArray(4)))!!.let { it.proto to it.destinationPort })
        val firstPiece = bytes(17, 0, 0, 1, 0, 0, 0, 9) + ports(1, 443)
        val secondPiece = bytes(17, 0, 0, 9, 0, 0, 0, 9) + ports(1, 443)
        assertEquals(443, parse(ipv6(44, cloudflare, firstPiece))!!.destinationPort)
        assertEquals(0, parse(ipv6(44, cloudflare, secondPiece))!!.destinationPort)
        val news = parse(ipv6(58, "ff02::2", bytes(133, 0, 0, 0)))!!
        assertEquals("icmp", news.proto)
        assertFalse(news.hasOneDestination)
    }

    @Test
    fun knowsTheNameThatAnAppLooksFor() {
        val dns = bytes(10, 111, 222, 2)
        assertEquals("www.example.com", parse(ipv4(17, dns, question("www.Example.com")))!!.host)
        assertEquals("example.com", parse(ipv6(17, "fd00::2", question("example.com")))!!.host)
        // An answer, a name with strange letters, and one that is cut.
        assertEquals("", parse(ipv4(17, dns, question("example.com", flags = 0x81)))!!.host)
        assertEquals("", parse(ipv4(17, dns, question("exa mple.com")))!!.host)
        val whole = ipv4(17, dns, question("example.com"))
        for (length in 28 until whole.size - 5) assertEquals("", TunPacket.parse(whole, length)!!.host)
    }

    /** With [options], in bytes, in the header. */
    private fun tcp(port: Int, data: ByteArray, options: Int = 0): ByteArray =
        ports(40000, port) + ByteArray(8) + bytes((20 + options) / 4 shl 4, 0x18) + ByteArray(6 + options) + data

    private fun sized(data: ByteArray) = bytes(data.size shr 8, data.size) + data

    private fun clientHello(name: String?): ByteArray {
        val server = if (name == null) ByteArray(0) else bytes(0, 0) + sized(sized(bytes(0) + sized(name.toByteArray())))
        // Another extension goes first.
        val extensions = bytes(0, 0x17, 0, 2, 9, 9) + server
        val body = bytes(3, 3) + ByteArray(32) + bytes(4, 1, 2, 3, 4) + sized(bytes(0x13, 1, 0x13, 2)) + bytes(1, 0) + sized(extensions)
        return bytes(0x16, 3, 1) + sized(bytes(1, 0) + sized(body))
    }

    @Test
    fun knowsTheNameThatGoesInTls() {
        val google = bytes(142, 250, 98, 188)
        assertEquals("www.example.com", parse(ipv4(6, google, tcp(443, clientHello("www.Example.com"))))!!.host)
        assertEquals("example.com", parse(ipv6(6, "2606:4700:4700::1111", tcp(8443, clientHello("example.com"), options = 12)))!!.host)
        assertEquals("", parse(ipv4(6, google, tcp(443, clientHello(null))))!!.host)
        assertEquals("", parse(ipv4(6, google, tcp(443, clientHello("exa mple.com"))))!!.host)
        // Over UDP it is something else.
        assertEquals("", parse(ipv4(17, google, ports(1, 443) + ByteArray(4) + clientHello("example.com")))!!.host)
        val whole = ipv4(6, google, tcp(443, clientHello("example.com")))
        for (length in 20 until whole.size) assertEquals("", TunPacket.parse(whole, length)!!.host)
    }

    @Test
    fun knowsTheAddressThatGoesInHttp() {
        fun host(request: String, port: Int = 80) = parse(ipv4(6, bytes(1, 1, 1, 1), tcp(port, request.toByteArray())))!!.host
        assertEquals("example.com/api/v1", host("GET /api/v1 HTTP/1.1\r\nAccept: */*\r\nHost: Example.com\r\n\r\n"))
        assertEquals("example.com/a", host("POST /a HTTP/1.1\r\nhost:example.com:8080\r\n\r\nbody", 8080))
        assertEquals("example.com", host("GET / HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        assertEquals("example.com/a", host("GET http://example.com/a HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        assertEquals("example.com", host("CONNECT example.com:443 HTTP/1.1\r\nHost: example.com:443\r\n\r\n"))
        // The query too, with or without a path, and the port apart.
        assertEquals("126.1.1.1/rule?=test737373", host("GET /rule?=test737373 HTTP/1.1\r\nHost: 126.1.1.1:8080\r\n\r\n", 8080))
        assertEquals("http://126.1.1.1:8080/rule?=test737373", IpHostResolver.formatEndpoint("126.1.1.1/rule?=test737373", "126.1.1.1", 8080, "tcp"))
        assertEquals("example.com/api?a=1", host("GET http://example.com/api?a=1 HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        assertEquals("example.com/?a=/b", host("GET http://example.com?a=/b HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        assertEquals("example.com/?a=1", host("GET /?a=1#b HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        // Not more than 512 letters, and only if all of them can be shown.
        assertEquals("example.com".length + 512, host("GET /a?b=${"c".repeat(600)} HTTP/1.1\r\nHost: example.com\r\n\r\n").length)
        assertEquals("example.com", host("GET /a?b=\u0001 HTTP/1.1\r\nHost: example.com\r\n\r\n"))
        // Without a name, with it in the body, cut in the middle of it, and something else.
        assertEquals("", host("GET /a HTTP/1.1\r\nAccept: */*\r\n\r\n"))
        assertEquals("", host("GET /a HTTP/1.1\r\n\r\nHost: example.com\r\n"))
        assertEquals("", host("GET /a HTTP/1.1\r\nHost: exam"))
        assertEquals("", host("GET /a HTTP/1.1"))
        assertEquals("", host("SSH-2.0-OpenSSH_9.6\r\n"))
    }

    @Test
    fun learnsTheNamesOfTheAddresses() {
        val log = FirewallEventLog()
        log.add(event(now, remote = "1.1.1.1:443", host = "old.example.com"))
        log.add(event(now + 1, remote = "1.1.1.1:80", host = "example.com/api/v1?next=http://other.com/"))
        log.add(event(now + 2, remote = "[2606:4700:4700::1111]:443", host = "six.example.com"))
        log.add(event(now + 3, remote = "9.9.9.9:443"))
        // It is what was asked to that server, and not its name.
        log.add(event(now + 4, remote = "8.8.8.8:53", host = "other.example.com"))
        assertEquals(mapOf("1.1.1.1" to "example.com", "2606:4700:4700::1111" to "six.example.com"), log.hosts())
    }

    @Test
    fun whatIsNotAPacketIsNotACrash() {
        assertNull(TunPacket.parse(ByteArray(0), 0))
        assertNull(TunPacket.parse(ByteArray(4), 5))
        assertNull(parse(ByteArray(60)))
        assertNull(parse(bytes(0x45, 0, 0)))
        assertNull(parse(bytes(0x41) + ByteArray(40)))
        assertNull(parse(bytes(0x60) + ByteArray(38)))
        val random = java.util.Random(7)
        repeat(20_000) {
            val packet = ByteArray(random.nextInt(120) + 1).also { random.nextBytes(it) }
            packet[0] = (if (it % 2 == 0) 0x45 else 0x60).toByte()
            if (it % 5 == 0 && packet.size > 9) packet[if (it % 2 == 0) 9 else 6] = 17
            parse(packet)?.apply { "$proto $remote $host $hasOneDestination" }
        }
        // Any length may be a lie.
        val hello = ipv4(6, bytes(1, 1, 1, 1), tcp(443, clientHello("example.com")))
        repeat(20_000) {
            val packet = hello.copyOf()
            repeat(3) { packet[20 + random.nextInt(packet.size - 20)] = random.nextInt().toByte() }
            parse(packet)
        }
    }

    @Test
    fun theVpnDoesNotLookAtEverything() {
        val attempts = BlockedAttempts()
        fun packet(port: Int) = parse(ipv4(6, bytes(1, 1, 1, 1), ports(40000, port)))!!
        assertTrue(attempts.isNew(packet(443), now))
        assertFalse(attempts.isNew(packet(443), now + 1000))
        assertTrue(attempts.isNew(packet(80), now + 1000))
        assertTrue(attempts.isNew(packet(443), now + 2000))

        assertEquals(BlockedAttempts.MAX_PER_SECOND, (1..1000).count { attempts.mayLook(now) })
        assertTrue(attempts.mayLook(now + 1000))
    }

    // endregion
}
