package me.zhanghai.android.files.util

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.Charset

class LineEndingsTest {
    @Test
    fun everyLineEndingBecomesLf() {
        assertEquals("a\nb\nc\n\nd", String(LineEndings.toLf("a\r\nb\rc\n\r\nd".toByteArray())))
        assertEquals("\n\n\n", String(LineEndings.toLf("\r\r\n\r".toByteArray())))
    }

    @Test
    fun otherEncodingsKeepTheirBytes() {
        for ((name, text) in listOf(
            "GBK" to "echo 你好", "Shift_JIS" to "echo 表示ソ", "ISO-8859-1" to "echo señal",
            "windows-1251" to "echo привет"
        )) {
            val charset = Charset.forName(name)
            assertArrayEquals(
                name, "$text\n$text\n".toByteArray(charset),
                LineEndings.toLf("$text\r\n$text\r\n".toByteArray(charset))
            )
        }
    }

    @Test
    fun nothingToChangeReturnsTheSameArray() {
        val lf = "a\nb\n".toByteArray()
        assertSame(lf, LineEndings.toLf(lf))
        val binary = byteArrayOf(0x7F, 0x45, 0, 0x0D, 0x0A, 1)
        assertSame(binary, LineEndings.toLf(binary))
        val utf16 = "a\r\nb".toByteArray(Charsets.UTF_16LE)
        assertSame(utf16, LineEndings.toLf(utf16))
    }

    /** Gives [step] bytes in each read: a CR and its LF can come in different ones. */
    private fun slow(bytes: ByteArray, step: Int) = object : InputStream() {
        private val source = ByteArrayInputStream(bytes)
        override fun read(): Int = source.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = source.read(b, off, minOf(len, step))
    }

    @Test
    fun aStreamIsConvertedAsAnArray() {
        for (text in listOf("a\r\nb\rc\n\r\nd", "\r\r\n\r", "a\nb\n", "", "\r\n\r\n", "\n\r")) {
            val bytes = text.toByteArray()
            for (step in 1..3) {
                val output = ByteArrayOutputStream()
                val size = LineEndings.toLf(slow(bytes, step), output)
                assertArrayEquals(LineEndings.toLf(bytes), output.toByteArray())
                assertEquals(output.size().toLong(), size)
            }
        }
    }

    @Test
    fun onlyTextWithCrIsRewritten() {
        assertTrue(LineEndings.needsLf(slow("a\r\nb".toByteArray(), 1)))
        assertFalse(LineEndings.needsLf(slow("a\nb".toByteArray(), 1)))
        // A script with a binary glued to its end: the NUL can be long after the first CR.
        assertFalse(LineEndings.needsLf(slow("a\r\nb".toByteArray() + ByteArray(200_000) { 1 } + byteArrayOf(0), 4096)))
    }

    @Test
    fun aHugeFileIsConvertedByPieces() {
        // 21 MB made while it is read, written nowhere: only the buffers are in memory.
        val line = ("x".repeat(303) + "\r\n").toByteArray()
        val total = line.size * 72_008L
        val input = object : InputStream() {
            private var position = 0L
            override fun read(): Int = if (position == total) -1 else line[(position++ % line.size).toInt()].toInt()
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position == total) return -1
                val count = minOf(len.toLong(), total - position).toInt()
                for (i in 0..<count) b[off + i] = line[(position++ % line.size).toInt()]
                return count
            }
        }
        var written = 0L
        var largest = 0
        val output = object : OutputStream() {
            override fun write(b: Int) { written++ }
            override fun write(b: ByteArray, off: Int, len: Int) {
                written += len
                largest = maxOf(largest, len)
            }
        }
        assertEquals(total - 72_008, LineEndings.toLf(input, output))
        assertEquals(total - 72_008, written)
        assertTrue(largest <= 64 * 1024)
    }

    @Test
    fun crlfIsFoundInBytes() {
        assertTrue(LineEndings.hasCrlf("a\r\nb".toByteArray()))
        assertFalse(LineEndings.hasCrlf("a\n\rb".toByteArray()))
        assertFalse(LineEndings.hasCrlf(ByteArray(0)))
    }

    @Test
    fun linesAreCountedAcrossReads() {
        // One byte per read: the CR and the LF of a pair never come together.
        val slow = object : InputStream() {
            private val source = ByteArrayInputStream("a\r\nb\nc".toByteArray())
            override fun read(): Int = source.read()
            override fun read(b: ByteArray, off: Int, len: Int): Int = source.read(b, off, 1)
        }
        val summary = LineEndings.summarize(slow)
        assertEquals(2, summary.lineCount)
        assertTrue(summary.hasCrlf)
        val single = LineEndings.summarize("one line".byteInputStream())
        assertEquals(1, single.lineCount)
        assertFalse(single.hasCrlf)
        assertEquals(0, LineEndings.summarize("".byteInputStream()).lineCount)
    }
}
