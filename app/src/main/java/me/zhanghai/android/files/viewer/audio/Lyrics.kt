/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.audio

/** The lyrics of a song: with [isSynced] each line has the time it is sung at. */
internal class Lyrics(val lines: List<Line>, val isSynced: Boolean) {
    data class Line(val timeMs: Long, val text: String)

    /** The line sung at [positionMs], or -1 before the first one and in lyrics without times. */
    fun indexAt(positionMs: Long): Int {
        if (!isSynced) return -1
        var low = 0
        var high = lines.size
        // The first line after the position.
        while (low < high) {
            val middle = (low + high) ushr 1
            if (lines[middle].timeMs <= positionMs) low = middle + 1 else high = middle
        }
        return low - 1
    }

    companion object {
        fun plain(text: String): Lyrics? {
            val lines = text.lines().map { it.trim() }
                .dropWhile { it.isEmpty() }.dropLastWhile { it.isEmpty() }
            return if (lines.isEmpty()) null else Lyrics(lines.map { Line(0, it) }, false)
        }

        /** Lines in any order; the ones of the same time (a song and its translation) are one. */
        fun synced(lines: List<Line>): Lyrics? {
            val merged = mutableListOf<Line>()
            for (line in lines.sortedBy { it.timeMs }) {
                val last = merged.lastOrNull()
                when {
                    last == null || last.timeMs != line.timeMs -> merged += line
                    line.text.isEmpty() || line.text == last.text -> {}
                    last.text.isEmpty() -> merged[merged.lastIndex] = line
                    else -> merged[merged.lastIndex] = Line(last.timeMs, last.text + "\n" + line.text)
                }
            }
            return if (merged.all { it.text.isEmpty() }) null else Lyrics(merged, true)
        }
    }
}
