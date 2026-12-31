/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkStatsAggregatorTest {
    private val hour = TrafficHistory.HOUR_MS
    private val day = TrafficHistory.DAY_MS
    private val week = TrafficHistory.WEEK_MS

    private fun socket(uid: Int, remote: String, proto: String = "tcp", state: String = "ESTABLISHED", local: String = "192.168.1.5:40000") =
        LiveSocket(proto, state, uid, local, remote, 0)

    @Test
    fun readsTheAnswerOfTheEngine() {
        val answer = """
            WARNING: linker: something
            {"ok":true,"backend":"netlink","kmod_present":true,"sockets":[{"proto":"tcp","state":"ESTABLISHED","uid":10147,"local":"192.168.1.5:40312","remote":"142.250.1.1:443","inode":7788},{"proto":"udp6","state":"ESTABLISHED","uid":10180,"local":"[2001:db8::5]:5000","remote":"[2606:4700:4700::1111]:443","inode":9}]}
        """.trimIndent()
        val sockets = NetworkStatsAggregator.parseSockets(answer)!!
        assertEquals(LiveSocket("tcp", "ESTABLISHED", 10147, "192.168.1.5:40312", "142.250.1.1:443", 7788), sockets[0])
        assertEquals(40312, sockets[0].localPort)
        assertEquals("2606:4700:4700::1111", sockets[1].remoteAddress)
        assertEquals("[2606:4700:4700::1111]:443", sockets[1].destination)
        assertNull(NetworkStatsAggregator.parseSockets("""{"ok":false,"error":"no root"}"""))
        assertNull(NetworkStatsAggregator.parseSockets("sh: libomfw.so: not found"))
        assertNull(NetworkStatsAggregator.parseSockets(""))
    }

    @Test
    fun readsWhichProgramHasASocket() {
        val answer = """{"ok":true,"sockets":[{"proto":"tcp","state":"ESTABLISHED","uid":10147,"local":"192.168.1.5:40312",
            "remote":"1.1.1.1:7844","inode":1,"proc":"cloudflared","exe":"/data/local/tmp/cloudflared"}]}""".replace("\n", "")
        val socket = NetworkStatsAggregator.parseSockets(answer)!!.single()
        assertEquals("cloudflared" to "/data/local/tmp/cloudflared", socket.proc to socket.exe)
    }

    @Test
    fun whoTalksOverUdpIsActive() {
        assertTrue(socket(1, "142.250.1.1:443", "udp").isActive)
        assertTrue(socket(1, "[2606:4700:4700::1111]:443", "udp6", "UNCONNECTED").isActive)
        for (remote in listOf("0.0.0.0:0", "0.0.0.0:443", "[::]:443", "[::1]:443", "127.0.0.1:443", "[::ffff:127.0.0.1]:443", "1.1.1.1:0")) {
            assertFalse(remote, socket(1, remote, "udp").isActive)
        }
    }

    @Test
    fun namesTheProgramsThatAreNotApps() {
        fun label(proc: String, exe: String) = NetworkStatsAggregator.elfLabel(proc, exe)
        assertEquals("cloudflared (ELF)", label("cloudflared", "/data/data/com.termux/files/usr/bin/cloudflared"))
        assertEquals("cloudflared (ELF)", label("", "/data/local/tmp/cloudflared (deleted)"))
        assertEquals("cloudflared (ELF)", label("/data/local/tmp/cloudflared tunnel run", ""))
        assertEquals("node (ELF)", label("node", "/apex/com.android.runtime/bin/linker64"))
        // All the apps of Android are the same program.
        assertNull(label("com.brave.browser", "/system/bin/app_process64"))
        assertNull(label("m.brave.browser", ""))
        assertNull(label("", ""))
    }

    @Test
    fun readsTheTablesOfTheKernel() {
        val tcp = """
              sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
               0: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000 10147        0 111 1 0 100 0 0 10 0
               1: 0501A8C0:9D78 0101018E:01BB 01 00000000:00000000 00:00000000 00000000 10180        0 222 1 0 20 4 24 10 -1
        """.trimIndent()
        val sockets = NetworkStatsAggregator.parseProc("tcp", tcp)
        assertEquals(LiveSocket("tcp", "LISTEN", 10147, "127.0.0.1:8080", "0.0.0.0:0", 111), sockets[0])
        assertEquals(LiveSocket("tcp", "ESTABLISHED", 10180, "192.168.1.5:40312", "142.1.1.1:443", 222), sockets[1])
        assertFalse(sockets[0].isActive)
        assertTrue(sockets[1].isActive)

        val tcp6 = """
            0: 0000000000000000FFFF00000501A8C0:9D78 0000000000000000FFFF00000101018E:01BB 01 0:0 0:0 0 10180 0 5
            1: B80D01200000000000000000 01000000:1F90 00:00 01 0:0 0:0 0 10180 0 6
            2: B80D0120000000000000000001000000:1F90 00470626000000470000000011110000:01BB 01 0:0 0:0 0 10147 0 7
        """.trimIndent()
        val sockets6 = NetworkStatsAggregator.parseProc("tcp6", tcp6)
        assertEquals("[::ffff:142.1.1.1]:443", sockets6[0].remote)
        assertEquals("142.1.1.1:443", sockets6[0].destination)
        assertEquals("[2001:db8::1]:8080", sockets6[1].local)
        assertEquals("[2606:4700:4700::1111]:443", sockets6[1].remote)
        assertEquals(2, sockets6.size)
    }

    @Test
    fun theTablesComeTogetherInOneAnswer() {
        val lines = listOf(
            "#tcp", "header", "0: 0501A8C0:9D78 0101018E:01BB 01 0:0 0:0 0 10180 0 5",
            "#tcp6", "#udp", "1: 0501A8C0:9D78 0101018E:01BB 07 0:0 0:0 0 10147 0 6", "#udp6"
        )
        assertEquals(
            listOf("tcp" to "ESTABLISHED", "udp" to "UNCONN"), FirewallScripts.parseSockets(lines).map { it.proto to it.state }
        )
    }

    @Test
    fun groupsTheConnectionsOfEachApp() {
        val sockets = listOf(
            socket(10147, "1.1.1.1:443"), socket(10180, "2.2.2.2:443"), socket(10180, "1.1.1.1:443"), socket(10180, "3.3.3.3:80"),
            // Neither one that waits, nor one without anybody at the other end, nor one inside the phone.
            socket(10147, "0.0.0.0:0", state = "LISTEN"), socket(10147, "*:0", "udp", "UNCONN"),
            socket(10147, "127.0.0.1:5037"), socket(10147, "[::1]:5037", "tcp6")
        )
        val groups = NetworkStatsAggregator.connections(sockets)
        assertEquals(listOf(10180 to 3, 10147 to 1), groups.map { it.uid to it.sockets.size })
        assertEquals(listOf("1.1.1.1:443", "2.2.2.2:443", "3.3.3.3:80"), groups[0].sockets.map { it.destination })
    }

    @Test
    fun ranksTheDestinations() {
        val sockets = listOf(
            socket(10180, "2.2.2.2:443"), socket(10180, "1.1.1.1:443"), socket(10147, "1.1.1.1:443"),
            // The same computer through an IPv6 socket.
            socket(10150, "[::ffff:1.1.1.1]:443", "tcp6"), socket(10180, "1.1.1.1:80"), socket(10147, "2.2.2.2:443")
        )
        val top = NetworkStatsAggregator.topDestinations(sockets, 2)
        assertEquals(listOf("1.1.1.1:443", "2.2.2.2:443"), top.map { it.address })
        assertEquals(listOf(3, 2), top.map { it.count })
        assertEquals(listOf(10147, 10150, 10180), top[0].uids)
    }

    @Test
    fun ranksTheCountries() {
        val countries = mapOf("1.1.1.1" to "AU", "8.8.8.8" to "US", "8.8.4.4" to "US", "192.168.1.1" to IpCountryLookup.LAN)
        val sockets = listOf(
            socket(1, "8.8.8.8:443"), socket(2, "8.8.8.8:443"), socket(2, "8.8.4.4:443"), socket(1, "1.1.1.1:443"),
            socket(1, "9.9.9.9:443"), socket(2, "9.9.9.9:80"), socket(1, "192.168.1.1:53"), socket(1, "0.0.0.0:0", state = "LISTEN")
        )
        val top = NetworkStatsAggregator.topCountries(sockets, 10) { countries[it] }
        // The ones that are not known go last, however many they are.
        assertEquals(listOf("US", "AU", null), top.map { it.code })
        assertEquals(listOf(3, 1, 2), top.map { it.count })
        assertEquals(listOf(2, 1, 2), top.map { it.destinations })
        assertEquals(listOf("US"), NetworkStatsAggregator.topCountries(sockets, 1) { countries[it] }.map { it.code })
    }

    @Test
    fun namesThePortsAndTheApps() {
        assertEquals("HTTPS", NetworkStatsAggregator.service(443, "tcp6"))
        assertEquals("HTTPS (QUIC)", NetworkStatsAggregator.service(443, "udp"))
        assertEquals("DNS", NetworkStatsAggregator.service(53, "udp"))
        assertEquals("Google FCM", NetworkStatsAggregator.service(5228, "tcp"))
        assertNull(NetworkStatsAggregator.service(40312, "tcp"))
        assertEquals("u0_a147", NetworkStatsAggregator.uidName(10147))
        assertEquals("u10_a73", NetworkStatsAggregator.uidName(1010073))
        assertEquals("u0_i5", NetworkStatsAggregator.uidName(90005))
        assertEquals("1000", NetworkStatsAggregator.uidName(1000))
        assertEquals("0", NetworkStatsAggregator.uidName(0))
    }

    @Test
    fun ranksTheTraffic() {
        val traffic = mapOf(1 to Traffic(10, 5), 2 to Traffic(0, 0), 3 to Traffic(1, 100), 4 to Traffic(15, 0))
        assertEquals(listOf(3, 1, 4), NetworkStatsAggregator.topTraffic(traffic, 10).map { it.first })
        assertEquals(listOf(3), NetworkStatsAggregator.topTraffic(traffic, 1).map { it.first })
    }

    @Test
    fun eachWindowCountsOnlyWhatIsInIt() {
        val now = 100 * day
        val history = TrafficHistory()
        history.add(now - 8 * day, mapOf(1 to Traffic(100, 10)))
        history.add(now - 6 * day, mapOf(1 to Traffic(1100, 110)))
        history.add(now - 25 * hour, mapOf(1 to Traffic(2100, 210), 2 to Traffic(5, 5)))
        history.add(now - 2 * hour, mapOf(1 to Traffic(2600, 260), 2 to Traffic(5, 5)))
        history.add(now, mapOf(1 to Traffic(2700, 270), 2 to Traffic(25, 5)))
        assertEquals(mapOf(1 to Traffic(100, 10), 2 to Traffic(20, 0)), history.window(hour, now).traffic)
        assertEquals(mapOf(1 to Traffic(600, 60), 2 to Traffic(20, 0)), history.window(day, now).traffic)
        assertEquals(mapOf(1 to Traffic(2600, 260), 2 to Traffic(25, 5)), history.window(week, now).traffic)
        assertEquals(680, history.window(day, now).allowedBytes)
        assertEquals(now - day, history.window(day, now).since)
    }

    @Test
    fun aRestartOfThePhoneDoesNotTakeAnythingAway() {
        val history = TrafficHistory()
        history.add(1 * hour, mapOf(1 to Traffic(1000, 1000)))
        history.add(2 * hour, mapOf(1 to Traffic(1500, 1500)))
        history.add(3 * hour, mapOf(1 to Traffic(40, 60)))
        assertEquals(mapOf(1 to Traffic(540, 560)), history.window(day, 3 * hour).traffic)
        // It started to measure later than what is asked.
        assertEquals(hour, history.window(day, 3 * hour).since)
    }

    @Test
    fun aMomentWithoutCountersIsNotOneWithZeros() {
        val history = TrafficHistory()
        history.add(1 * hour, mapOf(1 to Traffic(1000, 0)))
        history.add(2 * hour, emptyMap())
        history.add(3 * hour, mapOf(1 to Traffic(1200, 0)))
        assertEquals(mapOf(1 to Traffic(200, 0)), history.window(day, 3 * hour).traffic)
        val first = TrafficHistory()
        first.add(1 * hour, emptyMap())
        first.add(2 * hour, mapOf(1 to Traffic(9999, 0)))
        assertEquals(emptyMap<Int, Traffic>(), first.window(day, 2 * hour).traffic)
    }

    @Test
    fun whatIsBlockedAddsUpEveryTimeTheRulesAreApplied() {
        val history = TrafficHistory()
        history.addBlocked(100)
        history.add(1 * hour, emptyMap())
        history.addBlocked(400)
        history.addBlocked(50)
        history.add(2 * hour, emptyMap())
        assertEquals(450, history.blockedTotal)
        assertEquals(350, history.window(day, 2 * hour).blockedBytes)
    }

    @Test
    fun theRingNeverGrowsAndKeepsTheWeek() {
        val history = TrafficHistory()
        val start = 1000 * day
        // Ten days with the screen open.
        for (i in 0..2880) {
            val uids = if (i == 2880) (1..500) else (1..3)
            history.add(start + i * 5 * 60_000L, uids.associateWith { Traffic(i * 10L + it, 0) })
            assertTrue(history.snapshots.size <= TrafficHistory.MAX_SNAPSHOTS)
        }
        val end = start + 2880 * 5 * 60_000L
        assertEquals(end, history.snapshots.last().time)
        assertEquals(TrafficHistory.MAX_UIDS, history.snapshots.last().traffic.size)
        val times = history.snapshots.map { it.time }
        assertEquals(times.sorted(), times)
        // The first one is the start of the week, and there are some of every day.
        assertTrue(times.first() <= end - week + day / 2 && times[1] > end - week)
        for (i in 0 until 7) assertTrue(times.any { it in end - (i + 1) * day..end - i * day })

        val small = TrafficHistory(capacity = 3)
        for (i in 1..9) small.add(i * hour, mapOf(1 to Traffic(i * 10L, 0)))
        assertEquals(3, small.snapshots.size)
        assertEquals(hour, small.snapshots.first().time)
        assertEquals(mapOf(1 to Traffic(80, 0)), small.window(day, 9 * hour).traffic)
    }

    @Test
    fun closeReadingsReplaceEachOther() {
        val history = TrafficHistory()
        for (i in 0..10) history.add(day + i * 1000L, mapOf(1 to Traffic(i.toLong(), 0)))
        assertEquals(2, history.snapshots.size)
        assertEquals(mapOf(1 to Traffic(10, 0)), history.window(hour, day + 10_000).traffic)
        // The clock of the phone was moved back.
        history.add(hour, mapOf(1 to Traffic(11, 0)))
        assertEquals(1, history.snapshots.size)
    }

    @Test
    fun theHistoryComesBackTheSame() {
        val history = TrafficHistory()
        history.addBlocked(70)
        history.add(hour, mapOf(1 to Traffic(1, 2), 10147 to Traffic(5_000_000_000, 4)))
        history.addBlocked(90)
        history.add(2 * hour, mapOf(1 to Traffic(3, 2)))
        val back = TrafficHistory.fromJson(history.toJson())
        assertEquals(history.toJson().toString(), back.toJson().toString())
        assertEquals(Traffic(5_000_000_000, 4), back.snapshots[0].traffic[10147])
        back.addBlocked(95)
        assertEquals(95, back.blockedTotal)
    }

    @Test
    fun readsTheCountersOfAndroid() {
        val text = """
            BPF map status:
              mAppUidStatsMap: OK
            BPF map content:
              mAppUidStatsMap:
                uid rxBytes rxPackets txBytes txPackets
                10147 5000 5 700 7
                1000 10 1 20 2
              mStatsMapA:
                10180 1 1 1 1
        """.trimIndent()
        assertEquals(
            mapOf(10147 to Traffic(5000, 700), 1000 to Traffic(10, 20)), NetworkStatsAggregator.parseNetstatsCounters(text)
        )
        val old = """
            idx iface acct_tag_hex uid_tag_int cnt_set rx_bytes rx_packets tx_bytes tx_packets rx_tcp_bytes
            2 wlan0 0x0 10147 0 100 1 10 1 0
            3 wlan0 0x0 10147 1 200 1 20 1 0
            4 wlan0 0xffffff0100000000 10147 0 200 1 20 1 0
            5 lo 0x0 10147 0 999 1 999 1 0
            6 rmnet0 0x0 10180 0 7 1 3 1 0
        """.trimIndent()
        assertEquals(mapOf(10147 to Traffic(300, 30), 10180 to Traffic(7, 3)), NetworkStatsAggregator.parseQtaguid(old))
    }

    @Test
    fun countsOnlyWhatTheFirewallDropped() {
        val text = """
            *filter
            :omfw_sh_w - [0:0]
            [9:900] -A OUTPUT -j omfw_sh
            [4:400] -A omfw_sh_w -m owner --uid-owner 10123 -j RETURN
            [3:180] -A omfw_sh_w -m owner --uid-owner 10147 -j REJECT --reject-with icmp-port-unreachable
            [2:20] -A OMFW_MOBILE -m owner --uid-owner 10147 -j DROP
            [7:7000] -A fw_dozable -j DROP
            COMMIT
        """.trimIndent()
        assertEquals(200L, NetworkStatsAggregator.parseBlockedBytes(text))
        assertNull(NetworkStatsAggregator.parseBlockedBytes("[7:7000] -A fw_dozable -j DROP"))
    }
}
