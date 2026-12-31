/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.nio.file.Files

/** Issue #39: files over 20 MB are edited in parts, and saving one changes only its bytes. */
class LargeTextEditingTest {
    private val directory: File = Files.createTempDirectory("om_large").toFile()

    @After
    fun tearDown() {
        directory.deleteRecursively()
    }

    private fun file(bytes: ByteArray, name: String = "text.txt") = File(directory, name).apply { writeBytes(bytes) }

    /** Reads a part as the editor does, changes it with [edit] and writes it back. */
    private fun editPart(file: File, starts: LongArray, index: Int, charset: Charset, edit: (String) -> String) {
        val size = file.length()
        val end = TextFilePages.partEnd(starts, index, size)
        val bytes = TextFilePages.readPart(file, starts[index], end)
        val (text, isCrlf) = TextEditorViewModel.decodeNormalizingLineEndings(bytes, charset)
        val edited = edit(text).let { if (isCrlf) it.replace("\n", "\r\n") else it }
        TextFilePages.splice(file, starts[index], end, edited.toByteArray(charset), size)
    }

    @Test
    fun aFileOver20MbIsEditedInTheMiddle() {
        val line = "2026-12-30 12:00:00 an ordinary line of a log — ñ\r\n".toByteArray()
        val file = File(directory, "big.log")
        file.outputStream().buffered().use { output ->
            repeat((25 * 1024 * 1024) / line.size) { output.write(line) }
        }
        val size = file.length()
        assertTrue(size > TextEditorViewModel.MAX_FILE_SIZE)
        val starts = TextFilePages.partStarts(file, 1024 * 1024L)
        assertTrue(starts.size > 20)
        val index = starts.size / 2
        editPart(file, starts, index, Charsets.UTF_8) { "EDITED ñ\n$it" }

        val added = "EDITED ñ\r\n".toByteArray()
        assertEquals(size + added.size, file.length())
        RandomAccessFile(file, "r").use { raf ->
            val bytes = ByteArray(added.size + line.size)
            raf.seek(starts[index])
            raf.readFully(bytes)
            assertArrayEquals(added + line, bytes)
            // What was around it.
            val around = ByteArray(line.size)
            raf.seek(starts[index] - line.size)
            raf.readFully(around)
            assertArrayEquals(line, around)
            raf.seek(file.length() - line.size)
            raf.readFully(around)
            assertArrayEquals(line, around)
        }
        assertEquals(listOf("big.log"), directory.list()!!.toList())
    }

    @Test
    fun severalPartsAreSavedOneAfterAnother() {
        val text = (1..4000).joinToString("") { "line $it\n" }
        val file = file(text.toByteArray())
        var starts = TextFilePages.partStarts(file, 4096)
        for (index in listOf(3, 1, 3, starts.size - 1)) {
            val size = file.length()
            editPart(file, starts, index, Charsets.UTF_8) { "[$index]\n$it" }
            starts = TextFilePages.shiftAfter(starts, index, file.length() - size)
        }
        val saved = file.readText()
        assertEquals(text, saved.replace(Regex("\\[\\d+]\\n"), ""))
        assertEquals(4, Regex("\\[\\d+]\\n").findAll(saved).count())
    }

    @Test
    fun aPartOfTheSameLengthIsAlsoWrittenBesideTheFile() {
        val file = file("aaaa\nbbbb\ncccc\n".toByteArray())
        RandomAccessFile(file, "r").use { opened ->
            TextFilePages.splice(file, 5, 9, "XXXX".toByteArray(), 15)
            // Whoever had it open still reads the old file, whole: it was not written over.
            val old = ByteArray(15)
            opened.readFully(old)
            assertEquals("aaaa\nbbbb\ncccc\n", String(old))
        }
        assertEquals("aaaa\nXXXX\ncccc\n", file.readText())
    }

    @Test
    fun aFileThatChangedIsNotWritten() {
        val file = file("aaaa\nbbbb\n".toByteArray())
        for ((start, end, size) in listOf(Triple(5L, 9L, 99L), Triple(5L, 20L, -1L), Triple(6L, 5L, -1L))) {
            try {
                TextFilePages.splice(file, start, end, "x".toByteArray(), size)
                fail("$start-$end of $size was written")
            } catch (_: TextFilePages.FileChangedException) {
            }
        }
        assertEquals("aaaa\nbbbb\n", file.readText())
        assertEquals(listOf("text.txt"), directory.list()!!.toList())
    }

