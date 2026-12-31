/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONArray
import org.json.JSONObject

/** Bytes received and sent by one UID. */
data class Traffic(val rx: Long, val tx: Long) {
    val total: Long
        get() = rx + tx

    operator fun plus(other: Traffic) = Traffic(rx + other.rx, tx + other.tx)

    /** Since [before]. Counters start again from zero when the phone does. */
    fun since(before: Traffic?): Traffic = when {
        before == null || rx < before.rx || tx < before.tx -> this
        else -> Traffic(rx - before.rx, tx - before.tx)
    }

    companion object {
        val NONE = Traffic(0, 0)
    }
}

/** A reading of the counters of every UID at one moment. */
class TrafficSnapshot(val time: Long, val traffic: Map<Int, Traffic>, val blockedBytes: Long)

/** What went through the network in a window. [since] is later than asked with too few readings. */
class TrafficWindow(val traffic: Map<Int, Traffic>, val blockedBytes: Long, val since: Long) {
    val allowedBytes: Long
        get() = traffic.values.sumOf { it.total }
}

/**
 * The last readings of a week, in a ring that never grows over [capacity]. Close readings replace
 * each other, and with the ring full the ones that add least are left out first.
 */
class TrafficHistory(private val capacity: Int = MAX_SNAPSHOTS) {
    private val readings = ArrayList<TrafficSnapshot>()

    val snapshots: List<TrafficSnapshot>
        get() = readings

    /** What the firewall has dropped since it was first used, and its counter in the last reading. */
    var blockedTotal = 0L
        private set
    private var blockedCounter = 0L

    /** The counter of the firewall starts again from zero every time its rules are applied. */
    fun addBlocked(counter: Long) {
        blockedTotal += if (counter >= blockedCounter) counter - blockedCounter else counter
        blockedCounter = counter
    }

    fun add(time: Long, traffic: Map<Int, Traffic>) {
        // The clock was moved back: what is "later" than now would never leave.
        readings.removeAll { it.time >= time }
        val top = if (traffic.size <= MAX_UIDS) traffic else {
            traffic.entries.sortedByDescending { it.value.total }.take(MAX_UIDS).associate { it.key to it.value }
        }
        val isClose = readings.size >= 2 && time - readings[readings.size - 2].time < MIN_SPACING_MS
        if (isClose) readings.removeAt(readings.size - 1)
        readings += TrafficSnapshot(time, top, blockedTotal)
        // One from before the week stays: it is where the week starts to count.
        while (readings.size > 2 && readings[1].time <= time - WEEK_MS) readings.removeAt(0)
        while (readings.size > capacity.coerceAtLeast(2)) {
            // The older it is, the farther apart they can be.
            val least = (1 until readings.size - 1).minByOrNull {
                (readings[it + 1].time - readings[it - 1].time).toDouble() / (time - readings[it].time + HOUR_MS)
            } ?: 1
            readings.removeAt(least)
        }
    }

    fun window(windowMs: Long, now: Long): TrafficWindow {
        val start = now - windowMs
        fun from(all: List<TrafficSnapshot>) = all.drop(all.indexOfLast { it.time <= start }.coerceAtLeast(0))
        val every = from(readings)
        val blocked = if (every.isEmpty()) 0 else every.last().blockedBytes - every.first().blockedBytes
        // An empty one is of a moment when the counters could not be read, not of one with zeros.
        val used = from(readings.filter { it.traffic.isNotEmpty() })
        if (used.isEmpty()) return TrafficWindow(emptyMap(), blocked, now)
        val sum = HashMap<Int, Traffic>()
        for ((before, after) in used.zipWithNext()) {
            for ((uid, traffic) in after.traffic) {
                // One that was not among the first ones before: how much of it is new is unknown.
                val old = before.traffic[uid] ?: if (before.traffic.size >= MAX_UIDS) continue else null
                val delta = traffic.since(old)
                if (delta.total > 0) sum[uid] = (sum[uid] ?: Traffic.NONE) + delta
            }
        }
        return TrafficWindow(sum, blocked, maxOf(start, used.first().time))
    }

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("blocked_total", blockedTotal)
        .put("blocked_counter", blockedCounter)
        .put("snapshots", JSONArray().also { array ->
            for (snapshot in readings) {
                // uid, rx, tx, uid, rx, tx...: it is read often and has thousands of numbers.
                val numbers = JSONArray()
                for ((uid, traffic) in snapshot.traffic) numbers.put(uid).put(traffic.rx).put(traffic.tx)
                array.put(JSONObject().put("t", snapshot.time).put("b", snapshot.blockedBytes).put("u", numbers))
            }
        })

