/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CancellationException

/** Swiping through a solid 7z must not unpack it from its beginning for every page (TG #1265). */
class ForwardEntryReaderTest {
    private var opened = 0
    private var closed = 0
    private var moves = 0
    private var damaged: String? = null

    private inner class Pages(private val names: List<String>) : ForwardEntryReader.Source {
        private var index = -1

        override fun next(): String? {
            moves++
            val name = names.getOrNull(++index)
            if (name != null && name == damaged) throw IOException("damaged")
            return name
        }

        override fun data(): InputStream = names[index].byteInputStream()

        override fun close() {
            closed++
        }
    }

    private val names = (1..100).map { "page%03d.jpg".format(it) }
    private val reader = ForwardEntryReader { opened++; Pages(names) }

    private fun read(name: String): String? =
        reader.open(name) { true }?.use { it.readBytes().decodeToString() }

    @Test
    fun pagesInOrderAreReadInOnePass() {
        for (name in names) assertEquals(name, read(name))
        assertEquals(1, opened)
        assertEquals(100, moves)
    }

    @Test
    fun goingBackStartsAgainOnce() {
        read("page050.jpg")
        assertEquals("page049.jpg", read("page049.jpg"))
        assertEquals("page051.jpg", read("page051.jpg"))
        assertEquals(2, opened)
        assertEquals(1, closed)
        assertEquals(50 + 51, moves)
    }

    @Test
    fun aPageThatIsNotThereIsNull() {
        assertNull(read("other.jpg"))
        assertEquals(opened, closed)
        assertEquals("page001.jpg", read("page001.jpg"))
    }

    @Test
    fun aCancelledPageKeepsThePlace() {
        read("page010.jpg")
        var left = 5
        val result = runCatching { reader.open("page090.jpg") { left-- > 0 } }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(0, closed)
        assertEquals("page020.jpg", read("page020.jpg"))
        assertEquals(1, opened)
        assertEquals(20, moves)
    }

    @Test
    fun aDamagedArchiveIsClosedAndCanBeTriedAgain() {
        damaged = "page030.jpg"
        assertTrue(runCatching { read("page040.jpg") }.exceptionOrNull() is IOException)
        assertEquals(1, closed)
        assertEquals("page020.jpg", read("page020.jpg"))
        assertEquals(2, opened)
    }

    @Test
    fun closingTwiceClosesOnce() {
        read("page001.jpg")
        reader.close()
        reader.close()
        assertEquals(1, closed)
    }
}
