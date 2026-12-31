/*
 * Copyright (c) 2022 Hai Zhang <dreaming.in.code.zh@gmail.com>
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.ftp.client

import java8.nio.file.Path as Java8Path
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import java.util.WeakHashMap
import java8.nio.channels.SeekableByteChannel
import me.zhanghai.android.files.provider.common.DelegateInputStream
import me.zhanghai.android.files.provider.common.DelegateOutputStream
import me.zhanghai.android.files.provider.common.LocalWatchService
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedOutputStream
import me.zhanghai.android.files.provider.common.NotifyEntryModifiedSeekableByteChannel
import me.zhanghai.android.files.terminal.remote.RemoteProxy
import org.apache.commons.net.ftp.FTPClient
import org.apache.commons.net.ftp.FTPClientConfig
import org.apache.commons.net.ftp.FTPCmd
import org.apache.commons.net.ftp.FTPFile
import org.apache.commons.net.ftp.FTPReply
import org.apache.commons.net.ftp.FTPSClient

object Client {
    // Lazy: building a DateTimeFormatter loads java.time and its locale data (~40 ms), and this
    // object is touched at every start-up to set its authenticator, FTP used or not.
    private val TIMESTAMP_FORMATTER by lazy {
        DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT)
            .withChronology(IsoChronology.INSTANCE)
            .withZone(ZoneOffset.UTC)
    }

    private val TIMEOUTS = FtpTimeouts()

    @Volatile
    lateinit var authenticator: Authenticator

    private val clientPool = mutableMapOf<Authority, MutableList<FTPClient>>()

    /** [RemoteProxy.version] when each client was created. */
    private val proxyVersions = WeakHashMap<FTPClient, Int>()

    private val encodings = FtpEncodings()

    private val directoryFilesCache = Collections.synchronizedMap(WeakHashMap<Path, FTPFile>())

    /** A client that can take this path. */
    @Throws(IOException::class)
    private fun acquireClient(path: Path): FTPClient {
        prepareEncoding(path)
        return acquireClient(path.authority)
    }

    @Throws(IOException::class)
    private fun acquireClient(authority: Authority): FTPClient {
        while (true) {
            val client = acquireClientUnchecked(authority) ?: break
            if (!client.isConnected) {
                client.disconnect()
                continue
            }
            // It was in use when the encoding of the server was found out.
            if (client.controlEncoding != encodings.getEffective(authority)) {
                client.disconnectQuietly()
                continue
            }
            // Nor does it go the way that the user wants now.
            if (synchronized(proxyVersions) { proxyVersions[client] } != RemoteProxy.version) {
                client.disconnectQuietly()
                continue
            }
            if (!client.isStillAlive(TIMEOUTS)) {
                client.disconnectQuietly()
                continue
            }
            return client
        }
        return createClient(authority)
    }

    private fun acquireClientUnchecked(authority: Authority): FTPClient? =
        synchronized(clientPool) {
            val pooledClients = clientPool[authority] ?: return null
            pooledClients.removeLastOrNull().also {
                if (pooledClients.isEmpty()) {
                    clientPool -= authority
                }
            }
        }

    @Throws(IOException::class)
    private fun createClient(authority: Authority): FTPClient {
        val password = authenticator.getPassword(authority)
            ?: throw IOException("No password found for $authority")
        val encoding = encodings.getEffective(authority)
        val proxyVersion = RemoteProxy.version
        val socks = RemoteProxy.socketFactoryFor(authority.host)
        return authority.protocol.createClient().apply {
            synchronized(proxyVersions) { proxyVersions[this] = proxyVersion }
            configure(FTPClientConfig(""))
            // This has to be set before connect().
            controlEncoding = encoding
            listHiddenFiles = true
            setTimeouts(TIMEOUTS)
            try {
                connectThrough(socks, authority.host, authority.port)
                if (!FTPReply.isPositiveCompletion(replyCode)) {
                    throwNegativeReplyCodeException()
                }
                if (!login(authority.username, password)) {
                    throwNegativeReplyCodeException()
                }
            } catch (e: IOException) {
                disconnectQuietly()
                throw onOperationFailed(e)
            } catch (t: Throwable) {
                disconnectQuietly()
                throw t
            }
            // This has to be called after connect() despite being entirely local.
            // In active mode the server connects to us, which it can't do through a proxy.
            if (authority.mode == Mode.PASSIVE || socks != null) {
                enterLocalPassiveMode()
            }
            try {
                if (this is FTPSClient) {
                    // @see https://datatracker.ietf.org/doc/html/rfc4217#section-9
                    execPBSZ(0)
                    execPROT("P")
                    // execPROT() has just replaced the socket factory.
                    socks?.let { setSocketFactory(FtpsDataSocketFactory(it, authority.host)) }
                }
                if (FtpEncodings.isUtf8(encoding)) {
                    encodings.setUtf8Enabled(authority, negotiateUtf8())
                }
                if (!setFileType(FTPClient.BINARY_FILE_TYPE)) {
                    throwNegativeReplyCodeException()
                }
            } catch (e: IOException) {
                throw onOperationFailed(e).also { closeClient(this) }
            } catch (t: Throwable) {
                closeClient(this)
                throw t
            }
        }
    }

    private fun releaseClient(authority: Authority, client: FTPClient) {
        if (!client.isConnected) {
            client.disconnect()
            return
        }
        // FIXME: Disconnect clients based on time.
        if (false) {
            closeClient(client)
            return
        }
        synchronized(clientPool) {
            clientPool.getOrPut(authority) { mutableListOf() } += client
        }
    }

    private fun closeClient(client: FTPClient) {
        if (client.isConnected) {
            try {
                client.logout()
            } catch (e: IOException) {
                e.printStackTrace()
            }
        }
        client.disconnectQuietly()
    }

    private inline fun <R> useClient(authority: Authority, block: (FTPClient) -> R): R {
        val client = acquireClient(authority)
        try {
            return block(client)
        } catch (e: IOException) {
            throw client.onOperationFailed(e)
        } finally {
            releaseClient(authority, client)
        }
    }

    private inline fun <R> useClient(path: Path, block: (FTPClient) -> R): R {
        prepareEncoding(path)
        return useClient(path.authority, block)
    }

    /**
     * Finds out the encoding of the server before sending a path that depends on it, such as a
     * bookmark opened before any listing.
     */
    @Throws(IOException::class)
    private fun prepareEncoding(path: Path) {
        val authority = path.authority
        val remotePath = path.remotePath
        if (encodings.needsProbe(authority, remotePath)) {
            detectEncoding(authority, remotePath.deepestAsciiDirectory())
        }
    }

    /**
     * Looks at the bytes of a listing, and if they aren't UTF-8 makes every connection from now on
     * use the encoding that they are in. Does nothing if the encoding isn't up to us.
     */
    @Throws(IOException::class)
    private fun detectEncoding(authority: Authority, remoteDirectory: String) {
        val lines = useClient(authority) { client ->
            // Connecting may have just told that the server does use UTF-8.
            if (encodings.canDetect(authority)) client.listRawLinesCompat(remoteDirectory) else null
        } ?: return
        val encoding = FtpEncodingDetector.detect(lines) ?: return
        if (FtpEncodings.isUtf8(encoding)) {
            encodings.setUtf8Seen(authority)
            return
        }
        encodings.setDetected(authority, encoding)
        // The encoding of a connection can't be changed once it's open. Closing the old ones first
        // matters to servers that only allow a few per user.
        synchronized(clientPool) { clientPool.remove(authority) }
            ?.forEach { it.disconnectQuietly() }
    }

    @Throws(IOException::class)
    fun createDirectory(path: Path) {
        useClient(path) { client ->
            if (!client.makeDirectory(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(IOException::class)
    fun createFile(path: Path) {
        storeFile(path).close()
        LocalWatchService.onEntryCreated(path as Java8Path)
    }

    @Throws(IOException::class)
    fun delete(path: Path) {
        val file = listFile(path, true)
        delete(path, file.isDirectory)
    }

    @Throws(IOException::class)
    fun delete(path: Path, isDirectory: Boolean) {
        if (isDirectory) {
            deleteDirectory(path)
        } else {
            deleteFile(path)
        }
    }

    @Throws(IOException::class)
    fun deleteFile(path: Path) {
        useClient(path) { client ->
            if (!client.deleteFile(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        directoryFilesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(IOException::class)
    fun deleteDirectory(path: Path) {
        useClient(path) { client ->
            if (!client.removeDirectory(path.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        directoryFilesCache -= path
        LocalWatchService.onEntryDeleted(path as Java8Path)
    }

    @Throws(IOException::class)
    fun renameFile(source: Path, target: Path) {
        if (source.authority != target.authority) {
            throw IOException("Paths aren't on the same authority")
        }
        prepareEncoding(target)
        useClient(source) { client ->
            if (!client.rename(source.remotePath, target.remotePath)) {
                client.throwNegativeReplyCodeException()
            }
        }
        directoryFilesCache -= source
        directoryFilesCache -= target
        LocalWatchService.onEntryDeleted(source as Java8Path)
        LocalWatchService.onEntryCreated(target as Java8Path)
    }

    @Throws(IOException::class)
    fun retrieveFile(path: Path): InputStream {
        val authority = path.authority
        val client = acquireClient(path)
        val inputStream = try {
            client.retrieveFileStream(path.remotePath) ?: client.throwNegativeReplyCodeException()
        } catch (e: IOException) {
            throw client.onOperationFailed(e).also { releaseClient(authority, client) }
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        return CompletePendingCommandInputStream(inputStream, authority, client)
    }

    @Throws(IOException::class)
    fun listDirectory(path: Path): List<Path> {
        val authority = path.authority
        prepareEncoding(path)
        val encoding = encodings.getEffective(authority)
        var files = listDirectoryFiles(path)
        if (files.any { it.isGarbled }) {
            detectEncoding(authority, path.remotePath)
            if (encodings.getEffective(authority) != encoding) {
                files = listDirectoryFiles(path)
            }
        } else if (FtpEncodings.isUtf8(encoding) && files.any { !it.name.isAscii() }) {
            encodings.setUtf8Seen(authority)
        }
        return files.mapNotNull { file ->
            if (file.name == "." || file.name == "..") {
                return@mapNotNull null
            }
            path.resolve(file.name).also { directoryFilesCache[it] = file }
        }
    }

    @Throws(IOException::class)
    private fun listDirectoryFiles(path: Path): Array<FTPFile> =
        useClient(path) { client ->
            client.mlistDirCompat(path.remotePath) ?: client.throwNegativeReplyCodeException()
        }

    @Throws(IOException::class)
    fun listFileOrNull(path: Path, noFollowLinks: Boolean): FTPFile? =
        try {
            listFile(path, noFollowLinks)
        } catch (e: NegativeReplyCodeException) {
            null
        }

    @Throws(IOException::class)
    fun listFile(path: Path, noFollowLinks: Boolean): FTPFile {
        val file = listFileNoFollowLinks(path, noFollowLinks)
        if (!file.isSymbolicLink || noFollowLinks) {
            return file
        }
        val targetString = file.link ?: throw IOException("FTPFile.getLink() returned null: $file")
        val target = path.resolve(targetString)
        return listFileNoFollowLinks(target, false)
    }

    @Throws(IOException::class)
    private fun listFileNoFollowLinks(path: Path, preserveCacheForSymbolicLink: Boolean): FTPFile {
        synchronized(directoryFilesCache) {
            directoryFilesCache[path]?.let {
                if (!(it.isSymbolicLink && preserveCacheForSymbolicLink)) {
                    directoryFilesCache -= path
                }
                return it
            }
        }
        useClient(path) { client ->
            return client.mlistFileCompat(path.remotePath)
                ?: client.throwNegativeReplyCodeException()
        }
    }

    @Throws(IOException::class)
    fun openByteChannel(path: Path, isAppend: Boolean): SeekableByteChannel {
        val authority = path.authority
        val client = acquireClient(path)
        val canRestart = try {
            client.hasFeature(FTPCmd.REST)
        } catch (e: IOException) {
            throw client.onOperationFailed(e).also { releaseClient(authority, client) }
        }
        if (!canRestart) {
            releaseClient(authority, client)
            throw IOException("Missing feature ${FTPCmd.REST.command}")
        }
        return NotifyEntryModifiedSeekableByteChannel(
            FileByteChannel(
                client, { releaseClient(authority, client) }, path.remotePath, isAppend
            ), path as Java8Path
        )
    }

    @Throws(IOException::class)
    fun setLastModifiedTime(path: Path, lastModifiedTime: Instant) {
        val lastModifiedTimeString = TIMESTAMP_FORMATTER.format(lastModifiedTime)
        useClient(path) { client ->
            if (!client.setModificationTimeCompat(path.remotePath, lastModifiedTimeString)) {
                client.throwNegativeReplyCodeException()
            }
        }
        LocalWatchService.onEntryModified(path as Java8Path)
    }

    @Throws(IOException::class)
    fun storeFile(path: Path): OutputStream {
        val authority = path.authority
        val client = acquireClient(path)
        val outputStream = try {
            client.storeFileStream(path.remotePath) ?: client.throwNegativeReplyCodeException()
        } catch (e: IOException) {
            throw client.onOperationFailed(e).also { releaseClient(authority, client) }
        } catch (t: Throwable) {
            releaseClient(authority, client)
            throw t
        }
        return NotifyEntryModifiedOutputStream(
            CompletePendingCommandOutputStream(outputStream, authority, client), path as Java8Path
        )
    }

    interface Path {
        val authority: Authority
        val remotePath: String
        fun resolve(other: String): Path
    }

    private class CompletePendingCommandInputStream(
        inputStream: InputStream,
        private val authority: Authority,
        private val client: FTPClient
    ) : DelegateInputStream(inputStream) {
        private var isClosed = false

        @Throws(IOException::class)
        override fun read(): Int = failing { super.read() }

        @Throws(IOException::class)
        override fun read(b: ByteArray): Int = failing { super.read(b) }

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int =
            failing { super.read(b, off, len) }

        @Throws(IOException::class)
        override fun skip(n: Long): Long = failing { super.skip(n) }

        private inline fun <R> failing(block: () -> R): R =
            try {
                block()
            } catch (e: IOException) {
                throw client.onOperationFailed(e)
            }

        @Throws(IOException::class)
        override fun close() {
            // Closing twice must not put the connection in the pool twice, or two operations would
            // share it.
            if (isClosed) return
            isClosed = true
            try {
                super.close()
                // Not connected anymore if reading failed: there is no reply to wait for.
                if (client.isConnected && !client.completePendingCommand()) {
                    // We may close the input stream before the file is fully read (may happen when
                    // decoding images) and it will result in an error reported here, but that's
                    // totally fine.
                    client.createNegativeReplyCodeException().printStackTrace()
                }
            } catch (e: IOException) {
                throw client.onOperationFailed(e)
            } finally {
                releaseClient(authority, client)
            }
        }
    }

    private class CompletePendingCommandOutputStream(
        outputStream: OutputStream,
        private val authority: Authority,
        private val client: FTPClient
    ) : DelegateOutputStream(outputStream) {
        private var isClosed = false

        @Throws(IOException::class)
        override fun close() {
            if (isClosed) return
            isClosed = true
            try {
                super.close()
                if (!client.completePendingCommand()) {
                    client.throwNegativeReplyCodeException()
                }
            } catch (e: IOException) {
                throw client.onOperationFailed(e)
            } finally {
                releaseClient(authority, client)
            }
        }
    }
}
