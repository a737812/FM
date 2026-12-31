/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal.remote

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.IDN
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import javax.net.SocketFactory

/** The proxy could not be used, or it could not reach the server. */
class Socks5Exception(
    val reason: Reason,
    message: String = reason.text,
    cause: Throwable? = null
) : IOException(message, cause) {
    enum class Reason(val text: String) {
        PROXY_UNREACHABLE("Cannot connect to the SOCKS5 proxy"),
        TIMEOUT("The SOCKS5 proxy did not answer in time"),
        PROTOCOL("The answer is not from a SOCKS5 proxy"),
        AUTH_REQUIRED("The SOCKS5 proxy needs a user name and password"),
        AUTH_REJECTED("The SOCKS5 proxy refused the user name or password"),
        NOT_ALLOWED("The SOCKS5 proxy does not allow this connection"),
        UNREACHABLE("The SOCKS5 proxy cannot reach the server"),
        REFUSED("The server refused the connection of the SOCKS5 proxy"),
        FAILED("The SOCKS5 proxy could not open the connection")
    }
}

/**
 * Sockets that reach their destination through a SOCKS5 proxy (RFC 1928), with the user name and
 * password of RFC 1929 if there are any.
 *
 * Java's own `Proxy(SOCKS)` takes the password from the one global `java.net.Authenticator`, which
 * any connection of the app could be asked for, so the protocol is spoken here.
 *
 * Names are resolved by the proxy. The libraries only open sockets to addresses and would look the
 * name up on the phone first, telling its DNS server where the user connects: give them
 * [addressOf] instead, a stand-in address that is turned back into the name here.
 */