    companion object {
        const val MAX_SNAPSHOTS = 96
        const val MAX_UIDS = 150
        const val MIN_SPACING_MS = 5 * 60_000L
        const val HOUR_MS = 60 * 60_000L
        const val DAY_MS = 24 * HOUR_MS
        const val WEEK_MS = 7 * DAY_MS

        fun fromJson(json: JSONObject): TrafficHistory = TrafficHistory().apply {
            blockedTotal = json.optLong("blocked_total")
            blockedCounter = json.optLong("blocked_counter")
            val array = json.optJSONArray("snapshots") ?: return@apply
            for (i in 0 until minOf(array.length(), MAX_SNAPSHOTS)) {
                val item = array.getJSONObject(i)
                val numbers = item.getJSONArray("u")
                val traffic = LinkedHashMap<Int, Traffic>()
                for (j in 0 until numbers.length() / 3) {
                    traffic[numbers.getInt(j * 3)] = Traffic(numbers.getLong(j * 3 + 1), numbers.getLong(j * 3 + 2))
                }
                readings += TrafficSnapshot(item.getLong("t"), traffic, item.optLong("b"))
            }
        }
    }
}

/** One socket of an app. The addresses are "ip:port", those of IPv6 with or without brackets. */
data class LiveSocket(
    val proto: String,
    val state: String,
    val uid: Int,
    val local: String,
    val remote: String,
    val inode: Long,
    /** The name of the process that has it open, and the path of its program. Empty: not known. */
    val proc: String = "",
    val exe: String = ""
) {
    val localPort: Int
        get() = local.substringAfterLast(':').toIntOrNull() ?: 0

    val remotePort: Int
        get() = remote.substringAfterLast(':').toIntOrNull() ?: 0

    val remoteAddress: String
        get() = plainAddress(remote)

    /** As it is shown: IPv4 inside IPv6 is only IPv4. */
    val destination: String
        get() = remoteAddress.let { if (':' in it) "[$it]" else it } + ":$remotePort"

    /** Talks to another computer: not one that waits for others, nor one inside the phone. */
    val isActive: Boolean
        get() {
            val address = remoteAddress
            return remotePort != 0 && state != "LISTEN" && address != "0.0.0.0" && address != "::" && address != "::1" &&
                !address.startsWith("127.")
        }

    companion object {
        private const val MAPPED = "::ffff:"

        fun plainAddress(endpoint: String): String {
            val address = endpoint.substringBeforeLast(':').removePrefix("[").removeSuffix("]")
            return if (address.startsWith(MAPPED, ignoreCase = true) && '.' in address) address.substring(MAPPED.length)
            else address
        }
    }
}

class AppConnections(val uid: Int, val sockets: List<LiveSocket>)

/** [address] is "ip:port", and [proto] the one of its first connection. */
data class Destination(val address: String, val count: Int, val uids: List<Int>, val proto: String)

/** The connections with one country, or with nobody knows where if [code] is null. */
class CountryConnections(val code: String?, val count: Int, val destinations: Int)

/** Reads what the engine and Android answer, and puts it together for the screen. No Android here. */
object NetworkStatsAggregator {
    /** The answer of the engine, or null if it is not one that went well. */
    fun parseSockets(json: String): List<LiveSocket>? {
        val answer = parseAnswer(json)?.takeIf { it.optBoolean("ok") } ?: return null
        val array = answer.optJSONArray("sockets") ?: return null
        return (0 until array.length()).mapNotNull { i ->
            val item = array.optJSONObject(i) ?: return@mapNotNull null
            LiveSocket(
                proto = item.optString("proto"),
                state = item.optString("state"),
                uid = item.optInt("uid", -1),
                local = item.optString("local"),
                remote = item.optString("remote"),
                inode = item.optLong("inode"),
                proc = item.optString("proc"),
                exe = item.optString("exe")
            ).takeIf { it.uid >= 0 && it.proto.isNotEmpty() }
        }
    }

    /** The last line that is JSON: a linker warning may come before it. */
    fun parseAnswer(output: String): JSONObject? =
        output.lines().asReversed().firstNotNullOfOrNull { line ->
            line.trim().takeIf { it.startsWith("{") }?.let { runCatching { JSONObject(it) }.getOrNull() }
        }

