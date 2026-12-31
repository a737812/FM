/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import me.zhanghai.android.files.appmanager.androidAppId
import org.json.JSONArray
import org.json.JSONObject

/**
 * What the network of the phone is doing, from what Android and its kernel already tell: here there
 * are only texts to be read. See [NetworkTools] for where they come from.
 */
internal object NetworkSnapshot {
    class Socket(
        val protocol: String,
        val state: String,
        val localAddress: String,
        val localPort: Int,
        val remoteAddress: String,
        val remotePort: Int,
        /** 0 when it is not known, or when it no longer belongs to any process. */
        val inode: Long,
        val uid: Int?,
        /** The number and the name of each one that has it open. */
        val processes: List<Pair<Int, String>>
    ) {
        val isLoopback: Boolean get() = isLoopback(localAddress) || isLoopback(remoteAddress)
        /** Waits for others, and is not connected to anyone. */
        val isListening: Boolean get() = state == "LISTEN" || state == "UNCONN" && remotePort == 0

        /** To know it in another list. "Any address" is not written the same in all of them. */
        internal val key: String get() = "$protocol ${plain(localAddress)} $localPort ${plain(remoteAddress)} $remotePort"

        internal fun with(uid: Int?, processes: List<Pair<Int, String>>) =
            Socket(protocol, state, localAddress, localPort, remoteAddress, remotePort, inode, uid, processes)

        private fun plain(address: String) = if (address == "0.0.0.0" || address == "::") "*" else address
        private fun isLoopback(address: String) = address == "::1" || address.startsWith("127.")
    }

    class Traffic(val uid: Int) {
        var rxBytes = 0L
        var rxPackets = 0L
        var txBytes = 0L
        var txPackets = 0L
    }

    class DnsServer(val address: String, val name: String, val status: String)

    /** [mode] is OFF, OPPORTUNISTIC (when the server knows it) or STRICT. */
    class DnsNetwork(val netId: Int, var mode: String, val servers: MutableList<DnsServer>)

    /** [host] is as Android writes it in its list, which hides most of its letters with asterisks. */
    class DnsQuery(val time: String, val netId: Int, val uid: Int, val host: String, val millis: Int)

    class Dns(val networks: List<DnsNetwork>, val queries: List<DnsQuery>)

    // region Sockets

    private val SPACES = Regex("\\s+")
    private val SS_PROCESS = Regex("\\(\"(.*?)\",pid=(\\d+)")
    private val SS_UID = Regex("\\buid:(\\d+)")
    private val SS_INODE = Regex("\\bino:(\\d+)")

    /** What `ss -tunp` writes, also with `-a` and `-e`. */
    fun parseSs(text: String): List<Socket> = text.split('\n').mapNotNull { line ->
        val parts = line.trim().split(SPACES, 7)
        if (parts.size < 6 || parts[0] != "tcp" && parts[0] != "udp") return@mapNotNull null
        val (localAddress, localPort) = endpoint(parts[4]) ?: return@mapNotNull null
        val (remoteAddress, remotePort) = endpoint(parts[5]) ?: return@mapNotNull null
        val rest = if (parts.size > 6) parts[6] else ""
        // Who has it, and then the details: a name is chosen by its process, and could look like one.
        val end = rest.lastIndexOf("))")
        val details = rest.substring(if (end < 0) 0 else end)
        val processes = LinkedHashMap<Int, String>()
        for (match in SS_PROCESS.findAll(rest)) match.groupValues[2].toIntOrNull()?.let { processes[it] = match.groupValues[1] }
        val inode = SS_INODE.find(details)?.groupValues?.get(1)?.toLongOrNull() ?: 0L
        // Root is the only one that it does not say.
        val uid = SS_UID.find(details)?.groupValues?.get(1)?.toIntOrNull() ?: if (inode > 0) 0 else null
        Socket(parts[0], parts[1], localAddress, localPort, remoteAddress, remotePort, inode, uid, processes.map { it.key to it.value })
    }

