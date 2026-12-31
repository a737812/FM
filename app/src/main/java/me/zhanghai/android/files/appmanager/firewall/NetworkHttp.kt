/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** The person chose that nothing here uses the network. */
class OfflineModeException : IOException("Offline mode")

/** Reads from the network, always encrypted and with an end to how much and for how long. Blocking. */
internal object NetworkHttp {
    private const val MAX_REDIRECTS = 5

    /**
     * [headers] may have a key, so they go only to the computer of [address] and not to where it sends.
     * [onRead] gets the bytes that came until now, and throwing from it stops everything.
     */
    fun <T> get(
        address: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int,
        totalMs: Long,
        maxBytes: Long,
        onRead: (Long) -> Unit = {},
        read: (InputStream) -> T
    ): T {
        val end = System.nanoTime() + totalMs * 1_000_000
        val first = URL(address)
        var url = first
        for (i in 0..MAX_REDIRECTS) {
            if (url.protocol != "https") throw IOException("Not encrypted: ${url.host}")
            val connection = url.openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = timeoutMs
                connection.readTimeout = timeoutMs
                connection.setRequestProperty("User-Agent", "OpenManager")
                if (url.host == first.host) headers.forEach { (name, value) -> connection.setRequestProperty(name, value) }
                val code = connection.responseCode
                if (code in REDIRECTS) {
                    url = URL(url, connection.getHeaderField("Location") ?: throw IOException("HTTP $code to nowhere"))
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code")
                return LimitedStream(connection.inputStream, maxBytes, end, onRead).use(read)
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("Too many redirects")
    }

    private val REDIRECTS = setOf(301, 302, 303, 307, 308)

    private class LimitedStream(
        input: InputStream, private val maxBytes: Long, private val end: Long, private val onRead: (Long) -> Unit
    ) : FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int = super.read().also { if (it >= 0) add(1) }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
            super.read(buffer, offset, length).also { if (it > 0) add(it) }

        private fun add(bytes: Int) {
            count += bytes
            if (count > maxBytes) throw IOException("More than $maxBytes bytes")
            if (System.nanoTime() - end > 0) throw IOException("It takes too long")
            onRead(count)
        }
    }
}