    /** The rows of /proc/net/[proto], one of tcp, tcp6, udp and udp6. */
    fun parseProc(proto: String, text: String): List<LiveSocket> = text.lineSequence().mapNotNull { line ->
        // sl local rem st tx:rx tr:when retrnsmt uid timeout inode
        val fields = line.trim().split(SPACES)
        if (fields.size < 10 || !fields[0].endsWith(":")) return@mapNotNull null
        LiveSocket(
            proto = proto,
            state = PROC_STATES.getOrNull(fields[3].toIntOrNull(16) ?: 0).orEmpty()
                .let { if (proto.startsWith("udp") && it == "CLOSE") "UNCONN" else it },
            uid = fields[7].toIntOrNull() ?: return@mapNotNull null,
            local = endpoint(fields[1]) ?: return@mapNotNull null,
            remote = endpoint(fields[2]) ?: return@mapNotNull null,
            inode = fields[9].toLongOrNull() ?: 0
        )
    }.toList()

    private fun endpoint(hex: String): String? = runCatching {
        val (address, port) = hex.split(':')
        // Words of 32 bits, each one in the order of the processor (all of Android's are little endian).
        val bytes = address.chunked(8).flatMap { word -> word.chunked(2).reversed().map { it.toInt(16) } }
        val text = when (bytes.size) {
            4 -> bytes.joinToString(".")
            16 -> "[${ipv6(bytes)}]"
            else -> return null
        }
        "$text:${port.toInt(16)}"
    }.getOrNull()

    /** The 4 or 16 bytes of an address, as text. */
    fun addressText(address: ByteArray): String =
        address.map { it.toInt() and 0xFF }.let { if (it.size == 4) it.joinToString(".") else ipv6(it) }

    private fun ipv6(bytes: List<Int>): String {
        if (bytes.take(10).all { it == 0 } && bytes[10] == 0xff && bytes[11] == 0xff) {
            return "::ffff:" + bytes.drop(12).joinToString(".")
        }
        val groups = bytes.chunked(2).map { (high, low) -> high shl 8 or low }
        var start = -1
        var length = 1
        var i = 0
        while (i < groups.size) {
            var end = i
            while (end < groups.size && groups[end] == 0) end++
            if (end - i > length) {
                start = i
                length = end - i
            }
            i = end + 1
        }
        fun text(part: List<Int>) = part.joinToString(":") { it.toString(16) }
        return if (start < 0) text(groups) else text(groups.take(start)) + "::" + text(groups.drop(start + length))
    }

    /** The apps with most connections first. */
    fun connections(sockets: List<LiveSocket>): List<AppConnections> = sockets.filter { it.isActive }
        .groupBy { it.uid }
        .map { (uid, own) -> AppConnections(uid, own.sortedWith(compareBy({ it.destination }, { it.localPort }))) }
        .sortedWith(compareByDescending<AppConnections> { it.sockets.size }.thenBy { it.uid })

    fun topDestinations(sockets: List<LiveSocket>, limit: Int): List<Destination> = sockets.filter { it.isActive }
        .groupBy { it.destination }
        .map { (address, own) -> Destination(address, own.size, own.map { it.uid }.distinct().sorted(), own.first().proto) }
        .sortedWith(compareByDescending<Destination> { it.count }.thenByDescending { it.uids.size }.thenBy { it.address })
        .take(limit)

    /** The same network is not a country, and the unknown ones go last. */
    fun topCountries(sockets: List<LiveSocket>, limit: Int, countryOf: (String) -> String?): List<CountryConnections> =
        sockets.filter { it.isActive }
            .groupBy { countryOf(it.remoteAddress) }
            .filterKeys { it != IpCountryLookup.LAN }
            .map { (code, own) -> CountryConnections(code, own.size, own.distinctBy { it.destination }.size) }
            .sortedWith(compareBy<CountryConnections> { it.code == null }.thenByDescending { it.count }.thenBy { it.code })
            .take(limit)

    /** What a port is usually for. Null: nothing that is known. */
    fun service(port: Int, proto: String): String? = when (port) {
        443 -> if (proto.startsWith("udp")) "HTTPS (QUIC)" else "HTTPS"
        5228, 5229, 5230 -> "Google FCM"
        else -> SERVICES[port]
    }

    private val SERVICES = mapOf(
        20 to "FTP", 21 to "FTP", 22 to "SSH", 23 to "Telnet", 25 to "SMTP", 53 to "DNS", 80 to "HTTP", 110 to "POP3",
        123 to "NTP", 143 to "IMAP", 445 to "SMB", 465 to "SMTPS", 587 to "SMTP", 853 to "DoT", 993 to "IMAPS",
        995 to "POP3S", 1194 to "OpenVPN", 1883 to "MQTT", 3389 to "RDP", 3478 to "STUN", 5222 to "XMPP", 5223 to "XMPP",
        5353 to "mDNS", 8080 to "HTTP", 8443 to "HTTPS", 8883 to "MQTT", 51820 to "WireGuard"
    )

