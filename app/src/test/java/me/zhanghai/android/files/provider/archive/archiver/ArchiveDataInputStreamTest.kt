/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.DataInputStream
import java.io.IOException
import java.nio.ByteBuffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveDataInputStreamTest {
    private val data = ByteArray(5_000) { (it * 31).toByte() }

    private fun stream(): ArchiveDataInputStream {
        val source = ByteBuffer.wrap(data)
        return ArchiveDataInputStream(ByteBuffer.allocateDirect(700)) { buffer ->
            while (buffer.hasRemaining() && source.hasRemaining()) buffer.put(source.get())
        }
    }

    @Test
    fun aReadGoesWhereItWasAskedAndNoFurther() {
        // It used to start at 0 and fill the whole array, whatever the offset and the length.
        val array = ByteArray(100) { 7 }
        assertEquals(20, stream().read(array, 30, 20))
        assertTrue(array.take(30).all { it == 7.toByte() })
        assertArrayEquals(data.copyOf(20), array.copyOfRange(30, 50))
        assertTrue(array.drop(50).all { it == 7.toByte() })
        assertEquals(0, stream().read(array, 30, 0))
    }

    @Test
    fun readingFullyInPiecesGivesTheSameBytes() {
        val all = ByteArray(data.size)
        DataInputStream(stream()).readFully(all)
        assertArrayEquals(data, all)
        assertArrayEquals(data, stream().readBytes())
    }

    @Test
    fun singleBytesAreUnsignedAndEnd() {
        val stream = stream()
        for (byte in data) assertEquals(byte.toInt() and 0xFF, stream.read())
        assertEquals(-1, stream.read())
        assertEquals(-1, stream.read(ByteArray(4), 0, 4))
    }

    @Test
    fun aFailedReadLeavesNoOldBytes() {
        val stream = ArchiveDataInputStream(ByteBuffer.allocateDirect(8)) { throw IOException("damaged") }
        assertThrows(IOException::class.java) { stream.read() }
        assertThrows(IOException::class.java) { stream.read(ByteArray(8), 0, 8) }
    }

    @Test
    fun threeGigabytesAskEightTimesLessOften() {
        val readAhead = ReadAhead()
        var left = 3L shl 30
        var calls = 0
        while (left > 0) {
            left -= readAhead.next()
            calls++
        }
        assertTrue("$calls calls", calls < 393_216 / 7)
        // After a jump a header is read again without 64 KB for each file of the listing.
        readAhead.onJump()
        assertEquals(ReadAhead.MIN_SIZE, readAhead.next())
        assertEquals(ReadAhead.MIN_SIZE * 2, readAhead.next())
    }
}
