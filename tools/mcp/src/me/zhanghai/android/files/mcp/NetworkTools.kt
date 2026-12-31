/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import me.zhanghai.android.files.appmanager.PrivilegedCommand
import me.zhanghai.android.files.appmanager.androidUserId
import me.zhanghai.android.files.appmanager.formatAndroidUid
import me.zhanghai.android.files.appmanager.parseAndroidUid
import org.json.JSONArray
import org.json.JSONObject

/**
 * The network of all the apps at once. It only asks Android and the kernel what they already know:
 * nothing is sent, changed, decrypted or put in between.
 */
class NetworkTools(private val context: Context) {
    val tools = listOf(
        McpTool(
            "network_snapshot", McpGroup.NETWORK, McpAccess.READ, "Network of all the apps",
            "What the network is doing now, without changing anything: the open connections with their app, how much each app has received and sent, and the private DNS. " +
                "Of all the users of the phone (10147 is u0_a147, 1010147 is the same app in user 10). Android hides most letters of the names it resolved: " +
                "for whole names use app_watch_start, that sees the ones each TLS connection asks for.",
            McpSchema(
                McpSchema.Property("packages", McpSchema.LIST, "Only of these apps"), McpSchema.Property("uids", McpSchema.LIST, "Only of these: 10147 or u0_a147"),
                McpSchema.Property("userId", "integer", "Only of this user of the phone: 0 is the first one, a work profile is often 10"),
                McpSchema.Property("includeLoopback", "boolean", "Also what goes from this phone to itself, false by default"),
                McpSchema.Property("includeListening", "boolean", "Also what waits for connections, true by default"),
                McpSchema.Property("includeNetstats", "boolean", "Also how much each app has moved, true by default"),
                McpSchema.Property("limit", "integer", "At most this many of each list, 200 by default and 1000 at most")
            ), needsRoot = true, summary = { (it.optString("packages") + " " + it.optString("uids")).trim() }
        ) { call -> snapshot(call) }
    )

    /** What it says, also when the command ended badly: another one is tried then. */
    private fun ask(command: String): String {
        if (Thread.interrupted()) throw InterruptedException()
        val result = PrivilegedCommand.run(command)
        if (result.via == PrivilegedCommand.Via.NONE) throw McpToolException("It needs root or Shizuku, and OpenManager has none of them now")
        return result.output
    }

    private fun packages(): NetworkSnapshot.Packages {
        val all = HashMap<Int, MutableSet<String>>()
        runCatching {
            for (p in context.packageManager.getInstalledPackages(0)) p.applicationInfo?.let { all.getOrPut(it.uid) { LinkedHashSet() } += p.packageName }
        }
        // Android only tells an app about its own user. The file has them all, also before Android 12.
        for ((uid, names) in NetworkSnapshot.parsePackages(ask("cmd package list packages -U --user all 2>/dev/null; cat /data/system/packages.list 2>/dev/null"))) {
            all.getOrPut(uid) { LinkedHashSet() } += names
        }
        return NetworkSnapshot.Packages(all)
    }

    private fun sockets(withListening: Boolean, missing: MutableList<String>): List<NetworkSnapshot.Socket> {
        val all = if (withListening) "a" else ""
        val ss = listOf("ss -tun${all}pe 2>/dev/null", "ss -tun${all}p 2>/dev/null").firstNotNullOfOrNull { command ->
            NetworkSnapshot.parseSs(ask(command)).ifEmpty { null }
        }.orEmpty()
        val proc = ArrayList<NetworkSnapshot.Socket>()
        for (part in ask("for f in tcp tcp6 udp udp6; do echo \"= \$f\"; cat /proc/net/\$f 2>/dev/null; done").split("= ").drop(1)) {
            proc += NetworkSnapshot.parseProc(part.take(3), part.substringAfter('\n', ""))
        }
        var found = NetworkSnapshot.merge(ss, proc)
        if (ss.isEmpty()) {
            missing += "ss"
            // Slower than ss, and only for who does not have it.
            val owners = NetworkSnapshot.parseOpenSockets(ask("ls -l /proc/[0-9]*/fd 2>/dev/null | grep -E '^/proc/|socket:'"))
            found = found.map { s -> s.with(s.uid, owners[s.inode].orEmpty().map { it to "" }) }
        }
        if (proc.isEmpty()) missing += "/proc/net"
        if (found.any { it.processes.isNotEmpty() }) {
            val names = NetworkSnapshot.parseNames(ask("ps -A -o PID,NAME 2>/dev/null"))
            found = found.map { s -> s.with(s.uid, s.processes.map { (pid, name) -> pid to (names[pid] ?: name) }) }
        }
        return found
    }