class Socks5SocketFactory(
    private val proxy: RemoteProxyConfig,
    private val defaultTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    /** The text of the errors, for the user to read in their language. */
    private val describe: (Socks5Exception.Reason) -> String = { it.text }
) : SocketFactory() {

    override fun createSocket(): Socket = Socks5Socket()

    override fun createSocket(host: String, port: Int): Socket =
        connected(InetSocketAddress.createUnresolved(host, port), null)

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress.createUnresolved(host, port), InetSocketAddress(localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket =
        connected(InetSocketAddress(host, port), null)

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        connected(InetSocketAddress(address, port), InetSocketAddress(localAddress, localPort))

    private fun connected(destination: InetSocketAddress, local: InetSocketAddress?): Socket {
        val socket = createSocket()
        try {
            local?.let { socket.bind(it) }
            socket.connect(destination, defaultTimeoutMs)
        } catch (e: IOException) {
            closeQuietly(socket)
            throw e
        }
        return socket
    }

    /**
     * Connects to the proxy and logs in, without asking it for any connection, so nobody else is
     * contacted. Returns how long it took in milliseconds.
     */
    @Throws(IOException::class)
    fun probe(): Long {
        val start = System.nanoTime()
        val socket = Socks5Socket()
        try {
            socket.openProxy(defaultTimeoutMs)
        } finally {
            closeQuietly(socket)
        }
        return (System.nanoTime() - start) / 1_000_000
    }

    private fun failure(reason: Socks5Exception.Reason, cause: Throwable? = null) =
        Socks5Exception(reason, describe(reason), cause)

    private fun closeQuietly(socket: Socket) {
        try {
            socket.close()
        } catch (e: IOException) {
            // Already failing.
        }
    }

    // NO_PROXY: without it Java also applies the proxy of the system properties.
    private inner class Socks5Socket : Socket(Proxy.NO_PROXY) {
        @Volatile
        private var destination: InetSocketAddress? = null

        private var deadlineNanos = 0L

        // The rest of the app asks where it is connected to: the server, not the proxy.
        override fun getInetAddress(): InetAddress? = destination?.address ?: super.getInetAddress()

        override fun getPort(): Int = destination?.port ?: super.getPort()

        override fun connect(endpoint: SocketAddress) {
            connect(endpoint, 0)
        }

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val address = endpoint as? InetSocketAddress
                ?: throw IllegalArgumentException("Unsupported address $endpoint")
            val host = destinationHost(address)
            openProxy(if (timeout > 0) timeout else defaultTimeoutMs) { requestConnection(host, address.port) }
            destination = InetSocketAddress(addressOf(host), address.port)
        }

        /** Connects to the proxy, logs in and runs [then], all of it within [timeoutMs]. */
        fun openProxy(timeoutMs: Int, then: () -> Unit = {}) {
            // Never connect directly because the settings are wrong.
            if (proxy.validationError() != null) throw failure(Socks5Exception.Reason.PROXY_UNREACHABLE)
            deadlineNanos = System.nanoTime() + timeoutMs * 1_000_000L
            try {
                super.connect(InetSocketAddress(proxy.host.trim(), proxy.port), timeoutMs)
            } catch (e: IOException) {
                closeQuietly(this)
                throw failure(Socks5Exception.Reason.PROXY_UNREACHABLE, e)
            }
            try {
                val userTimeout = soTimeout
                logIn()
                then()
                soTimeout = userTimeout
            } catch (e: Socks5Exception) {
                closeQuietly(this)
                throw e
            } catch (e: SocketTimeoutException) {
                closeQuietly(this)
                throw failure(Socks5Exception.Reason.TIMEOUT, e)
            } catch (e: IOException) {
                closeQuietly(this)
                throw failure(Socks5Exception.Reason.PROTOCOL, e)
            }
        }

        private fun logIn() {
            val username = proxy.username.orEmpty().toByteArray(Charsets.UTF_8)
            val hasCredentials = username.isNotEmpty()
            send(
                if (hasCredentials) byteArrayOf(VERSION, 2, METHOD_NONE, METHOD_PASSWORD)
                else byteArrayOf(VERSION, 1, METHOD_NONE)
            )
            val choice = receive(2)
            if (choice[0] != VERSION) throw failure(Socks5Exception.Reason.PROTOCOL)
            when {
                choice[1] == METHOD_NONE -> return
                choice[1] == METHOD_PASSWORD && hasCredentials -> Unit
                choice[1] == METHOD_REFUSED -> throw failure(
                    if (hasCredentials) Socks5Exception.Reason.AUTH_REJECTED else Socks5Exception.Reason.AUTH_REQUIRED
                )
                else -> throw failure(Socks5Exception.Reason.PROTOCOL)
            }
            val password = proxy.password.orEmpty().toByteArray(Charsets.UTF_8)
            send(ByteArrayOutputStream().apply {
                write(PASSWORD_VERSION.toInt())
                write(username.size)
                write(username, 0, username.size)
                write(password.size)
                write(password, 0, password.size)
            }.toByteArray())
            // A proxy may also just hang up after a wrong password.
            val answer = receive(2, Socks5Exception.Reason.AUTH_REJECTED)
            if (answer[1] != SUCCESS) throw failure(Socks5Exception.Reason.AUTH_REJECTED)
        }

        private fun requestConnection(host: String, port: Int) {
            val request = ByteArrayOutputStream()
            request.write(byteArrayOf(VERSION, COMMAND_CONNECT, 0), 0, 3)
            val literal = parseIpLiteral(host)
            if (literal != null) {
                request.write((if (literal.size == 4) ADDRESS_IPV4 else ADDRESS_IPV6).toInt())
                request.write(literal, 0, literal.size)
            } else {
                val name = encodeName(host)
                if (name.size !in 1..255) throw failure(Socks5Exception.Reason.UNREACHABLE)
                request.write(ADDRESS_NAME.toInt())
                request.write(name.size)
                request.write(name, 0, name.size)
            }
            request.write(port shr 8)
            request.write(port and 0xFF)
            send(request.toByteArray())

            val answer = receive(2)
            if (answer[0] != VERSION) throw failure(Socks5Exception.Reason.PROTOCOL)
            // Some proxies hang up right after the code of an error.
            if (answer[1] != SUCCESS) throw failure(reasonOf(answer[1].toInt() and 0xFF))
            // The address the proxy connects from. It has to be read to the last byte, and not one
            // more: what follows is already the server's.
            val addressSize = when (receive(2)[1]) {
                ADDRESS_IPV4 -> 4
                ADDRESS_IPV6 -> 16
                ADDRESS_NAME -> receive(1)[0].toInt() and 0xFF
                else -> throw failure(Socks5Exception.Reason.PROTOCOL)
            }
            receive(addressSize + 2)
        }

        private fun send(bytes: ByteArray) {
            val output = getOutputStream()
            output.write(bytes)
            output.flush()
        }

        private fun receive(
            count: Int,
            reasonIfClosed: Socks5Exception.Reason = Socks5Exception.Reason.PROTOCOL
        ): ByteArray {
            val input = getInputStream()
            val bytes = ByteArray(count)
            var offset = 0
            while (offset < count) {
                val remainingMs = (deadlineNanos - System.nanoTime()) / 1_000_000
                if (remainingMs <= 0) throw SocketTimeoutException()
                soTimeout = remainingMs.toInt()
                val read = input.read(bytes, offset, count - offset)
                if (read < 0) throw failure(reasonIfClosed)
                offset += read
            }
            return bytes
        }
    }

    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000

        private const val VERSION: Byte = 5
        private const val PASSWORD_VERSION: Byte = 1
        private const val METHOD_NONE: Byte = 0
        private const val METHOD_PASSWORD: Byte = 2
        private const val METHOD_REFUSED: Byte = -1
        private const val COMMAND_CONNECT: Byte = 1
        private const val ADDRESS_IPV4: Byte = 1
        private const val ADDRESS_NAME: Byte = 3
        private const val ADDRESS_IPV6: Byte = 4
        private const val SUCCESS: Byte = 0

        // 198.18.0.0/15, reserved for benchmarks (RFC 2544): no server lives there.
        private const val STAND_IN_FIRST = (198 shl 24) or (18 shl 16)
        private const val STAND_IN_COUNT = 1 shl 17

        private val standInsByName = HashMap<String, InetAddress>()
        private val namesByStandIn = HashMap<Int, String>()

        /**
         * The address to give to a library that would look up the name [host] by itself. No DNS
         * query is made: a name gets a stand-in address that only the sockets of this factory
         * understand. It also carries the name, so that asking for it makes no query either.
         */
        fun addressOf(host: String): InetAddress {
            val name = host.trim().removePrefix("[").removeSuffix("]")
            parseIpLiteral(name)?.let { return InetAddress.getByAddress(name, it) }
            synchronized(standInsByName) {
                return standInsByName.getOrPut(name.lowercase()) {
                    // The first one, 198.18.0.0, is left out.
                    val address = STAND_IN_FIRST + 1 + standInsByName.size % (STAND_IN_COUNT - 1)
                    namesByStandIn[address] = name
                    InetAddress.getByAddress(name, address.toBytes())
                }
            }
        }

        /** Where a socket asked to connect to [address] has to go: a name or a literal address. */
        internal fun destinationHost(address: InetSocketAddress): String {
            val host = address.hostString
            val bytes = address.address?.address ?: parseIpLiteral(host)
            if (bytes != null && bytes.size == 4) {
                synchronized(standInsByName) { namesByStandIn[bytes.toInt()] }?.let { return it }
            }
            return host
        }

        /** The bytes of an IPv4 or IPv6 address, or null if [host] is a name. Never asks the DNS. */
        internal fun parseIpLiteral(host: String): ByteArray? {
            if (':' in host) {
                val address = host.substringBefore('%')
                if (address.any { it !in "0123456789abcdefABCDEF:." }) return null
                return try {
                    // Java takes whatever starts like this for a literal address.
                    InetAddress.getByName("[$address]").address
                } catch (e: IOException) {
                    null
                }
            }
            val parts = host.split('.')
            if (parts.size != 4 || parts.any { part -> part.length !in 1..3 || part.any { it !in '0'..'9' } }) {
                return null
            }
            val numbers = parts.map { it.toInt() }
            if (numbers.any { it > 255 }) return null
            return ByteArray(4) { numbers[it].toByte() }
        }

        private fun encodeName(host: String): ByteArray {
            val ascii = if (host.all { it.code < 0x80 }) {
                host
            } else {
                try {
                    IDN.toASCII(host)
                } catch (e: IllegalArgumentException) {
                    host
                }
            }
            return ascii.toByteArray(Charsets.UTF_8)
        }

        private fun reasonOf(code: Int): Socks5Exception.Reason = when (code) {
            2 -> Socks5Exception.Reason.NOT_ALLOWED
            // Network unreachable, host unreachable, TTL expired.
            3, 4, 6 -> Socks5Exception.Reason.UNREACHABLE
            5 -> Socks5Exception.Reason.REFUSED
            else -> Socks5Exception.Reason.FAILED
        }

        private fun Int.toBytes(): ByteArray = ByteArray(4) { (this shr (24 - 8 * it)).toByte() }

        private fun ByteArray.toInt(): Int = fold(0) { value, byte -> (value shl 8) or (byte.toInt() and 0xFF) }
    }
}
