/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import me.zhanghai.android.files.terminal.remote.Socks5SocketFactory
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.util.TrustManagerUtils
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * Connects through [socks] if there is one. The data connections go to the address that the control
 * connection says it is connected to, which [socks] turns back into the name of the server.
 */
@Throws(IOException::class)
internal fun FTPClient.connectThrough(socks: Socks5SocketFactory?, host: String, port: Int) {
    if (socks == null) {
        connect(host, port)
    } else {
        setSocketFactory(socks)
        connect(Socks5SocketFactory.addressOf(host), port)
    }
}

/**
 * Sockets of the data connections of FTPS through a proxy: TLS on top of those of [socks].
 *
 * After PROT P commons-net opens the data connections with a factory of its own, which knows of no
 * proxy. The certificate gets the same check as with that one.
 */
internal class FtpsDataSocketFactory(
    private val socks: SocketFactory,
    private val serverName: String
) : SocketFactory() {
    private val sslSocketFactory: SSLSocketFactory by lazy {
        SSLContext.getInstance("TLS").apply {
            init(null, arrayOf(TrustManagerUtils.getValidateServerCertificateTrustManager()), null)
        }.socketFactory
    }

    override fun createSocket(): Socket = DataSocket(socks.createSocket())

    override fun createSocket(host: String, port: Int): Socket = DataSocket(socks.createSocket(host, port))

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket =
        DataSocket(socks.createSocket(host, port, localHost, localPort))

    override fun createSocket(host: InetAddress, port: Int): Socket = DataSocket(socks.createSocket(host, port))

    override fun createSocket(address: InetAddress, port: Int, localAddress: InetAddress, localPort: Int): Socket =
        DataSocket(socks.createSocket(address, port, localAddress, localPort))

    /**
     * Connects like [raw] and starts TLS when its streams are asked for: FTP servers only begin the
     * handshake after the command that uses the connection, which is sent once it is open.
     */
    private inner class DataSocket(private val raw: Socket) : Socket() {
        private var tls: SSLSocket? = null

        @Synchronized
        private fun startTls(): SSLSocket =
            tls ?: (sslSocketFactory.createSocket(raw, serverName, raw.port, true) as SSLSocket).also {
                it.useClientMode = true
                it.startHandshake()
                tls = it
            }

        override fun getInputStream(): InputStream = startTls().inputStream

        override fun getOutputStream(): OutputStream = startTls().outputStream

        /** Closing the TLS one also tells the server that this is the end of the file. */
        @Synchronized
        override fun close() {
            (tls ?: raw).close()
        }

        override fun connect(endpoint: SocketAddress) {
            raw.connect(endpoint)
        }

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            raw.connect(endpoint, timeout)
        }

        override fun bind(bindpoint: SocketAddress?) {
            raw.bind(bindpoint)
        }

        override fun getInetAddress(): InetAddress? = raw.inetAddress

        override fun getPort(): Int = raw.port

        override fun getLocalAddress(): InetAddress? = raw.localAddress

        override fun getLocalPort(): Int = raw.localPort

        override fun isConnected(): Boolean = raw.isConnected

        override fun isBound(): Boolean = raw.isBound

        override fun isClosed(): Boolean = raw.isClosed

        override fun getSoTimeout(): Int = raw.soTimeout

        override fun setSoTimeout(timeout: Int) {
            raw.soTimeout = timeout
        }

        override fun setSendBufferSize(size: Int) {
            raw.sendBufferSize = size
        }

        override fun setReceiveBufferSize(size: Int) {
            raw.receiveBufferSize = size
        }
    }
}
