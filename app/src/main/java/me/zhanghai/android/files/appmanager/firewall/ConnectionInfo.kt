/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

/** [ALLOWED]: it went through, and Android does not let us know whether it is still open. */
internal enum class ConnectionStatus { ACTIVE, CLOSED, BLOCKED, ALLOWED }

/** One connection as the screens show it, wherever it comes from: an open socket, an event, or both. No Android here. */
internal data class ConnectionInfo(
    /** [FirewallEvent.NO_UID] when it cannot be known. */
    val uid: Int,
    /** "tcp", "udp", "icmp"... the same one for IPv4 and IPv6. */
    val proto: String,
    /** "ip:port", with port 0 if there is none. */
    val remote: String,
    val status: ConnectionStatus,
    /** 0: not known. */
    val localPort: Int = 0,
    /** Only what the app itself said, see [FirewallEvent.host]. */
    val host: String = "",
    val state: String = "",
    val iface: String = "",
    val proc: String = "",
    val exe: String = "",
    /** 0: it was already open when somebody looked for the first time. */
    val time: Long = 0,
    val bytes: Long = 0
) {
    val address: String
        get() = LiveSocket.plainAddress(remote)

    val port: Int
        get() = remote.substringAfterLast(':').toIntOrNull() ?: 0

    val isBlocked: Boolean
        get() = status == ConnectionStatus.BLOCKED

    /** [host] is what was asked to a DNS server, and not the name of [remote]. */
    val isQuestion: Boolean
        get() = host.isNotEmpty() && port == TunPacket.DNS_PORT

    /** "cloudflared (ELF)", or null if it is of an app. */
    val elfLabel: String?
        get() = NetworkStatsAggregator.elfLabel(proc, exe)

    /** What it talks: "HTTPS", "QUIC", "DNS"... or only its transport. */
    val protocol: String
        get() = when {
            // Only what goes without encryption shows its path.
            '/' in host -> "HTTP"
            port == 443 -> if (proto == "udp") "QUIC" else "HTTPS"
            port in GOOGLE_PUSH -> "TLS"
            else -> NetworkStatsAggregator.service(port, proto) ?: proto.uppercase()
        }

    /** "HTTPS, 443". */
    val service: String
        get() = if (port == 0) protocol else "$protocol, $port"

    /** "ip:port", or only the address if there is no port. */
    val endpoint: String
        get() = address.let { if (port == 0) it else (if (':' in it) "[$it]" else it) + ":$port" }

    /** Who it talks with, in the shortest way that says it all. [name]: the one of its address, if it is known. */
    fun target(name: String?): String = host.ifEmpty { name.orEmpty() }.let {
        when {
            it.isEmpty() -> endpoint
            '/' in it -> url(name)
            else -> it
        }
    }

    /** As it would be written in a browser. */
    fun url(name: String?): String {
        val known = host.ifEmpty { name.orEmpty() }
        return when {
            known.isEmpty() -> endpoint
            isQuestion || port == 0 -> known
            '/' in known -> "http://" + if (port == 80) known else known.replaceFirst("/", ":$port/")
            port == 443 -> "https://$known"
            port == 80 -> "http://$known"
            else -> "$known:$port"
        }
    }

    /** Whether all the words of [query] are somewhere in it, or in the [names] of its app and its address. */
    fun matches(query: String, vararg names: String?): Boolean {
        val words = query.split(' ').filter { it.isNotEmpty() }
        if (words.isEmpty()) return true
        val text = (listOf(elfLabel, url(null), host, endpoint, address, service) + names).filterNotNull().joinToString("\n")
        return words.all { text.contains(it, true) }
    }

    /** The same one, although it is not as it was. */
    fun isSame(other: ConnectionInfo): Boolean =
        uid == other.uid && proto == other.proto && remote == other.remote && host == other.host && time == other.time &&
            isBlocked == other.isBlocked

    companion object {
        private val GOOGLE_PUSH = 5228..5230
        private val OPEN_STATES = setOf("ESTABLISHED", "SYN_SENT", "SYN_RECV")

        /** Those that are closing are not open any more. UDP has no connections: to have somebody at the other end is enough. */
        fun isOpen(socket: LiveSocket): Boolean =
            socket.isActive && (socket.proto.startsWith("udp") || socket.state in OPEN_STATES)

        private fun key(uid: Int, proto: String, address: String, port: Int) = "$uid ${proto.removeSuffix("6")} $address $port"

        private fun key(socket: LiveSocket) = key(socket.uid, socket.proto, socket.remoteAddress, socket.remotePort)

        private fun key(event: FirewallEvent) = key(event.uid, event.proto, event.address, event.port)

        private fun openByKey(sockets: List<LiveSocket>?): MutableMap<String, LiveSocket>? =
            sockets?.filter { isOpen(it) }?.associateByTo(LinkedHashMap<String, LiveSocket>()) { key(it) }

        /**
         * [events], in their order, with what is known of those that are still open. [sockets]: null if Android
         * does not let them be seen.
         */
        fun ofEvents(events: List<FirewallEvent>, sockets: List<LiveSocket>?): List<ConnectionInfo> =
            ofEvents(events, openByKey(sockets))

        /** The newest event of each open connection takes it out of [open]: the ones before it are of others that ended. */
        private fun ofEvents(events: List<FirewallEvent>, open: MutableMap<String, LiveSocket>?): List<ConnectionInfo> =
            events.map { event ->
                val socket = if (event.isBlocked) null else open?.remove(key(event))
                ConnectionInfo(
                    uid = event.uid,
                    proto = event.proto.removeSuffix("6"),
                    remote = event.remote,
                    status = when {
                        event.isBlocked -> ConnectionStatus.BLOCKED
                        open == null -> ConnectionStatus.ALLOWED
                        socket != null -> ConnectionStatus.ACTIVE
                        else -> ConnectionStatus.CLOSED
                    },
                    localPort = socket?.localPort ?: 0,
                    host = event.host,
                    state = socket?.state ?: event.state,
                    iface = event.iface,
                    proc = event.proc.ifEmpty { socket?.proc.orEmpty() },
                    exe = event.exe.ifEmpty { socket?.exe.orEmpty() },
                    time = event.time,
                    bytes = event.bytes
                )
            }

        /** Each one of [sockets], with what its event says of it. [events]: the newest ones first. */
        fun ofSockets(sockets: List<LiveSocket>, events: List<FirewallEvent>): List<ConnectionInfo> {
            // The last one that is put is the one that stays, and it has to be the newest.
            val byKey = events.asReversed().filter { !it.isBlocked }.associateBy { key(it) }
            return sockets.map { socket ->
                val event = byKey[key(socket)]
                ConnectionInfo(
                    uid = socket.uid,
                    proto = socket.proto.removeSuffix("6"),
                    remote = socket.destination,
                    status = if (isOpen(socket)) ConnectionStatus.ACTIVE else ConnectionStatus.CLOSED,
                    localPort = socket.localPort,
                    host = event?.host.orEmpty(),
                    state = socket.state,
                    iface = event?.iface.orEmpty(),
                    proc = socket.proc.ifEmpty { event?.proc.orEmpty() },
                    exe = socket.exe.ifEmpty { event?.exe.orEmpty() },
                    time = event?.time ?: 0,
                    bytes = event?.bytes ?: 0
                )
            }
        }

        /** All of them, each one once: the open ones that no event tells about, and then the events. */
        fun all(events: List<FirewallEvent>, sockets: List<LiveSocket>?): List<ConnectionInfo> {
            val open = openByKey(sockets)
            val told = ofEvents(events, open)
            return ofSockets(open?.values.orEmpty().toList(), emptyList()) + told
        }
    }
}

internal enum class ConnectionFilter {
    ALL, BLOCKED, ALLOWED, WEB, DNS, ELF;

    fun accepts(info: ConnectionInfo): Boolean = when (this) {
        ALL -> true
        BLOCKED -> info.isBlocked
        ALLOWED -> !info.isBlocked
        WEB -> info.protocol in WEB_PROTOCOLS
        DNS -> info.protocol in DNS_PROTOCOLS
        // The programs that are not apps, and the services of Android.
        ELF -> info.elfLabel != null || FirewallState.isEssential(info.uid)
    }

    private companion object {
        val WEB_PROTOCOLS = setOf("HTTP", "HTTPS", "QUIC", "TLS")
        val DNS_PROTOCOLS = setOf("DNS", "DoT", "mDNS")
    }
}
