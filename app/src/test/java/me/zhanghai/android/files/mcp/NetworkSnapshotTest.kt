/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkSnapshotTest {
    private fun show(s: NetworkSnapshot.Socket) =
        "${s.protocol} ${s.state} ${s.localAddress} ${s.localPort} ${s.remoteAddress} ${s.remotePort} ${s.uid} ${s.processes.joinToString { "${it.first}=${it.second}" }}".trim()

    @Test
    fun `the lines of ss`() {
        val sockets = NetworkSnapshot.parseSs(
            """
            Netid State      Recv-Q Send-Q Local Address:Port                 Peer Address:Port
            udp   UNCONN     0      0      *:5353                *:*                   users:(("system_server",pid=1500,fd=99)) uid:1000 ino:300 sk:1
            tcp   LISTEN     0      50     [::ffff:127.0.0.1]:38765              *:*   users:(("com.y.om",pid=20,fd=3)) uid:10200 ino:301 sk:2 <->
            tcp   ESTAB      0      0      192.168.1.5:43210                142.250.1.1:443                 users:(("chrome",pid=21,fd=56),("chrome",pid=22,fd=57)) uid:1010147 ino:302 sk:3 <->
            tcp   ESTAB      0      0      [2001:DB8::5]:40000    [2001:db8::1]:853    ino:303 sk:4
            udp   ESTAB      0      0      [fe80::1]%wlan0:546    [fe80::2]:547
            tcp   TIME-WAIT  0      0      ::ffff:10.0.0.2:5000   ::ffff:10.0.0.3:80  timer:(timewait,12sec,0) ino:0 sk:5
            tcp   ESTAB      0      0      10.0.0.2:1    10.0.0.3:2   users:(("uid:0 ino:9",pid=23,fd=4)) uid:10001 ino:304 sk:6 cgroup:/uid_10001/pid_23
            nl    UNCONN     0      0      rtnl:kernel    *
            tcp   ESTAB
            """.trimIndent()
        )
        assertEquals(
            listOf(
                "udp UNCONN * 5353 * 0 1000 1500=system_server", "tcp LISTEN 127.0.0.1 38765 * 0 10200 20=com.y.om",
                "tcp ESTAB 192.168.1.5 43210 142.250.1.1 443 1010147 21=chrome, 22=chrome",
                // It says who has it, except when it is root.
                "tcp ESTAB 2001:db8::5 40000 2001:db8::1 853 0", "udp ESTAB fe80::1%wlan0 546 fe80::2 547 null", "tcp TIME-WAIT 10.0.0.2 5000 10.0.0.3 80 null",
                "tcp ESTAB 10.0.0.2 1 10.0.0.3 2 10001 23=uid:0 ino:9"
            ), sockets.map { show(it) }
        )
        assertEquals(listOf(true, true, false, false, false, false, false), sockets.map { it.isListening })
        assertEquals(listOf(false, true, false, false, false, false, false), sockets.map { it.isLoopback })
        assertTrue(NetworkSnapshot.parseSs("/system/bin/sh: ss: inaccessible or not found").isEmpty())
    }

    private val tcp = """
          sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
           0: 0100007F:976D 00000000:0000 0A 00000000:00000000 00:00000000 00000000 10200        0 301 1 0000000000000000 100 0 0 10 0
           1: 0501A8C0:A8CA 0101FA8E:01BB 01 00000000:00000000 02:00000A1B 00000000 1010147        0 302 2 0000000000000000 20 4 30 10 -1
           2: 0200000A:1388 0300000A:0050 06 00000000:00000000 03:00000A1B 00000000     0        0 0 3 0000000000000000
    """
    private val tcp6 = """
          sl  local_address                         remote_address                        st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode
           0: 00000000000000000000000000000000:1F90 00000000000000000000000000000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 400 1 0
           1: B80D0120000000000000000005000000:9C40 B80D0120000000000000000001000000:0355 01 00000000:00000000 00:00000000 00000000  1051        0 303 1 0
           2: 0000000000000000FFFF00000501A8C0:0016 0000000000000000FFFF00000901A8C0:C350 08 00000000:00000000 00:00000000 00000000  2000        0 401 1 0
           3: bad:1 0:0 01 0:0 0:0 0 0 0 1
    """

    @Test
    fun `the tables of the kernel`() {
        assertEquals(
            listOf("tcp LISTEN 127.0.0.1 38765 0.0.0.0 0 10200", "tcp ESTAB 192.168.1.5 43210 142.250.1.1 443 1010147", "tcp TIME-WAIT 10.0.0.2 5000 10.0.0.3 80 null"),
            NetworkSnapshot.parseProc("tcp", tcp).map { show(it) }
        )
        assertEquals(
            listOf("tcp LISTEN :: 8080 :: 0 0", "tcp ESTAB 2001:db8::5 40000 2001:db8::1 853 1051", "tcp CLOSE-WAIT 192.168.1.5 22 192.168.1.9 50000 2000"),
            NetworkSnapshot.parseProc("tcp", tcp6).map { show(it) }
        )
        val udp = "  12: 00000000:14E9 00000000:0000 07 00000000:00000000 00:00000000 00000000  1000        0 300 2 0000000000000000 0"
        val one = NetworkSnapshot.parseProc("udp", udp).single()
        assertEquals("udp UNCONN 0.0.0.0 5353 0.0.0.0 0 1000", show(one))
        assertTrue(one.isListening)
    }

    @Test
    fun `an address is written as the others do`() {
        fun text(vararg words: Int) = NetworkSnapshot.address(IntArray(16) { if (it % 2 == 0) words[it / 2] shr 8 else words[it / 2] and 0xff })
        assertEquals("::", text(0, 0, 0, 0, 0, 0, 0, 0))
        assertEquals("::1", text(0, 0, 0, 0, 0, 0, 0, 1))
        assertEquals("fe80::", text(0xfe80, 0, 0, 0, 0, 0, 0, 0))
        assertEquals("1:0:2::3", text(1, 0, 2, 0, 0, 0, 0, 3))
        assertEquals("1::2:0:0:3", text(1, 0, 0, 0, 2, 0, 0, 3))
        assertEquals("1:0:2:3:4:5:6:7", text(1, 0, 2, 3, 4, 5, 6, 7))
        assertEquals("1.2.3.4", text(0, 0, 0, 0, 0, 0xffff, 0x102, 0x304))
    }

    @Test
    fun `both lists are one, each socket once`() {
        val proc = NetworkSnapshot.parseProc("tcp", tcp) + NetworkSnapshot.parseProc("tcp", tcp6)
        val ss = NetworkSnapshot.parseSs(
            """
            tcp   LISTEN     0      50     *:8080   *:*   users:(("httpd",pid=9,fd=3))
            tcp   ESTAB      0      0      192.168.1.5:43210   142.250.1.1:443   users:(("chrome",pid=21,fd=56)) uid:1010147 ino:302 sk:3
            tcp   TIME-WAIT  0      0      10.0.0.2:5000   10.0.0.3:80
            tcp   ESTAB      0      0      10.9.9.9:1   10.9.9.8:2   uid:10001 ino:999
            """.trimIndent()
        )
        val all = NetworkSnapshot.merge(ss, proc).map { show(it) }
        assertEquals(
            listOf(
                "tcp LISTEN * 8080 * 0 0 9=httpd", "tcp ESTAB 192.168.1.5 43210 142.250.1.1 443 1010147 21=chrome", "tcp TIME-WAIT 10.0.0.2 5000 10.0.0.3 80 null",
                "tcp ESTAB 10.9.9.9 1 10.9.9.8 2 10001",
                "tcp LISTEN 127.0.0.1 38765 0.0.0.0 0 10200", "tcp ESTAB 2001:db8::5 40000 2001:db8::1 853 1051", "tcp CLOSE-WAIT 192.168.1.5 22 192.168.1.9 50000 2000"
            ), all
        )
        assertEquals(proc.size, NetworkSnapshot.merge(emptyList(), proc).size)
        // The same address and port, open twice.
        val twice = NetworkSnapshot.parseSs("udp UNCONN 0 0 *:5353 *:*\nudp UNCONN 0 0 *:5353 *:*")
        val owners = NetworkSnapshot.parseProc("udp", (1..2).joinToString("\n") { "$it: 00000000:14E9 00000000:0000 07 0:0 0:0 0 1000$it 0 30$it 2" })
        assertEquals(listOf(10001, 10002), NetworkSnapshot.merge(twice, owners).map { it.uid })
    }

    @Test
    fun `who has each socket without ss`() {
        val text = "/proc/20/fd:\nlrwx------ 1 u0_a200 u0_a200 64 2026-12-29 10:00 3 -> socket:[301]\n/proc/21/fd:\nlrwx------ 1 a a 64 2026-12-29 10:00 5 -> socket:[302]\n" +
            "lrwx------ 1 a a 64 2026-12-29 10:00 6 -> socket:[302]\nlrwx------ 1 a a 64 2026-12-29 10:00 7 -> socket:[301]"
        assertEquals(mapOf(301L to listOf(20, 21), 302L to listOf(21)), NetworkSnapshot.parseOpenSockets(text))
        assertEquals(mapOf(1 to "init", 21 to "com.android.chrome:sandboxed process"), NetworkSnapshot.parseNames("  PID NAME\n    1 init\n   21 com.android.chrome:sandboxed process\n"))
    }

    @Test
    fun `an app is the same in all the users`() {
        val packages = NetworkSnapshot.Packages(
            NetworkSnapshot.parsePackages(
                "package:com.one uid:10147,1010147\npackage:com.two uid:10148\npackage:com.shared uid:10148\nError: something\n" +
                    "com.work 10300 0 /data/user/10/com.work default:targetSdkVersion=34 none 0 0 1 @null\ncom.one 10147 0 /data/user/0/com.one default none"
            )
        )
        assertEquals(setOf("com.one"), packages.of(10147))
        assertEquals(setOf("com.one"), packages.of(1010147))
        assertEquals(setOf("com.one"), packages.of(1020147))
        assertEquals(setOf("com.one"), packages.of(20147))
        assertEquals(setOf("com.work"), packages.of(1010300))
        assertEquals(setOf("com.two", "com.shared"), packages.of(10148))
        assertTrue(packages.of(99001).isEmpty())
        assertTrue(packages.has("com.work"))
        assertFalse(packages.has("com.wor"))
    }

    @Test
    fun `how much each app has moved, in all the users`() {
        val traffic = NetworkSnapshot.parseTraffic(
            """
            Xt stats:
              Pending bytes: 100
              History since boot:
              ident=[{type=WIFI, metered=false}] uid=-1 set=ALL tag=0x0
                NetworkStatsHistory: bucketDuration=3600
                  st=1609459200 rb=999999 rp=9 tb=9 tp=9 op=0
            UID stats:
              Pending bytes: 100
              History since boot:
              ident=[{type=1, wifiNetworkKey="a uid=5 set=X tag=0x0"wpa2-psk, metered=false}] uid=10147 set=DEFAULT tag=0x0
                NetworkStatsHistory: bucketDuration=7200
                  st=1609459200 rb=1000 rp=10 tb=200 tp=2 op=0
                  st=1609466400 rb=24 rp=1 tb=0 tp=0 op=0
              ident=[{type=MOBILE, subType=COMBINED}] uid=10147 set=FOREGROUND tag=0x0
                NetworkStatsHistory: bucketDuration=7200
                  bucketStart=1609459200 rb=5000000000 rp=5 tb=1 tp=1 op=0
              ident=[{type=1}] uid=1010147 set=DEFAULT tag=0x0
                  st=1609459200 rb=70 rp=7 tb=30 tp=3 op=0
              ident=[{type=1}] uid=10147 set=DEFAULT tag=0xffffff01
                  st=1609459200 rb=5 rp=5 tb=5 tp=5 op=0
            UID tag stats:
              ident=[{type=1}] uid=10147 set=DEFAULT tag=0x0
                  st=1609459200 rb=1000 rp=10 tb=200 tp=2 op=0
            """.trimIndent()
        )
        assertEquals(listOf("10147 5000001024 16 201 3", "1010147 70 7 30 3"), traffic.map { "${it.uid} ${it.rxBytes} ${it.rxPackets} ${it.txBytes} ${it.txPackets}" })
    }

    @Test
    fun `how much each app has moved, from the table of the kernel`() {
        val table = "mAppUidStatsMap:\n  uid rxBytes rxPackets txBytes txPackets\n  1010147 10 1 20 2\n  10147 1000 5 2000 6\n\nmStatsMapA:\n  1 2 3 4 5\n"
        assertEquals(listOf("10147 1000 6", "1010147 10 2"), NetworkSnapshot.parseTraffic(table).map { "${it.uid} ${it.rxBytes} ${it.txPackets}" })
        assertTrue(NetworkSnapshot.parseTraffic("Can't find service: netstats").isEmpty())
    }

    @Test
    fun `private DNS and the last names`() {
        val dns = NetworkSnapshot.parseDns(
            """
            NetId: 100
              DNS servers: # IP (total, successes, errors, timeouts, internal errors, RTT avg, last sample)
                192.168.1.1:53 <no data>
              Private DNS mode: STRICT
              Private DNS configuration (2 entries)
                1.1.1.1:853 name{one.one.one.one} status{success}
                [2606:4700:4700::1111]:853 name{one.one.one.one} status{fail}
              Concurrent DNS query timeout: 0
            NetId: 101
              Private DNS mode: OFF
              No Private DNS servers configured
            DNS query log (last 60 minutes):
              time=10:00:01.123 netId=100 uid=10147 pid=77 hostname=ex********* answer=[142.250.***, 2404:6800:****] (23ms)
              time=10:00:02.456 netId=100 uid=1010147 pid=78 hostname=ap*** answer=[]
            NetId: 100
              Something else: 3
            """.trimIndent()
        )
        assertEquals(listOf("100 STRICT 2", "101 OFF 0"), dns.networks.map { "${it.netId} ${it.mode} ${it.servers.size}" })
        val server = dns.networks[0].servers[1]
        assertEquals("[2606:4700:4700::1111]:853 one.one.one.one fail", "${server.address} ${server.name} ${server.status}")
        assertEquals(listOf("10:00:02.456 1010147 ap*** -1", "10:00:01.123 10147 ex********* 23"), dns.queries.map { "${it.time} ${it.uid} ${it.host} ${it.millis}" })
        val none = NetworkSnapshot.parseDns("Can't find service: dnsresolver")
        assertTrue(none.networks.isEmpty() && none.queries.isEmpty())
    }

    @Test
    fun `the answer fits, and says what is missing`() {
        fun list(count: Int, size: Int) = List(count) { JSONObject().put("n", it).put("x", "\"".repeat(size)) }
        val json = JSONObject().put("privateDns", JSONObject())
        NetworkSnapshot.fit(json, listOf("sockets" to list(1000, 100), "traffic" to list(20, 10), "resolved" to emptyList()), 1000)
        assertTrue(json.toString().length in McpResult.MAX_TEXT - 500..McpResult.MAX_TEXT)
        assertEquals(1000, json.getInt("socketsTotal"))
        assertTrue(json.getJSONArray("sockets").length() in 100..999)
        // The shortest one is not cut because of the longest.
        assertEquals(20, json.getJSONArray("traffic").length())
        assertEquals(0, json.getJSONArray("resolved").length())
        assertTrue(json.getBoolean("isCut"))

        val limited = JSONObject()
        NetworkSnapshot.fit(limited, listOf("a" to list(5, 1), "b" to list(3, 1)), 3)
        assertEquals("3 5 3 true", "${limited.getJSONArray("a").length()} ${limited.getInt("aTotal")} ${limited.getJSONArray("b").length()} ${limited.getBoolean("isCut")}")
        val whole = JSONObject()
        NetworkSnapshot.fit(whole, listOf("a" to list(3, 1)), 3)
        assertFalse(whole.has("isCut"))
    }

    @Test
    fun `the filters are taken however they are written`() {
        val schema = McpSchema(McpSchema.Property("uids", McpSchema.LIST, "Uids"))
        fun list(json: String): List<String>? {
            val arguments = JSONObject(json)
            if (schema.check(arguments) != null) return null
            return McpCall(McpClient("a", "a", "", emptyMap(), false), arguments) { _, _, _ -> }.list("uids")
        }
        val both = listOf("10147", "u10_a147")
        assertEquals(both, list("""{"uids":["10147","u10_a147"]}"""))
        assertEquals(both, list("""{"uids":"10147, u10_a147,"}"""))
        assertEquals(listOf("10147", "1010147"), list("""{"uids":[10147,1010147]}"""))
        assertEquals(listOf("10147"), list("""{"uids":10147}"""))
        assertEquals(emptyList<String>(), list("{}"))
        assertNull(list("""{"uids":true}"""))
        assertNull(list("""{"uids":[{}]}"""))
        val told = schema.toJson().getJSONObject("properties").getJSONObject("uids")
        assertEquals("array string", told.getString("type") + " " + told.getJSONObject("items").getString("type"))
    }
}
