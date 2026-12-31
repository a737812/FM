/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {
    private fun lines(text: String): List<Pair<Long, String>> =
        LyricsParser.parse(text)!!.also { assertTrue(it.isSynced) }.lines.map { it.timeMs to it.text }

    @Test
    fun timesOfAllKinds() {
        assertEquals(
            listOf(1000L to "a", 2500L to "b", 3120L to "c", 4123L to "d", 65050L to "e", 6000000L to "f"),
            lines("[00:01]a\n[00:02.5]b\r\n[0:03.12] c \n[00:04.123]d\n[01:05:05]e\n[100:00.00]f")
        )
    }

    @Test
    fun aLineWithSeveralTimesIsSungAtEach() {
        assertEquals(
            listOf(1000L to "chorus", 5000L to "verse", 9000L to "chorus", 20000L to "chorus"),
            lines("[00:20.00][00:01.00] [00:09.00]chorus\n[00:05.00]verse")
        )
    }

    @Test
    fun theOffsetMovesTheLines() {
        assertEquals(listOf(500L to "a"), lines("[offset:+500]\n[00:01.00]a"))
        assertEquals(listOf(1250L to "a"), lines("[offset: -250]\n[00:01.00]a"))
        // Also when it comes after them, and never before the start.
        assertEquals(listOf(0L to "a"), lines("[00:01.00]a\n[offset:3000]"))
        assertEquals(listOf(1000L to "a"), lines("[offset:x]\n[00:01.00]a"))
    }

    @Test
    fun tagsAndWordTimesAreNotShown() {
        assertEquals(
            listOf(1000L to "one two", 2000L to "see [1:23] there"),
            lines("[ti:Song]\n[ar:Someone]\n[00:01.00]<00:01.00>one <00:01.50>two\n[00:02.00]see [1:23] there")
        )
    }

    @Test
    fun aTranslationWithTheSameTimeIsTheSameLine() {
        assertEquals(
            listOf(1000L to "hello\nhola", 2000L to ""),
            lines("[00:01.00]hello\n[00:02.00]\n[00:01.00]hola")
        )
    }

    @Test
    fun aTextWithoutTimes() {
        val lyrics = LyricsParser.parse("\n[ti:Song]\n[Chorus: Ana]\nfirst\n\nsecond\n\n")!!
        assertFalse(lyrics.isSynced)
        assertEquals(listOf("[Chorus: Ana]", "first", "", "second"), lyrics.lines.map { it.text })
        assertEquals(-1, lyrics.indexAt(5000))
        assertNull(LyricsParser.parse(" \n\n"))
        assertNull(LyricsParser.parse("[00:01.00]\n[00:02.00]"))
    }

    @Test
    fun encodings() {
        for ((charset, words) in listOf(
            "UTF-8" to "añorar 爱", "UTF-16" to "añorar 爱", "GBK" to "你好世界", "windows-1251" to "Привет"
        )) {
            val bytes = "[00:01.00]$words".toByteArray(Charset.forName(charset))
            val lyrics = LyricsParser.parse(bytes) { Charset.forName(charset) }!!
            assertEquals(charset, listOf(Lyrics.Line(1000, words)), lyrics.lines)
        }
        // A byte order mark is not part of the first line.
        assertEquals(listOf(1000L to "a"), lines("\uFEFF[00:01.00]a"))
    }

    @Test
    fun theLineAtAPosition() {
        val lyrics = LyricsParser.parse("[00:01.00]a\n[00:02.00]b\n[00:03.00]c")!!
        assertEquals(-1, lyrics.indexAt(999))
        assertEquals(0, lyrics.indexAt(1000))
        assertEquals(1, lyrics.indexAt(2999))
        assertEquals(2, lyrics.indexAt(1_000_000))
        // A tap goes to the time of a line, which is then the one shown.
        lyrics.lines.forEachIndexed { i, line -> assertEquals(i, lyrics.indexAt(line.timeMs)) }
    }

    @Test
    fun unsyncedFrame() {
        val latin = byteArrayOf(0) + "eng".toByteArray() + "desc".toByteArray() + 0
        val utf8 = { _: ByteArray -> Charsets.UTF_8 }
        // A UTF-8 text that says it is Latin-1, as the encoding is detected.
        val plain = EmbeddedLyrics.parseUnsynced(latin + "uno\ndós".toByteArray(), utf8)!!
        assertEquals(listOf("uno", "dós"), plain.lines.map { it.text })
        val utf16 = byteArrayOf(1) + "eng".toByteArray() + "d".toByteArray(Charsets.UTF_16) +
            byteArrayOf(0, 0) + "[00:01.00]爱".toByteArray(Charsets.UTF_16)
        val synced = EmbeddedLyrics.parseUnsynced(utf16, utf8)!!
        assertTrue(synced.isSynced)
        assertEquals("爱", synced.lines.single().text)
        assertNull(EmbeddedLyrics.parseUnsynced(byteArrayOf(0, 1), utf8))
        assertNull(EmbeddedLyrics.parseUnsynced(byteArrayOf(9, 1, 1, 1, 0, 65), utf8))
    }

    private fun syncedFrame(unit: Int, vararg texts: Pair<String, Int>): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(byteArrayOf(3) + "eng".toByteArray() + byteArrayOf(unit.toByte(), 1, 0))
        for ((text, time) in texts) {
            out.write(text.toByteArray() + 0)
            for (shift in intArrayOf(24, 16, 8, 0)) out.write(time shr shift)
        }
        return out.toByteArray()
    }

    @Test
    fun syncedFrame() {
        val byLine = EmbeddedLyrics.parseSynced(syncedFrame(2, "one" to 1000, "two" to 70000))!!
        assertEquals(listOf(Lyrics.Line(1000, "one"), Lyrics.Line(70000, "two")), byLine.lines)
        val bySyllable = EmbeddedLyrics.parseSynced(
            syncedFrame(2, "He" to 1000, "llo" to 1200, "\nwor" to 2000, "ld" to 2100)
        )!!
        assertEquals(listOf(Lyrics.Line(1000, "Hello"), Lyrics.Line(2000, "world")), bySyllable.lines)
        // Times in frames of the MP3, and a frame cut short.
        assertNull(EmbeddedLyrics.parseSynced(syncedFrame(1, "one" to 1000)))
        assertEquals(1, EmbeddedLyrics.parseSynced(syncedFrame(2, "one" to 1, "two" to 2).dropLast(2).toByteArray())!!.lines.size)
    }

    @Test
    fun namesOfTheTagsWithLyrics() {
        assertTrue(EmbeddedLyrics.isLyricsKey("lyrics"))
        assertTrue(EmbeddedLyrics.isLyricsKey("UNSYNCEDLYRICS"))
        assertFalse(EmbeddedLyrics.isLyricsKey("LYRICIST"))
    }
}