    @Test
    fun aLinkGoesOnBeingALink() {
        val file = file("one\ntwo\n".toByteArray())
        val link = File(directory, "link.txt")
        Files.createSymbolicLink(link.toPath(), file.toPath())
        TextFilePages.splice(link, 0, 3, "ONE!".toByteArray())
        assertTrue(Files.isSymbolicLink(link.toPath()))
        assertEquals("ONE!\ntwo\n", file.readText())
    }

    @Test
    fun utf16IsCutBetweenLinesAndKeepsItsBytes() {
        val text = "\uFEFF" + (1..3000).joinToString("") { "línea $it 漢字 ਊ 🙂\r\n" }
        for (charset in listOf(StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            val bytes = text.toByteArray(charset)
            val file = file(bytes)
            assertFalse(TextFilePages.looksBinary(file))
            assertEquals(charset, TextFilePages.utf16Of(file))
            val starts = TextFilePages.partStarts(file, 4097, charset)
            assertTrue(starts.size > 10)
            val before = TextFilePages.linesBefore(file, starts, charset)
            val parts = starts.indices.map {
                String(TextFilePages.readPart(file, starts[it], TextFilePages.partEnd(starts, it, file.length())), charset)
            }
            assertEquals(text, parts.joinToString(""))
            var lines = 0
            for ((index, part) in parts.withIndex()) {
                assertTrue(part.endsWith("\r\n"))
                assertEquals(lines, before[index])
                lines += part.count { it == '\n' }
            }

            editPart(file, starts, 5, charset) { "ñ\n$it" }
            val at = parts.take(5).sumOf { it.length }
            assertEquals(text.substring(0, at) + "ñ\r\n" + text.substring(at), String(file.readBytes(), charset))
        }
    }

    @Test
    fun aLineWithoutBreaksInUtf16IsNotCutInsideACharacter() {
        val text = "🙂".repeat(60_000)
        val file = file(text.toByteArray(StandardCharsets.UTF_16LE))
        for (partSize in listOf(70_000L, 70_002L, 70_003L)) {
            val starts = TextFilePages.partStarts(file, partSize, StandardCharsets.UTF_16LE)
            assertTrue(starts.size > 1)
            for (start in starts) assertEquals("$start", 0L, start % 4)
        }
    }

    @Test
    fun aRemoteTextIsCopiedAndWrittenBack() {
        val copies = File(directory, "copies")
        val bytes = "a line of text\n".repeat(20_000).toByteArray()
        // The size a server or another app says may be 0.
        for (size in listOf(bytes.size.toLong(), 0L)) {
            val copy = LargeTextCopy.create(copies, size, ByteArrayInputStream(bytes))!!
            assertArrayEquals(bytes, copy.readBytes())
            TextFilePages.splice(copy, 0, 1, "A".toByteArray(), bytes.size.toLong())
            val target = File(directory, "target.txt")
            target.outputStream().use { LargeTextCopy.writeBack(copy, it) }
            assertArrayEquals(copy.readBytes(), target.readBytes())
            assertTrue(target.readText().startsWith("A line"))
            copy.delete()
        }
    }

    @Test
    fun whatCannotBeEditedIsNotCopied() {
        val copies = File(directory, "copies")
        val text = ByteArray(100_000) { 'a'.code.toByte() }
        assertNull(LargeTextCopy.create(copies, 100_000, ByteArrayInputStream(text), maxSize = 50_000))
        assertNull(LargeTextCopy.create(copies, 0, ByteArrayInputStream(text), maxSize = 50_000))
        val binary = ByteArray(100_000) { if (it % 5 == 0) 0 else (it % 251).toByte() }
        assertNull(LargeTextCopy.create(copies, 100_000, ByteArrayInputStream(binary)))
        assertEquals("nothing is left behind", 0, copies.list()!!.size)
    }

    @Test
    fun anOrdinaryFileUpToTheLimitKeepsItsColors() {
        // The 9 MB texts measured with colors and word wrap are under it; the largest ones are not.
        assertTrue(TextEditorFragment.VERY_LARGE_TEXT_CHARS > 9 * 1024 * 1024)
        assertTrue(TextEditorFragment.VERY_LARGE_TEXT_CHARS < TextEditorViewModel.MAX_FILE_SIZE)
    }
}