    /** `1.2.3.4:443`, `[::1]:80`, `[fe80::1]%wlan0:546`, `*:*`. */
    private fun endpoint(text: String): Pair<String, Int>? {
        val colon = text.lastIndexOf(':')
        if (colon < 0) return null
        val address = text.substring(0, colon).replace("[", "").replace("]", "").lowercase()
        return withoutPrefix(address) to (text.substring(colon + 1).toIntOrNull() ?: 0)
    }

    /** An IPv4 address seen from an IPv6 socket. */
    private fun withoutPrefix(address: String): String =
        if (address.startsWith("::ffff:") && '.' in address) address.substring(7) else address

    private val STATES = listOf(
        "UNKNOWN", "ESTAB", "SYN-SENT", "SYN-RECV", "FIN-WAIT-1", "FIN-WAIT-2", "TIME-WAIT", "UNCONN", "CLOSE-WAIT", "LAST-ACK", "LISTEN", "CLOSING", "SYN-RECV"
    )

    /** /proc/net/tcp, tcp6, udp or udp6; [protocol] is `tcp` or `udp`. */
    fun parseProc(protocol: String, text: String): List<Socket> = text.split('\n').mapNotNull { line ->
        val parts = line.trim().split(SPACES)
        if (parts.size < 10 || !parts[0].endsWith(":")) return@mapNotNull null
        val (localAddress, localPort) = hexEndpoint(parts[1]) ?: return@mapNotNull null
        val (remoteAddress, remotePort) = hexEndpoint(parts[2]) ?: return@mapNotNull null
        val state = parts[3].toIntOrNull(16) ?: return@mapNotNull null
        val inode = parts[9].toLongOrNull() ?: 0L
        // One that is only waiting to be forgotten has no owner, and there it says 0, which is root.
        val uid = if (inode > 0) parts[7].toIntOrNull() else null
        Socket(protocol, STATES.getOrNull(state) ?: STATES[0], localAddress, localPort, remoteAddress, remotePort, inode, uid, emptyList())
    }

    private fun hexEndpoint(text: String): Pair<String, Int>? {
        val parts = text.split(':')
        val port = (if (parts.size == 2) parts[1].toIntOrNull(16) else null) ?: return null
        val digits = parts[0]
        if (digits.length != 8 && digits.length != 32) return null
        // Each 4 bytes, the last one first.
        val bytes = IntArray(digits.length / 2)
        for (i in bytes.indices) {
            val at = i / 4 * 4 + 3 - i % 4
            bytes[i] = digits.substring(at * 2, at * 2 + 2).toIntOrNull(16) ?: return null
        }
        return address(bytes) to port
    }

    /** As inet_ntop writes it, which is what ss uses. */
    internal fun address(bytes: IntArray): String {
        fun dotted(from: Int) = (from until from + 4).joinToString(".") { bytes[it].toString() }
        if (bytes.size == 4) return dotted(0)
        val words = IntArray(8) { bytes[it * 2] shl 8 or bytes[it * 2 + 1] }
        if ((0 until 5).all { words[it] == 0 } && words[5] == 0xffff) return dotted(12)
        // The longest run of zeros is left out, if there are two or more.
        var start = -1
        var size = 1
        var i = 0
        while (i < 8) {
            var end = i
            while (end < 8 && words[end] == 0) end++
            if (end - i > size) {
                start = i
                size = end - i
            }
            i = end + 1
        }
        fun part(from: Int, to: Int) = (from until to).joinToString(":") { Integer.toHexString(words[it]) }
        return if (start < 0) part(0, 8) else part(0, start) + "::" + part(start + size, 8)
    }

    /** Those of ss with the owner that the kernel says, and those that ss did not tell. */
    fun merge(ss: List<Socket>, proc: List<Socket>): List<Socket> {
        val byInode = HashMap<Long, Socket>()
        val byKey = HashMap<String, MutableList<Socket>>()
        for (socket in proc) {
            if (socket.inode > 0) byInode[socket.inode] = socket
            byKey.getOrPut(socket.key) { ArrayList() } += socket
        }
        val used = HashSet<Socket>()
        val all = ss.mapTo(ArrayList()) { socket ->
            val same = byInode[socket.inode]?.takeIf { it !in used } ?: byKey[socket.key]?.firstOrNull { it !in used && (it.inode == 0L || socket.inode == 0L) }
            if (same == null) socket else {
                used += same
                socket.with(same.uid ?: socket.uid, socket.processes)
            }
        }
        // Between one list and the other some were closed and others opened: neither is a mistake.
        proc.filterTo(all) { it !in used }
        return all
    }