    private fun snapshot(call: McpCall): McpResult {
        val missing = ArrayList<String>()
        call.progress(0.0, 4.0, "Apps")
        val packages = packages()
        val names = call.list("packages")
        names.firstOrNull { !packages.has(it) }?.let { throw McpToolException("There is no app $it") }
        val uids = call.list("uids").map { parseAndroidUid(it) ?: throw McpToolException("$it is not a uid: use 10147 or u0_a147") }
        val userId = call.int("userId", -1)
        val isFiltered = names.isNotEmpty() || uids.isNotEmpty() || userId >= 0
        fun isWanted(uid: Int?): Boolean = !isFiltered || uid != null && (userId < 0 || androidUserId(uid) == userId) &&
            (names.isEmpty() && uids.isEmpty() || uid in uids || packages.of(uid).any { it in names })

        call.progress(1.0, 4.0, "Connections")
        val withListening = call.boolean("includeListening", true)
        val withLoopback = call.boolean("includeLoopback", false)
        val open = sockets(withListening, missing)
        val sockets = open.filter { isWanted(it.uid) && (withLoopback || !it.isLoopback) && (withListening || !it.isListening) }
            .sortedWith(compareBy({ it.isListening }, { it.uid ?: Int.MAX_VALUE }, { it.remoteAddress }, { it.localPort })).map { s ->
                val json = JSONObject().put("protocol", s.protocol).put("state", s.state).put("localAddr", s.localAddress).put("localPort", s.localPort)
                    .put("remoteAddr", s.remoteAddress).put("remotePort", s.remotePort)
                s.processes.firstOrNull()?.let { (pid, name) -> json.put("pid", pid).put("process", name) }
                if (s.processes.size > 1) json.put("alsoPids", JSONArray(s.processes.drop(1).take(MAX_NAMES).map { it.first }))
                s.uid?.let { describe(json, it, packages) }
                json
            }

        val traffic = ArrayList<JSONObject>()
        if (call.boolean("includeNetstats", true)) {
            call.progress(2.0, 4.0, "How much each app has moved")
            // Only the part of the apps: the rest has the number of the SIM and the names of the Wi-Fi networks.
            val all = NetworkSnapshot.parseTraffic(ask("dumpsys netstats detail 2>/dev/null | sed -n '/^ *UID stats:/,/^ *UID tag stats:/p'")).ifEmpty {
                NetworkSnapshot.parseTraffic(ask("dumpsys netstats 2>/dev/null | sed -n -e '/^ *UID stats:/,/^ *UID tag stats:/p' -e '/uid rxBytes rxPackets/,/^ *\$/p'"))
            }
            if (all.isEmpty()) missing += "dumpsys netstats"
            for (t in all) if (isWanted(t.uid)) {
                traffic += describe(JSONObject(), t.uid, packages).put("rxBytes", t.rxBytes).put("rxPackets", t.rxPackets).put("txBytes", t.txBytes).put("txPackets", t.txPackets)
            }
        }

        call.progress(3.0, 4.0, "DNS")
        val dns = NetworkSnapshot.parseDns(ask("dumpsys dnsresolver 2>/dev/null"))
        // It is there since Android 10.
        if (dns.networks.isEmpty() && dns.queries.isEmpty()) missing += "dumpsys dnsresolver"
        val setting = ask("settings get global private_dns_mode; settings get global private_dns_specifier").split('\n').map { it.trim() }
        val privateDns = JSONObject()
        setting.getOrNull(0)?.takeIf { MODE.matches(it) && it != "null" }?.let { privateDns.put("setting", it) }
        setting.getOrNull(1)?.takeIf { it.isNotEmpty() && it != "null" }?.let { privateDns.put("hostname", it.take(253)) }
        privateDns.put("openConnections", open.count { it.remotePort == 853 && !it.isLoopback })
        val networks = JSONArray()
        for (n in dns.networks.take(MAX_NAMES)) {
            val servers = JSONArray()
            for (s in n.servers.take(MAX_NAMES)) servers.put(JSONObject().put("address", s.address).put("status", s.status).apply { if (s.name.isNotEmpty()) put("name", s.name) })
            networks.put(JSONObject().put("netId", n.netId).put("mode", n.mode).put("servers", servers))
        }
        privateDns.put("networks", networks)
        val resolved = dns.queries.filter { isWanted(it.uid) }.map { q ->
            describe(JSONObject().put("time", q.time).put("netId", q.netId).put("host", q.host), q.uid, packages).apply { if (q.millis >= 0) put("millis", q.millis) }
        }

        val json = JSONObject().put("privateDns", privateDns)
        if (missing.isNotEmpty()) json.put("notAnswered", JSONArray(missing))
        NetworkSnapshot.fit(json, listOf("sockets" to sockets, "traffic" to traffic, "resolved" to resolved), call.int("limit", 200).coerceIn(1, 1000))
        return McpResult.json(json)
    }

    private fun describe(json: JSONObject, uid: Int, packages: NetworkSnapshot.Packages): JSONObject {
        json.put("uid", uid).put("user", formatAndroidUid(uid)).put("userId", androidUserId(uid))
        val names = packages.of(uid)
        // Several can be the same for Android, and it is not known which of them it was.
        if (names.size == 1) json.put("package", names.first()) else if (names.size > 1) json.put("packages", JSONArray(names.take(MAX_NAMES)))
        return json
    }

    companion object {
        private const val MAX_NAMES = 8
        private val MODE = Regex("[a-z_]{1,40}")
    }
}
