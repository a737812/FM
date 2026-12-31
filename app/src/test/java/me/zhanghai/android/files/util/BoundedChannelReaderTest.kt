/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java8.nio.channels.SeekableByteChannel
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.Closeable
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.ByteBuffer

/** Thumbnails of files only root or Shizuku can read (Telegram #1288, #1290). */
class BoundedChannelReaderTest {
    /** Like the channel of the root or Shizuku service: at most [maxPerRead] bytes each time. */
    private class FakeChannel(
        private val bytes: ByteArray,
        private val maxPerRead: Int = Int.MAX_VALUE
    ) : SeekableByteChannel {
        private var position = 0L
        var reads = 0
        var seeks = 0
        var closes = 0
        var bytesGiven = 0L
        var failNextRead = false

        override fun read(destination: ByteBuffer): Int {
            reads++
            if (failNextRead) {
                failNextRead = false
                // The position is now anywhere.
                position = 1
                throw IOException("Service died")
            }
            if (position >= bytes.size) return -1
            val size = minOf(destination.remaining(), maxPerRead, bytes.size - position.toInt())
            destination.put(bytes, position.toInt(), size)
            position += size
            bytesGiven += size
            return size
        }

        override fun position(): Long = position

        override fun position(newPosition: Long): SeekableByteChannel {
            seeks++
            position = newPosition
            return this
        }

        override fun size(): Long = bytes.size.toLong()
        override fun write(source: ByteBuffer): Int = throw UnsupportedOperationException()
        override fun truncate(size: Long): SeekableByteChannel = throw UnsupportedOperationException()
        override fun isOpen(): Boolean = closes == 0
        override fun close() {
            closes++
        }
    }

    private val data = ByteArray(300_000) { (it * 31 + it / 251).toByte() }

    private fun BoundedChannelReader.read(position: Int, size: Int): ByteArray {
        val buffer = ByteArray(size + 2)
        val read = readAt(position.toLong(), buffer, 1, size)
        // Nothing outside what was asked for.
        assertEquals(0, buffer.first().toInt())
        assertEquals(0, buffer.last().toInt())
        return buffer.copyOfRange(1, 1 + read.coerceAtLeast(0))
    }

    @Test
    fun readsTheSameBytesWithAndWithoutWindow() {
        for (windowBytes in listOf(0, 1000, 64 * 1024)) {
            val reader = BoundedChannelReader(FakeChannel(data, 7_000), windowBytes = windowBytes)
            assertEquals(data.size.toLong(), reader.size())
            for ((position, size) in listOf(0 to 10, 5 to 4096, 250_000 to 50_000, 900 to 65_536, 0 to 300_000)) {
                assertArrayEquals(
                    "window=$windowBytes $position+$size",
                    data.copyOfRange(position, position + size), reader.read(position, size)
                )
            }
        }
    }

    @Test
    fun endOfFile() {
        val reader = BoundedChannelReader(FakeChannel(data), windowBytes = 4096)
        // What there is, then the end.
        assertArrayEquals(data.copyOfRange(299_990, 300_000), reader.read(299_990, 100))
        assertEquals(-1, reader.readAt(300_000, ByteArray(10), 0, 10))
        assertEquals(-1, reader.readAt(1_000_000, ByteArray(10_000), 0, 10_000))
        assertEquals(0, reader.readAt(0, ByteArray(10), 0, 0))
    }

    @Test
    fun rejectsWhatDoesNotFitInTheBuffer() {
        val reader = BoundedChannelReader(FakeChannel(data))
        assertThrows(IOException::class.java) { reader.readAt(-1, ByteArray(10), 0, 10) }
        assertThrows(IndexOutOfBoundsException::class.java) { reader.readAt(0, ByteArray(10), 5, 6) }
        assertThrows(IndexOutOfBoundsException::class.java) { reader.readAt(0, ByteArray(10), -1, 5) }
        assertThrows(IndexOutOfBoundsException::class.java) {
            reader.readAt(0, ByteArray(10), 5, Int.MAX_VALUE)
        }
    }

