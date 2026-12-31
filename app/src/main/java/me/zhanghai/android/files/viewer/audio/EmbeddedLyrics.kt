/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/** The lyrics inside an MP3: the frames of its ID3 tag that the player hands over undecoded. */
internal object EmbeddedLyrics {
    const val ID_UNSYNCED = "USLT"
    const val ID_SYNCED = "SYLT"

    /** Names used for lyrics in the comments of FLAC, Ogg and Opus, and in the free text of ID3. */
    fun isLyricsKey(key: String): Boolean =
        key.uppercase() in setOf("LYRICS", "SYNCEDLYRICS", "UNSYNCEDLYRICS", "UNSYNCED LYRICS")

    private const val TIMES_IN_MILLIS = 2

    /** Encoding, language, a description and the text, which many programs fill with an LRC. */
    fun parseUnsynced(frame: ByteArray, detectCharset: (ByteArray) -> Charset): Lyrics? {
        if (frame.size < 4) return null
        val charset = charset(frame[0]) ?: return null
        val start = endOfString(frame, 4, charset) ?: return null
        val text = if (charset == StandardCharsets.ISO_8859_1) {
            // What it says when the program did not think of the encoding: often GBK, for one.
            val bytes = frame.copyOfRange(start, frame.size)
            String(bytes, detectCharset(bytes))
        } else {
            decode(frame, start, frame.size, charset)
        }
        return LyricsParser.parse(text.trimEnd('\u0000'))
    }

    /** Encoding, language, unit of the times, kind, a description, and each text with its time. */
    fun parseSynced(frame: ByteArray): Lyrics? {
        if (frame.size < 6 || frame[4].toInt() != TIMES_IN_MILLIS) return null
        val charset = charset(frame[0]) ?: return null
        val texts = readTexts(frame, endOfString(frame, 6, charset) ?: return null, charset)
        // Some programs time every syllable, and then a new line starts with a line break. Without
        // any after the first text, each text is a line.
        if (texts.drop(1).none { it.startsLine }) {
            return Lyrics.synced(texts.map { it.copy(text = it.text.trim()) })
        }
        val lines = mutableListOf<Lyrics.Line>()
        for (text in texts) {
            val last = lines.lastOrNull()
            if (last == null || text.startsLine) {
                lines += text.copy(text = text.text.trimStart('\r', '\n'))
            } else {
                lines[lines.lastIndex] = last.copy(text = last.text + text.text)
            }
        }
        return Lyrics.synced(lines.map { it.copy(text = it.text.trim()) })
    }

    private val Lyrics.Line.startsLine: Boolean
        get() = text.startsWith('\n') || text.startsWith('\r')

    private fun readTexts(frame: ByteArray, start: Int, charset: Charset): List<Lyrics.Line> {
        var position = start
        val texts = mutableListOf<Lyrics.Line>()
        while (position < frame.size) {
            val end = endOfString(frame, position, charset) ?: break
            if (end + 4 > frame.size) break
            var time = 0L
            for (i in end until end + 4) time = (time shl 8) or (frame[i].toLong() and 0xFF)
            texts += Lyrics.Line(time, decode(frame, position, end, charset).trimEnd('\u0000'))
            position = end + 4
        }
        return texts
    }

    private fun charset(encoding: Byte): Charset? = when (encoding.toInt()) {
        0 -> StandardCharsets.ISO_8859_1
        1 -> StandardCharsets.UTF_16
        2 -> StandardCharsets.UTF_16BE
        3 -> StandardCharsets.UTF_8
        else -> null
    }

    /** Where what follows the string at [start] begins; null if the string does not end. */
    private fun endOfString(bytes: ByteArray, start: Int, charset: Charset): Int? {
        if (charset == StandardCharsets.ISO_8859_1 || charset == StandardCharsets.UTF_8) {
            for (i in start until bytes.size) if (bytes[i].toInt() == 0) return i + 1
        } else {
            for (i in start until bytes.size - 1 step 2) {
                if (bytes[i].toInt() == 0 && bytes[i + 1].toInt() == 0) return i + 2
            }
        }
        return null
    }

    private fun decode(bytes: ByteArray, start: Int, end: Int, charset: Charset): String =
        String(bytes, start, end - start, charset)
}