    private val OPEN_FOLDER = Regex("/proc/(\\d+)/fd:")
    private val OPEN_SOCKET = Regex("-> socket:\\[(\\d+)\\]")

    /** From `ls -l` of the folder fd of each process: the number of each socket and who has it. */
    fun parseOpenSockets(text: String): Map<Long, List<Int>> {
        val all = HashMap<Long, MutableList<Int>>()
        var pid = 0
        for (line in text.split('\n')) {
            OPEN_FOLDER.matchEntire(line.trim())?.let { pid = it.groupValues[1].toIntOrNull() ?: 0 }
            val inode = OPEN_SOCKET.find(line)?.groupValues?.get(1)?.toLongOrNull() ?: continue
            val pids = all.getOrPut(inode) { ArrayList() }
            if (pid > 0 && pid !in pids) pids += pid
        }
        return all
    }

    /** From `ps -A -o PID,NAME`: ss only has the last 15 letters. */
    fun parseNames(text: String): Map<Int, String> {
        val all = HashMap<Int, String>()
        for (line in text.split('\n')) {
            val parts = line.trim().split(SPACES, 2)
            if (parts.size == 2) parts[0].toIntOrNull()?.let { all[it] = parts[1] }
        }
        return all
    }

    // endregion

    // region Apps

    /** Which apps each uid is, in all the users of the phone. */
    class Packages(private val byUid: Map<Int, Set<String>>) {
        private val byApp = HashMap<Int, MutableSet<String>>().also { all ->
            for ((uid, names) in byUid) all.getOrPut(androidAppId(uid)) { LinkedHashSet() } += names
        }

        fun of(uid: Int): Set<String> {
            byUid[uid]?.let { return it }
            // The same app in another user, or the part of it with its advertisements.
            val app = androidAppId(uid)
            return byApp[if (app in 20_000 until 30_000) app - 10_000 else app].orEmpty()
        }

        fun has(name: String): Boolean = byUid.values.any { name in it }
    }

    private val PACKAGE_UIDS = Regex("package:(\\S+) uid:([\\d,]+)")
    private val PACKAGE_LINE = Regex("([\\w.]+) (\\d+) [01] /.*")

    /** `cmd package list packages -U` with any users, and /data/system/packages.list. */
    fun parsePackages(text: String): Map<Int, Set<String>> {
        val all = HashMap<Int, MutableSet<String>>()
        for (line in text.split('\n')) {
            val match = (PACKAGE_UIDS.matchEntire(line.trim()) ?: PACKAGE_LINE.matchEntire(line.trim()) ?: continue).groupValues
            for (uid in match[2].split(',')) uid.toIntOrNull()?.let { all.getOrPut(it) { LinkedHashSet() } += match[1] }
        }
        return all
    }

    // endregion

    // region How much each app has moved

    private val STATS_OWNER = Regex("\\] uid=(-?\\d+) set=\\S+ tag=(\\S+)")

