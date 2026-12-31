/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

/** Something that an app did in the network, or tried to do. [remote] is "ip:port", with port 0 if there is none. */
data class FirewallEvent(
    val time: Long,
    /** [NO_UID] when it cannot be known. */
    val uid: Int,
    val isBlocked: Boolean,
    val proto: String,
    val remote: String,
    val iface: String = "",
    /**
     * The name that it was looking for, when it is a question to a DNS server. Otherwise the one of
     * [remote], if the app said it: with the path and the query too when it did not go encrypted.
     */
    val host: String = "",
    /** The process that did it and the path of its program. Empty: not known. */
    val proc: String = "",
    val exe: String = "",
    val bytes: Long = 0L,
    /** The one of its socket, as [LiveSocket.state]. */
    val state: String = ""
) {
    /** [host] is what was asked, and not the name of [remote]. */
    val isQuestion: Boolean
        get() = host.isNotEmpty() && port == TunPacket.DNS_PORT

    val address: String
        get() = LiveSocket.plainAddress(remote)

    val port: Int
        get() = remote.substringAfterLast(':').toIntOrNull() ?: 0

    /** As it is shown. */
    val destination: String
        get() = if (port == 0) address else remote

    internal fun isRepeated(other: FirewallEvent): Boolean =
        uid == other.uid && isBlocked == other.isBlocked && remote == other.remote && proto == other.proto && host == other.host

    companion object {
        const val NO_UID = -1
    }
}

enum class FirewallEventFilter {
    ALL, BLOCKED, ALLOWED;

    fun accepts(event: FirewallEvent): Boolean = when (this) {
        ALL -> true
        BLOCKED -> event.isBlocked
        ALLOWED -> !event.isBlocked
    }
}

/** The last [capacity] events, whoever tells them: the kernel, the VPN or the list of open connections. */
class FirewallEventLog(private val capacity: Int = CAPACITY) {
    // The oldest one first.
    private val events = ArrayList<FirewallEvent>()

    /** The connections that were open the last time. Null: nobody looked since the app started. */
    private var open: Set<String>? = null

    // Up to where the log of the kernel was read, in its own clock, and in which start of the phone.
    private var boot = ""
    private var kernelAt = -1L

    /** False: it was already there, or it is older than all the ones that fit. */
    @Synchronized
    fun add(event: FirewallEvent): Boolean {
        if (events.any { it.isRepeated(event) && abs(it.time - event.time) < REPEAT_MS }) return false
        val index = events.indexOfLast { it.time <= event.time } + 1
        if (events.size >= capacity) {
            if (index == 0) return false
            events.add(index, event)
            events.removeAt(0)
        } else {
            events.add(index, event)
        }
        return true
    }