    @Test
    fun smallReadsShareOneBinderCall() {
        val channel = FakeChannel(data)
        val reader = BoundedChannelReader(channel, windowBytes = 64 * 1024)
        for (i in 0 until 32) reader.read(i * 4096, 4096)
        // 128 KB in reads of 4 KB: two windows, the second without a seek.
        assertEquals(2, channel.reads)
        assertEquals(1, channel.seeks)
    }

    @Test
    fun neverReadsPastTheByteLimit() {
        val channel = FakeChannel(data)
        val reader = BoundedChannelReader(channel, ChannelReadLimits(100_000, Long.MAX_VALUE), 64 * 1024)
        assertThrows(IOException::class.java) { reader.read(0, 200_000) }
        assertEquals(100_000L, channel.bytesGiven)
        assertThrows(IOException::class.java) { reader.read(200_000, 10) }
        assertEquals(100_000L, channel.bytesGiven)
    }

    @Test
    fun stopsAfterTheTimeLimitAndWhenNobodyWaits() {
        var now = 5_000_000_000L
        var active = true
        val channel = FakeChannel(data)
        val reader = BoundedChannelReader(
            channel, ChannelReadLimits(Long.MAX_VALUE, 15_000), isActive = { active }, nanoTime = { now }
        )
        now += 14_999L * 1_000_000
        reader.read(0, 10)
        active = false
        assertThrows(IOException::class.java) { reader.read(20, 10) }
        active = true
        reader.read(20, 10)
        now += 1_000_000
        assertThrows(IOException::class.java) { reader.read(40, 10) }
        assertEquals(2, channel.reads)
    }

    @Test
    fun seeksAgainAfterAFailedRead() {
        val channel = FakeChannel(data)
        val reader = BoundedChannelReader(channel, windowBytes = 1000)
        reader.read(0, 1000)
        channel.failNextRead = true
        assertThrows(IOException::class.java) { reader.read(1000, 10) }
        assertArrayEquals(data.copyOfRange(1000, 1010), reader.read(1000, 10))
    }

    @Test
    fun closesTheChannelOnce() {
        val channel = FakeChannel(data)
        val reader = BoundedChannelReader(channel, windowBytes = 1000)
        reader.read(0, 10)
        // The fetcher closes it, and later the media service does too.
        reader.close()
        reader.close()
        assertEquals(1, channel.closes)
        // Nor from the window.
        assertThrows(IOException::class.java) { reader.read(0, 10) }
        assertThrows(IOException::class.java) { reader.size() }
    }

    private class Source : Closeable {
        var isClosed = false
        override fun close() {
            isClosed = true
        }
    }

    @Test
    fun aFileThisProcessCanOpenNeverGoesThroughShizuku() {
        val source = Source()
        val used = useDirectlyOrElse({ source }, { "direct" }, { "privileged" })
        assertEquals("direct", used)
        assertTrue(source.isClosed)
    }

    @Test
    fun aFileThatCannotBeOpenedGoesThroughShizukuWhateverTheError() {
        // Android 11+ may say that a file of Android/data of another app does not exist.
        for (message in listOf("EACCES (Permission denied)", "ENOENT (No such file or directory)")) {
            var error: IOException? = null
            val used = useDirectlyOrElse<Source, String>(
                { throw FileNotFoundException(message) }, { "direct" }, { error = it; "privileged" }
            )
            assertEquals("privileged", used)
            assertEquals(message, error!!.message)
        }
    }

    @Test
    fun aDamagedFileIsNotReadTwice() {
        val source = Source()
        var usedFallback = false
        assertThrows(RuntimeException::class.java) {
            useDirectlyOrElse<Source, Unit>(
                { source }, { throw RuntimeException("setDataSource failed") }, { usedFallback = true }
            )
        }
        assertFalse(usedFallback)
        assertTrue(source.isClosed)
    }

    @Test
    fun thumbnailLimitsAreBounded() {
        assertTrue(ChannelReadLimits.THUMBNAIL.maxBytes in 1..(128L * 1024 * 1024))
        assertTrue(ChannelReadLimits.THUMBNAIL.maxMillis in 1..30_000L)
    }
}
