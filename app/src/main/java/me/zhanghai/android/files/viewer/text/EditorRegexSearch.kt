/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import java.util.regex.Matcher
import java.util.regex.Pattern

/**
 * Regular expressions of the editor's search bar (issue #43): `^` and `$` are the start and the end
 * of every line, also before a "\r\n", and an expression that matches no characters (`^`, `$`,
 * `^$`, `x*`) finds its places one after another instead of stopping or looping on the first one.
 *
 * Two of those empty matches are left out, as they are never what is wanted:
 * - the one just after a match: `.*` is each line once, not each line and its end;
 * - the one after the last line break: it is no line (as for sed), and in a file opened in parts
 *   it is the start of the next part, where `$` would add its text to somebody else's line.
 */
internal object EditorRegexSearch {
    /** Places listed at most; replacing all of them has no limit. */
    const val MAX_MATCHES = 1_000_000

    fun compile(query: String, isCaseSensitive: Boolean): Pattern =
        Pattern.compile(query, if (isCaseSensitive) Pattern.MULTILINE else Pattern.MULTILINE or IGNORE_CASE)

    /** Where the matches are, in order, in chars from the start of the text. */
    class Matches(private val positions: LongArray, val size: Int, val isTruncated: Boolean) {
        val hasEmpty: Boolean = (0 until size).any { start(it) == end(it) }

        fun start(index: Int): Int = (positions[index] ushr 32).toInt()

        fun end(index: Int): Int = positions[index].toInt()

        /** The match that is exactly what is selected, or -1. */
        fun indexOf(selectionStart: Int, selectionEnd: Int): Int {
            val index = firstFrom(selectionStart)
            val isSelected = index < size && start(index) == selectionStart && end(index) == selectionEnd
            return if (isSelected) index else -1
        }

        /** The match after the selection (or the cursor), going round at the end; -1 without any. */
        fun next(selectionStart: Int, selectionEnd: Int): Int {
            if (size == 0) return -1
            val current = indexOf(selectionStart, selectionEnd)
            if (current >= 0) return (current + 1) % size
            return firstFrom(selectionEnd).let { if (it < size) it else 0 }
        }

        /** The match before the selection (or the cursor), going round at the start; -1 without any. */
        fun previous(selectionStart: Int, selectionEnd: Int): Int {
            if (size == 0) return -1
            val current = indexOf(selectionStart, selectionEnd)
            var index = (if (current >= 0) current else firstFrom(selectionStart)) - 1
            while (index >= 0 && end(index) > selectionStart) index--
            return if (index >= 0) index else size - 1
        }

        /**
         * The match to go to after replacing one, with [cursor] at the end of the new text; -1 when
         * it was the last one. An empty match right there is the place just replaced: staying on it
         * would add the text again and again.
         */
        fun nextAfterReplacing(cursor: Int): Int {
            var index = firstFrom(cursor)
            while (index < size && end(index) == cursor) index++
            return if (index < size) index else -1
        }

        /** Index of the first match that starts at [position] or later; [size] if none does. */
        private fun firstFrom(position: Int): Int {
            var low = 0
            var high = size
            while (low < high) {
                val middle = (low + high) ushr 1
                if (start(middle) < position) low = middle + 1 else high = middle
            }
            return low
        }
    }

    /** [checkActive] is called now and then and throws to give the search up. */
    fun findAll(
        pattern: Pattern,
        text: CharSequence,
        maxMatches: Int = MAX_MATCHES,
        checkActive: () -> Unit = {}
    ): Matches {
        var positions = LongArray(64)
        var size = 0
        var isTruncated = false
        forEachMatch(pattern, text, checkActive) { matcher ->
            if (size == maxMatches) {
                isTruncated = true
                false
            } else {
                if (size == positions.size) positions = positions.copyOf(size * 2)
                positions[size++] = (matcher.start().toLong() shl 32) or matcher.end().toLong()
                true
            }
        }
        return Matches(positions, size, isTruncated)
    }

    /** [count] matches replaced: [text] goes in the place of the chars [start, end) of the original. */
    class ReplacedText(val count: Int, val start: Int, val end: Int, val text: String)

    /** Null if there is nothing to replace. */
    fun replaceAll(
        pattern: Pattern,
        text: CharSequence,
        replacement: String,
        checkActive: () -> Unit = {}
    ): ReplacedText? {
        val out = StringBuilder()
        var count = 0
        var first = 0
        var last = 0
        forEachMatch(pattern, text, checkActive) { matcher ->
            if (count++ == 0) first = matcher.start() else out.append(text, last, matcher.start())
            appendReplacement(out, matcher, replacement)
            last = matcher.end()
            true
        }
        return if (count == 0) null else ReplacedText(count, first, last, out.toString())
    }

    /** What [replacement] becomes for the match [start, end); null if it is no longer a match. */
    fun replacementAt(pattern: Pattern, text: CharSequence, start: Int, end: Int, replacement: String): String? {
        val matcher = pattern.matcher(text)
        if (start > text.length || !matcher.find(start) || matcher.start() != start || matcher.end() != end) {
            return null
        }
        return StringBuilder().also { appendReplacement(it, matcher, replacement) }.toString()
    }

    /**
     * `$1` is the first group of the expression and `$0` the whole match. Any other `$` is just
     * that, also `$5` in an expression without five groups, and `\$` always is.
     */
    private fun appendReplacement(out: StringBuilder, matcher: Matcher, replacement: String) {
        var i = 0
        while (i < replacement.length) {
            val c = replacement[i]
            if (c == '\\' && i + 1 < replacement.length && replacement[i + 1] == '$') {
                out.append('$')
                i += 2
                continue
            }
            var group = -1
            var next = i + 1
            if (c == '$') {
                while (next < replacement.length && replacement[next] in '0'..'9') {
                    val longer = maxOf(group, 0) * 10 + (replacement[next] - '0')
                    if (longer > matcher.groupCount()) break
                    group = longer
                    next++
                }
            }
            if (group < 0) {
                out.append(c)
                i++
            } else {
                // Null: a group of an alternative that was not used.
                out.append(matcher.group(group).orEmpty())
                i = next
            }
        }
    }

    /** [action] returns whether to go on. */
    private inline fun forEachMatch(
        pattern: Pattern,
        text: CharSequence,
        checkActive: () -> Unit,
        action: (Matcher) -> Boolean
    ) {
        val matcher = pattern.matcher(text)
        val length = text.length
        val endsWithLineBreak = length > 0 && (text[length - 1] == '\n' || text[length - 1] == '\r')
        var previousEnd = -1
        var steps = 0
        // find() without a position goes on by itself after an empty match.
        while (matcher.find()) {
            if (steps++ and 1023 == 0) checkActive()
            val start = matcher.start()
            if (start == matcher.end()) {
                if (start == previousEnd || (start == length && endsWithLineBreak)) continue
                // Between the two halves of an emoji.
                if (start in 1 until length && text[start].isLowSurrogate() && text[start - 1].isHighSurrogate()) {
                    continue
                }
            }
            previousEnd = matcher.end()
            if (!action(matcher)) return
        }
    }

    private const val IGNORE_CASE = Pattern.CASE_INSENSITIVE or Pattern.UNICODE_CASE
}