    /** "u0_a147" as Android writes them: the user of the phone and the number of the app. */
    fun uidName(uid: Int): String {
        val user = uid / 100000
        return when (val app = uid % 100000) {
            in 10000..19999 -> "u${user}_a${app - 10000}"
            in 90000..99999 -> "u${user}_i${app - 90000}"
            else -> if (user == 0) "$app" else "u${user}_$app"
        }
    }

    /**
     * "cloudflared (ELF)" for a program that is not an app, such as those of a terminal. Null: it is an
     * app of Android (all of them are the same program, app_process), or nothing is known.
     */
    fun elfLabel(proc: String, exe: String): String? {
        val program = baseName(exe.removeSuffix(" (deleted)"))
        val process = baseName(proc.trim().substringBefore(' '))
        val name = when {
            program.startsWith("app_process") -> return null
            // What was started through the linker of Android says only the linker.
            program.isNotEmpty() && program != "linker" && program != "linker64" -> program
            // Without a program, a name with dots is the one of a package, whole or cut by the kernel.
            program.isEmpty() && '.' in process -> return null
            else -> process
        }
        return if (name.isEmpty()) null else "$name (ELF)"
    }

    private fun baseName(path: String) = path.trim().trimEnd('/').substringAfterLast('/')

    fun topTraffic(traffic: Map<Int, Traffic>, limit: Int): List<Pair<Int, Traffic>> = traffic.toList()
        .filter { it.second.total > 0 }
        .sortedWith(compareByDescending<Pair<Int, Traffic>> { it.second.total }.thenBy { it.first })
        .take(limit)

    /** The counters since the phone started in `dumpsys netstats` of Android 13 and later. */
    fun parseNetstatsCounters(text: String): Map<Int, Traffic> {
        val result = HashMap<Int, Traffic>()
        var isInside = false
        for (line in text.lineSequence()) {
            val fields = line.trim().split(SPACES)
            when {
                line.trim().startsWith("mAppUidStatsMap") -> isInside = true
                !isInside || fields.firstOrNull() == "uid" -> Unit
                // uid rxBytes rxPackets txBytes txPackets
                fields.size == 5 && fields.all { it.toLongOrNull() != null } ->
                    result[fields[0].toInt()] = Traffic(fields[1].toLong(), fields[3].toLong())
                else -> isInside = false
            }
        }
        return result
    }

    /** The same in the kernels up to Android 9: /proc/net/xt_qtaguid/stats. */
    fun parseQtaguid(text: String): Map<Int, Traffic> {
        val result = HashMap<Int, Traffic>()
        for (line in text.lineSequence()) {
            // idx iface acct_tag_hex uid_tag_int cnt_set rx_bytes rx_packets tx_bytes tx_packets
            val fields = line.trim().split(SPACES)
            // Those with a tag are counted again in the one without.
            if (fields.size < 9 || fields[1] == "lo" || fields[2] != "0x0") continue
            val uid = fields[3].toIntOrNull() ?: continue
            val traffic = Traffic(fields[5].toLongOrNull() ?: continue, fields[7].toLongOrNull() ?: continue)
            result[uid] = (result[uid] ?: Traffic.NONE) + traffic
        }
        return result
    }

    /** Bytes that the chains of the firewall dropped, in `iptables-save -c`. Null: it has none. */
    fun parseBlockedBytes(text: String): Long? {
        var sum: Long? = null
        for (line in text.lineSequence()) {
            val (_, bytes, chain, target) = BLOCKED_RULE.find(line)?.destructured ?: continue
            if (target != "REJECT" && target != "DROP") continue
            if (OWN_CHAIN.containsMatchIn(chain)) sum = (sum ?: 0) + bytes.toLong()
        }
        return sum
    }

    private val SPACES = Regex("\\s+")
    private val BLOCKED_RULE = Regex("^\\[(\\d+):(\\d+)] -A (\\S+) .*-j (\\S+)")
    private val OWN_CHAIN = Regex("om_?fw", RegexOption.IGNORE_CASE)
    private val PROC_STATES = listOf(
        "", "ESTABLISHED", "SYN_SENT", "SYN_RECV", "FIN_WAIT1", "FIN_WAIT2", "TIME_WAIT", "CLOSE",
        "CLOSE_WAIT", "LAST_ACK", "LISTEN", "CLOSING"
    )
}
