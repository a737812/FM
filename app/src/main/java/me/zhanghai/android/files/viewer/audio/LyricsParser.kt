/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

import java.nio.charset.Charset

/**
 * Lyrics in the LRC format, as written by hand and by many programs: several times on a line, times
 * with hundredths, thousandths or nothing after the seconds, an offset, times for each word (which
 * are left out) and any encoding. A text without times is shown as it is.
 */
internal object LyricsParser {
    /** `[12:34.56]`, also `[12:34]`, `[12:34.567]` and `[12:34:56]`. */
    private val TIME = Regex("""\[\s*(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\s*]""")
    private val WORD_TIME = Regex("""<\s*\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?\s*>""")
    private val TAG = Regex("""\[\s*([a-zA-Z]+)\s*:(.*)]""")
    private const val OFFSET_TAG = "offset"
    /** Said about the song or the file; a "[Chorus: Name]" of a text is not one of them. */
    private val TAGS = setOf(
        "ar", "ti", "al", "au", "by", "re", "ve", "la", "id", "tool", "length", "total", "hash",
        "sign", "qq", "kana", "language", OFFSET_TAG
    )

    fun parse(bytes: ByteArray, detectCharset: (ByteArray) -> Charset): Lyrics? =
        parse(String(bytes, detectCharset(bytes)))

    fun parse(text: String): Lyrics? {
        val synced = mutableListOf<Lyrics.Line>()
        val plain = StringBuilder()
        var offsetMs = 0L
        for (rawLine in text.removePrefix("\uFEFF").lineSequence()) {
            val line = rawLine.trim()
            // Its times are all at the start; a [1:23] further on is part of the text.
            var end = 0
            val times = mutableListOf<Long>()
            while (true) {
                val time = TIME.matchAt(line, end) ?: break
                times += toMillis(time)
                end = time.range.last + 1
                while (end < line.length && line[end].isWhitespace()) end++
            }
            if (times.isEmpty()) {
                val tag = TAG.matchEntire(line)
                val name = tag?.groupValues?.get(1)?.lowercase()
                if (tag != null && name in TAGS) {
                    if (name == OFFSET_TAG) {
                        offsetMs = tag.groupValues[2].trim().removePrefix("+").toLongOrNull() ?: 0
                    }
                } else {
                    plain.append(line).append('\n')
                }
                continue
            }
            val words = line.substring(end).replace(WORD_TIME, "").trim()
            times.mapTo(synced) { Lyrics.Line(it, words) }
        }
        if (synced.isEmpty()) return Lyrics.plain(plain.toString())
        // A positive offset shows the lyrics sooner.
        return Lyrics.synced(synced.map { it.copy(timeMs = (it.timeMs - offsetMs).coerceAtLeast(0)) })
    }

    private fun toMillis(time: MatchResult): Long {
        val (minutes, seconds, fraction) = time.destructured
        return (minutes.toLong() * 60 + seconds.toLong()) * 1000 +
            // ".5" is half a second.
            (if (fraction.isEmpty()) 0 else fraction.padEnd(3, '0').toLong())
    }
}