    /**
     * What `om-fw events` answers. It tells the same ones again each time, so only those after the
     * last one count. Returns how many are new.
     */
    @Synchronized
    fun addKernel(answer: JSONObject): Int {
        if (!answer.optBoolean("ok")) return 0
        val array = answer.optJSONArray("events") ?: return 0
        val newBoot = answer.optString("boot")
        if (newBoot != boot) {
            boot = newBoot
            kernelAt = -1
        }
        val before = kernelAt
        var count = 0
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val at = item.optLong("at", Long.MAX_VALUE)
            if (at <= before) continue
            if (at != Long.MAX_VALUE) kernelAt = maxOf(kernelAt, at)
            parse(item)?.let { if (add(it)) count++ }
        }
        return count
    }

    /** The connections that were not there the last time are allowed ones. Returns how many are new. */
    @Synchronized
    fun addOpen(sockets: List<LiveSocket>, now: Long): Int {
        // UDP, and QUIC over it, has no connections: to have somebody at the other end is enough.
        val current = sockets.filter { it.isActive && (it.state == "ESTABLISHED" || it.proto.startsWith("udp")) }
            .map {
                FirewallEvent(
                    now, it.uid, false, it.proto.removeSuffix("6"), it.destination, proc = it.proc, exe = it.exe, state = it.state
                )
            }
            .associateBy { key(it) }
        val before = open ?: events.filter { !it.isBlocked }.mapTo(HashSet()) { key(it) }
        open = current.keys
        return current.count { (key, event) -> key !in before && add(event) }
    }

    private fun key(event: FirewallEvent) = "${event.uid} ${event.proto} ${event.remote}"

    /** The newest ones first. */
    @Synchronized
    fun events(filter: FirewallEventFilter = FirewallEventFilter.ALL, uid: Int? = null): List<FirewallEvent> =
        events.asReversed().filter { filter.accepts(it) && (uid == null || it.uid == uid) }

    /** The names that the apps used for each address. The newest one wins. */
    @Synchronized
    fun hosts(): Map<String, String> = events.filter { it.host.isNotEmpty() && !it.isQuestion }
        .associate { it.address to it.host.substringBefore('/') }

    @Synchronized
    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("boot", boot)
        .put("kernel_at", kernelAt)
        .put("events", JSONArray().also { array ->
            for (event in events) {
                array.put(
                    JSONObject().put("time", event.time).put("uid", event.uid)
                        .put("action", if (event.isBlocked) BLOCKED else ALLOWED).put("proto", event.proto)
                        .put("remote", event.remote).put("iface", event.iface).put("host", event.host)
                        .apply {
                            // Most of the events do not have these, and there are many.
                            if (event.proc.isNotEmpty()) put("proc", event.proc)
                            if (event.exe.isNotEmpty()) put("exe", event.exe)
                            if (event.bytes > 0) put("bytes", event.bytes)
                            if (event.state.isNotEmpty()) put("state", event.state)
                        }
                )
            }
        })

    companion object {
        /** No more than what `om-fw events --limit` takes. */
        const val CAPACITY = 1000

        /** An app that insists is one event, not a hundred. */
        const val REPEAT_MS = 2000L
        private const val BLOCKED = "blocked"
        private const val ALLOWED = "allowed"

        fun fromJson(json: JSONObject): FirewallEventLog = FirewallEventLog().apply {
            boot = json.optString("boot")
            kernelAt = json.optLong("kernel_at", -1)
            val array = json.optJSONArray("events") ?: return@apply
            for (i in 0 until array.length()) array.optJSONObject(i)?.let { parse(it) }?.let { add(it) }
        }

        private fun parse(json: JSONObject): FirewallEvent? {
            val action = json.optString("action")
            val event = FirewallEvent(
                time = json.optLong("time"),
                uid = json.optInt("uid", FirewallEvent.NO_UID),
                isBlocked = action == BLOCKED,
                proto = json.optString("proto"),
                remote = json.optString("remote"),
                iface = json.optString("iface"),
                host = json.optString("host"),
                proc = json.optString("proc"),
                exe = json.optString("exe"),
                bytes = json.optLong("bytes").coerceAtLeast(0),
                state = json.optString("state")
            )
            val isWhole = (action == BLOCKED || action == ALLOWED) && event.time > 0 && event.proto.isNotEmpty() &&
                IpCountryLookup.parse(event.address) != null
            return event.takeIf { isWhole }
        }
    }
}