    /**
     * `dumpsys netstats detail`, or without `detail` where Android also has the table of the kernel.
     * Only the part of the apps, and not the one of their tags, which counts the same again.
     */
    fun parseTraffic(text: String): List<Traffic> {
        val all = LinkedHashMap<Int, Traffic>()
        val table = LinkedHashMap<Int, Traffic>()
        var isApps = false
        var isTable = false
        var now: Traffic? = null
        for (raw in text.split('\n')) {
            val line = raw.trim()
            if (line.endsWith("stats:")) {
                isApps = line == "UID stats:"
                now = null
            } else if (line.startsWith("ident=")) {
                val owner = STATS_OWNER.find(line)?.groupValues
                val uid = owner?.get(1)?.toIntOrNull() ?: -1
                now = if (isApps && uid >= 0 && owner?.get(2) == "0x0") all.getOrPut(uid) { Traffic(uid) } else null
            } else if (now != null && (line.startsWith("st=") || line.startsWith("bucketStart="))) {
                for (part in line.split(' ')) {
                    val value = part.substringAfter('=', "").toLongOrNull() ?: continue
                    when (part.substringBefore('=')) {
                        "rb" -> now.rxBytes += value
                        "rp" -> now.rxPackets += value
                        "tb" -> now.txBytes += value
                        "tp" -> now.txPackets += value
                    }
                }
            }
            if (line == "uid rxBytes rxPackets txBytes txPackets") isTable = true
            else if (isTable) {
                val values = line.split(SPACES).map { it.toLongOrNull() ?: -1L }
                if (values.size == 5 && values.all { it >= 0 } && values[0] <= Int.MAX_VALUE) {
                    val uid = values[0].toInt()
                    table[uid] = Traffic(uid).apply {
                        rxBytes = values[1]
                        rxPackets = values[2]
                        txBytes = values[3]
                        txPackets = values[4]
                    }
                } else isTable = false
            }
        }
        return (if (all.isEmpty()) table else all).values.sortedByDescending { it.rxBytes + it.txBytes }
    }

    // endregion

    // region DNS

    private val DNS_NETWORK = Regex("NetId:? *(\\d+)")
    private val DNS_MODE = Regex("Private DNS mode: *(\\w+)")
    private val DNS_SERVER = Regex("(\\S+) name\\{(.*?)\\} status\\{(.*?)\\}.*")
    private val DNS_QUERY = Regex("time=(\\S+) netId=(\\d+) uid=(\\d+) .*?hostname=(\\S+) answer=.*?(?:\\((\\d+)ms\\))?")

    /** `dumpsys dnsresolver`, since Android 10. The latest names first. */
    fun parseDns(text: String): Dns {
        val networks = ArrayList<DnsNetwork>()
        val queries = ArrayList<DnsQuery>()
        for (raw in text.split('\n')) {
            val line = raw.trim()
            DNS_NETWORK.matchEntire(line)?.let { networks += DnsNetwork(it.groupValues[1].toIntOrNull() ?: 0, "", ArrayList()) }
            DNS_MODE.matchEntire(line)?.let { if (networks.isNotEmpty()) networks[networks.size - 1].mode = it.groupValues[1] }
            DNS_SERVER.matchEntire(line)?.groupValues?.let { if (networks.isNotEmpty()) networks[networks.size - 1].servers += DnsServer(it[1], it[2], it[3]) }
            DNS_QUERY.matchEntire(line)?.groupValues?.let {
                queries += DnsQuery(it[1], it[2].toIntOrNull() ?: 0, it[3].toIntOrNull() ?: -1, it[4], it[5].toIntOrNull() ?: -1)
            }
        }
        // It writes each network once more for each kind of detail.
        return Dns(networks.filter { it.mode.isNotEmpty() || it.servers.isNotEmpty() }, queries.asReversed())
    }

    // endregion

    /**
     * Adds [lists] to [json] with at most [limit] things in each and [max] characters in all: the
     * longest one loses its end first. How many there were is always said.
     */
    fun fit(json: JSONObject, lists: List<Pair<String, List<JSONObject>>>, limit: Int, max: Int = McpResult.MAX_TEXT) {
        for ((name, all) in lists) json.put(name + "Total", all.size)
        // Each one with its comma, and what goes around each list.
        val sizes = lists.map { (_, all) -> all.take(limit).map { it.toString().length + 1 } }
        val counts = IntArray(lists.size) { sizes[it].size }
        val totals = IntArray(lists.size) { i -> sizes[i].sumOf { it } }
        var room = max - json.toString().length - "\"isCut\":true,".length - lists.sumOf { it.first.length + 6 }
        for (total in totals) room -= total
        while (room < 0) {
            var longest = 0
            for (i in counts.indices) if (totals[i] > totals[longest]) longest = i
            if (counts[longest] == 0) break
            val size = sizes[longest][--counts[longest]]
            totals[longest] -= size
            room += size
        }
        for (i in counts.indices) {
            val (name, all) = lists[i]
            json.put(name, JSONArray(all.take(counts[i])))
            if (counts[i] < all.size) json.put("isCut", true)
        }
    }
}
