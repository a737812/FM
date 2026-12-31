/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java8.nio.channels.SeekableByteChannel
import java.io.Closeable
import java.io.IOException
import java.nio.ByteBuffer

/** The most a [BoundedChannelReader] reads from its channel, and for how long. */
data class ChannelReadLimits(val maxBytes: Long, val maxMillis: Long) {
    companion object {
        val NONE = ChannelReadLimits(Long.MAX_VALUE, Long.MAX_VALUE)

        /**
         * A thumbnail needs the index of the video and one key frame. A damaged file, or one
         * without an index, would otherwise be read whole through the root or Shizuku service.
         */
        val THUMBNAIL = ChannelReadLimits(maxBytes = 64L * 1024 * 1024, maxMillis = 15_000)
    }
}

/**
 * Random access reads of a [channel] for Android's media code, which asks for a few KB at a time.
 * On a file of the root or Shizuku service each of those is two binder calls, so reads smaller than
 * [windowBytes] are served from one window of that size (0: every read goes to the channel).
 *
 * Past [limits], or when [isActive] says that nobody waits for the result (the row scrolled away),
 * reads fail and the media code gives up. Closing it closes the channel, once.
 */
class BoundedChannelReader(
    private val channel: SeekableByteChannel,
    private val limits: ChannelReadLimits = ChannelReadLimits.NONE,
    private val windowBytes: Int = 0,
    private val isActive: () -> Boolean = { true },
    private val nanoTime: () -> Long = System::nanoTime
) : Closeable {
    private val startNanos = nanoTime()
    private var bytesRead = 0L
    private var channelPosition = POSITION_UNKNOWN
    private var knownSize = -1L

    private var window: ByteArray? = null
    private var windowStart = 0L
    private var windowLength = 0

    private var isClosed = false

    @Synchronized
    @Throws(IOException::class)
    fun size(): Long {
        ensureOpen()
        if (knownSize < 0) {
            knownSize = channel.size()
        }
        return knownSize
    }

    /** As many bytes as there are up to [length], or -1 at the end of the file. */
    @Synchronized
    @Throws(IOException::class)
    fun readAt(position: Long, buffer: ByteArray, offset: Int, length: Int): Int {
        ensureOpen()
        if (position < 0) {
            throw IOException("Negative position $position")
        }
        if (offset < 0 || length < 0 || length > buffer.size - offset) {
            throw IndexOutOfBoundsException("offset=$offset length=$length size=${buffer.size}")
        }
        if (length == 0) {
            return 0
        }
        var copied = 0
        while (copied < length) {
            val from = position + copied
            val wanted = length - copied
            val cached = copyFromWindow(from, buffer, offset + copied, wanted)
            if (cached > 0) {
                copied += cached
            } else if (wanted >= windowBytes) {
                val read = readChannel(from, buffer, offset + copied, wanted)
                if (read <= 0) {
                    break
                }
                copied += read
            } else if (!fillWindow(from)) {
                break
            }
        }
        return if (copied > 0) copied else -1
    }

    private fun copyFromWindow(from: Long, buffer: ByteArray, offset: Int, wanted: Int): Int {
        val bytes = window ?: return 0
        if (from < windowStart || from >= windowStart + windowLength) {
            return 0
        }
        val start = (from - windowStart).toInt()
        val size = minOf(wanted, windowLength - start)
        bytes.copyInto(buffer, offset, start, start + size)
        return size
    }

    private fun fillWindow(from: Long): Boolean {
        val bytes = window ?: ByteArray(windowBytes).also { window = it }
        windowLength = 0
        val read = readChannel(from, bytes, 0, bytes.size)
        if (read <= 0) {
            return false
        }
        windowStart = from
        windowLength = read
        return true
    }

    private fun readChannel(from: Long, buffer: ByteArray, offset: Int, wanted: Int): Int {
        if (!isActive()) {
            throw IOException("Cancelled")
        }
        val left = limits.maxBytes - bytesRead
        if (left <= 0) {
            throw IOException("Read more than ${limits.maxBytes} bytes")
        }
        if ((nanoTime() - startNanos) / 1_000_000 >= limits.maxMillis) {
            throw IOException("Read for more than ${limits.maxMillis} ms")
        }
        val isPositioned = channelPosition == from
        // Unknown until the calls below succeed.
        channelPosition = POSITION_UNKNOWN
        if (!isPositioned) {
            channel.position(from)
        }
        val size = minOf(wanted.toLong(), left).toInt()
        val read = channel.read(ByteBuffer.wrap(buffer, offset, size))
        channelPosition = from + read.coerceAtLeast(0)
        if (read > 0) {
            bytesRead += read
        }
        return read
    }

    private fun ensureOpen() {
        if (isClosed) {
            throw IOException("Closed")
        }
    }

    @Synchronized
    @Throws(IOException::class)
    override fun close() {
        if (isClosed) {
            return
        }
        isClosed = true
        window = null
        windowLength = 0
        channel.close()
    }

    companion object {
        private const val POSITION_UNKNOWN = -1L
    }
}

/**
 * Uses the file opened by this process, or [fallback] when it cannot be *opened* here: the folders
 * of other apps in Android/data and everything else that only root or Shizuku can read. Trying is
 * the only reliable test, and the kind of error says nothing: Android 11+ may answer "no such file"
 * for a file of Android/data that the list, read through Shizuku, does show.
 *
 * A file that opens but cannot be decoded fails as it is: reading it another way changes nothing.
 */
@Throws(IOException::class)
inline fun <S : Closeable, R> useDirectlyOrElse(
    open: () -> S,
    useDirectly: (S) -> R,
    fallback: (IOException) -> R
): R {
    val source = try {
        open()
    } catch (e: IOException) {
        return fallback(e)
    }
    return source.use { useDirectly(it) }
}