/** What matters of a packet that an app sends: to whom. */
class TunPacket private constructor(
    val protocol: Int,
    val source: ByteArray,
    val sourcePort: Int,
    val destination: ByteArray,
    val destinationPort: Int,
    /** See [FirewallEvent.host]. */
    val host: String
) {
    val proto: String
        get() = when (protocol) {
            TCP -> "tcp"
            UDP -> "udp"
            ICMP, ICMPV6 -> "icmp"
            else -> "ip"
        }

    val remote: String
        get() = NetworkStatsAggregator.addressText(destination).let { if (':' in it) "[$it]" else it } + ":$destinationPort"

    /** To one computer, and not to every one around, as Android itself does when a network starts. */
    val hasOneDestination: Boolean
        get() {
            val first = destination[0].toInt() and 0xFF
            return if (destination.size == 4) first in 1..223 else first != 0xFF
        }

    companion object {
        const val ICMP = 1
        const val TCP = 6
        const val UDP = 17
        const val ICMPV6 = 58
        const val DNS_PORT = 53
        private const val TLS_HANDSHAKE = 0x16
        private const val MAX_PATH = 512
        private val HTTP_METHODS = setOf("GET", "POST", "HEAD", "PUT", "DELETE", "OPTIONS", "PATCH", "CONNECT")

        /** Hop-by-hop, routing, fragment and destination options: they go before what is inside. */
        private val EXTENSIONS = setOf(0, 43, 44, 60)

        /** Null: it is not a whole packet of IPv4 or IPv6. */
        fun parse(buffer: ByteArray, length: Int): TunPacket? {
            if (length < 1 || length > buffer.size) return null
            return when (buffer[0].toInt() shr 4 and 0xF) {
                4 -> parseIpv4(buffer, length)
                6 -> parseIpv6(buffer, length)
                else -> null
            }
        }

        private fun byte(buffer: ByteArray, at: Int) = buffer[at].toInt() and 0xFF

        private fun short(buffer: ByteArray, at: Int) = byte(buffer, at) shl 8 or byte(buffer, at + 1)

        private fun parseIpv4(buffer: ByteArray, length: Int): TunPacket? {
            val header = (byte(buffer, 0) and 0xF) * 4
            if (header < 20 || length < header) return null
            val isFirst = short(buffer, 6) and 0x1FFF == 0
            return create(byte(buffer, 9), buffer, 12, 4, header, length, isFirst)
        }

        private fun parseIpv6(buffer: ByteArray, length: Int): TunPacket? {
            if (length < 40) return null
            var next = byte(buffer, 6)
            var at = 40
            var isFirst = true
            while (next in EXTENSIONS && at + 8 <= length) {
                val size = if (next == 44) 8 else (byte(buffer, at + 1) + 1) * 8
                if (next == 44) isFirst = short(buffer, at + 2) shr 3 == 0
                next = byte(buffer, at)
                at += size
            }
            return create(next, buffer, 8, 16, at, length, isFirst)
        }

        /** The two addresses are together at [addresses], and what is inside starts at [body]. */
        private fun create(
            protocol: Int, buffer: ByteArray, addresses: Int, size: Int, body: Int, length: Int, isFirst: Boolean
        ): TunPacket {
            val hasPorts = isFirst && (protocol == TCP || protocol == UDP) && body + 4 <= length
            val port = if (hasPorts) short(buffer, body + 2) else 0
            return TunPacket(
                protocol,
                buffer.copyOfRange(addresses, addresses + size),
                if (hasPorts) short(buffer, body) else 0,
                buffer.copyOfRange(addresses + size, addresses + 2 * size),
                port,
                when {
                    !hasPorts -> ""
                    protocol == TCP -> tcpName(buffer, body, length)
                    port == DNS_PORT -> dnsName(buffer, body + 8, length)
                    else -> ""
                }
            )
        }

        /** [text] as a name of the network, or nothing if it cannot be one. */
        internal fun hostName(text: String): String {
            val name = text.removeSuffix(".").lowercase()
            val isName = name.length in 1..253 && name.all { it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '_' || it == '.' }
            return if (isName) name else ""
        }

        /** The name that goes in the first data of a connection, encrypted or not. */
        private fun tcpName(buffer: ByteArray, body: Int, end: Int): String {
            if (body + 20 > end) return ""
            val start = body + (byte(buffer, body + 12) shr 4) * 4
            if (start < body + 20 || start + 5 > end) return ""
            return if (byte(buffer, start) == TLS_HANDSHAKE && byte(buffer, start + 1) == 3) tlsName(buffer, start, end)
            else httpAddress(buffer, start, end)
        }

        /** The server name (SNI) of a ClientHello, which may go on in the next packet. */
        private fun tlsName(buffer: ByteArray, start: Int, end: Int): String {
            // The record (5), the kind and length of the message (4), the version (2) and the random number (32).
            var at = start + 43
            if (at >= end || byte(buffer, start + 5) != 1) return ""
            // The session, the ciphers and the compression, each one with its length.
            at += 1 + byte(buffer, at)
            if (at + 2 > end) return ""
            at += 2 + short(buffer, at)
            if (at >= end) return ""
            at += 1 + byte(buffer, at)
            // The length of all the extensions.
            at += 2
            while (at + 4 <= end) {
                val size = short(buffer, at + 2)
                if (short(buffer, at) == 0) {
                    // The length of the list (2), the kind of name (1) and its length (2).
                    if (at + 9 > end || byte(buffer, at + 6) != 0) return ""
                    val length = short(buffer, at + 7)
                    if (length + 5 > size || at + 9 + length > end) return ""
                    return hostName(String(buffer, at + 9, length, Charsets.ISO_8859_1))
                }
                at += 4 + size
            }
            return ""
        }

        /** "example.com/path?query" of a request of HTTP. The port is the one of the packet. */
        private fun httpAddress(buffer: ByteArray, start: Int, end: Int): String {
            if (byte(buffer, start).toChar() !in 'A'..'Z') return ""
            val lines = String(buffer, start, end - start, Charsets.ISO_8859_1).split("\r\n")
            val request = lines[0].split(' ')
            if (request.size != 3 || request[0] !in HTTP_METHODS || !request[2].startsWith("HTTP/1.")) return ""
            // The last line may be cut.
            val header = lines.drop(1).dropLast(1).takeWhile { it.isNotEmpty() }
                .firstOrNull { it.startsWith("Host:", ignoreCase = true) } ?: return ""
            val host = hostName(header.substringAfter(':').trim().substringBefore(':'))
            if (host.isEmpty()) return ""
            // To a proxy the whole address is said.
            val target = request[1].let { if (it.startsWith('/')) it else pathOf(it) }
            val path = target.substringBefore('#').take(MAX_PATH)
            return if (path.length > 1 && path.all { it in '!'..'~' }) host + path else host
        }

        /** The path and the query of a whole address, such as "http://example.com/path?query". */
        private fun pathOf(url: String): String {
            val rest = url.substringAfter("://", "")
            val at = rest.indexOfAny(charArrayOf('/', '?'))
            return when {
                at < 0 -> "/"
                rest[at] == '/' -> rest.substring(at)
                else -> "/" + rest.substring(at)
            }
        }

        /** The name of the first question, or nothing if it is not one. */
        private fun dnsName(buffer: ByteArray, start: Int, end: Int): String {
            // The first bit of the flags is of the answers.
            if (start + 12 > end || byte(buffer, start + 2) and 0x80 != 0 || short(buffer, start + 4) == 0) return ""
            val name = StringBuilder()
            var at = start + 12
            while (at < end) {
                val size = byte(buffer, at)
                if (size == 0) return name.toString()
                if (size > 63 || at + 1 + size > end || name.length + size > 253) return ""
                if (name.isNotEmpty()) name.append('.')
                for (i in at + 1..at + size) {
                    val char = byte(buffer, i).toChar()
                    if (char !in 'a'..'z' && char !in 'A'..'Z' && char !in '0'..'9' && char != '-' && char != '_') return ""
                    name.append(char.lowercaseChar())
                }
                at += 1 + size
            }
            return ""
        }
    }
}

/** Chooses which packets of the VPN are worth a look: an app without network insists a lot. For one thread. */
class BlockedAttempts {
    private val seen = object : LinkedHashMap<String, Long>() {
        override fun removeEldestEntry(eldest: Map.Entry<String, Long>): Boolean = size > MAX_SEEN
    }
    private var second = 0L
    private var count = 0

    /** Before reading the packet: with too many in this second, the rest are only thrown away. */
    fun mayLook(now: Long): Boolean {
        if (now / 1000 != second) {
            second = now / 1000
            count = 0
        }
        return ++count <= MAX_PER_SECOND
    }

    /** The first one, or the first in a while, of the same connection. */
    fun isNew(packet: TunPacket, now: Long): Boolean {
        val key = "${packet.protocol} ${packet.sourcePort} ${packet.remote} ${packet.host}"
        val last = seen[key]
        if (last != null && abs(now - last) < FirewallEventLog.REPEAT_MS) return false
        seen.remove(key)
        seen[key] = now
        return true
    }

    companion object {
        const val MAX_PER_SECOND = 100
        const val MAX_SEEN = 128
    }
}
