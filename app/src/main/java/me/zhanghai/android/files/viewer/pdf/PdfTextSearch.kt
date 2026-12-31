/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.pdf

import java.text.Normalizer
import java.util.Locale

/**
 * Finds text in a page as a person would: capitals, accents, full width forms, ligatures and the
 * kind of quotes or dashes make no difference, and neither does a word or a sentence cut at the
 * end of a line. Chinese, Japanese and Korean are searched as they are, without spaces between
 * their characters.
 */
object PdfTextSearch {

    /** One place where the text was found: the characters from [start] to [end] (not included). */
    class Match(val start: Int, val end: Int)

    /** [text] ready to be compared. [source] says which character each one comes from. */
    internal class Folded(val text: CharArray, val source: IntArray, val optional: BooleanArray) {
        val length: Int get() = text.size
    }

    /** What to look for in a page, or null when there is nothing in [query] to look for. */
    fun query(query: String): Query? {
        val folded = fold(query.trim())
        val text = folded.text.filterIndexed { i, _ -> !folded.optional[i] }.toCharArray()
        return if (text.all { it == ' ' }) null else Query(text)
    }

    class Query internal constructor(internal val text: CharArray)

    fun find(page: String, query: Query, limit: Int = Int.MAX_VALUE): List<Match> {
        val folded = fold(page)
        val out = ArrayList<Match>()
        var at = 0
        while (at < folded.length && out.size < limit) {
            val end = matchAt(folded, at, query.text)
            if (end < 0) {
                at++
                continue
            }
            out.add(Match(folded.source[at], folded.source[end - 1] + 1))
            at = end
        }
        return out
    }

    /** Where the match that starts at [start] ends, or -1. */
    private fun matchAt(page: Folded, start: Int, query: CharArray): Int {
        if (page.text[start] != query[0]) return -1
        var p = start
        var q = 0
        while (q < query.size) {
            if (p >= page.length) return -1
            if (page.text[p] == query[q]) {
                p++
                q++
            } else if (q > 0 && page.optional[p]) {
                p++
            } else {
                return -1
            }
        }
        return p
    }

    internal fun fold(text: String): Folded {
        val chars = Growing(CharArray(text.length + 16))
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c in 'a'..'z' || c in '0'..'9' -> chars.add(c, i, false)
                c in 'A'..'Z' -> chars.add(c + 32, i, false)
                isSpace(c) -> {
                    val from = i
                    while (i + 1 < text.length && isSpace(text[i + 1])) i++
                    // Between two characters that are written together, a space is only where the
                    // line was cut (or how the file places them).
                    val joined = from > 0 && i + 1 < text.length &&
                        writtenTogether(text[from - 1]) && writtenTogether(text[i + 1])
                    val afterHyphen = chars.size > 0 && chars.lastIsOptional
                    chars.add(' ', from, joined || afterHyphen)
                }
                isIgnored(c) -> Unit
                isDash(c) -> {
                    // "exam-" at the end of a line and "ple" in the next one is "example".
                    chars.add('-', i, i > 0 && text[i - 1].isLetter() && letterInNextLine(text, i + 1))
                }
                isUnified(c) -> chars.add(c, i, false)
                else -> {
                    val length = if (c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate()) 2 else 1
                    foldInto(chars, text.substring(i, i + length), i)
                    i += length - 1
                }
            }
            i++
        }
        return chars.build()
    }

    private fun letterInNextLine(text: String, from: Int): Boolean {
        if (from >= text.length || (text[from] != '\n' && text[from] != '\r')) return false
        var i = from
        while (i < text.length && isSpace(text[i])) i++
        return i < text.length && text[i].isLetter()
    }

    private fun foldInto(out: Growing, character: String, source: Int) {
        val compatible = Normalizer.normalize(character, Normalizer.Form.NFKC)
        val bare = if (compatible.any { it.code < 0x2E80 && it != 'й' && it != 'Й' }) {
            Normalizer.normalize(compatible, Normalizer.Form.NFD).filterNot { isAccent(it) }
        } else {
            compatible
        }
        // To capitals and back: the German sharp s is found as "ss", and a final sigma as any other.
        for (c in bare.uppercase(Locale.ROOT).lowercase(Locale.ROOT)) {
            when {
                isAccent(c) || isIgnored(c) -> Unit
                isSpace(c) -> out.add(' ', source, false)
                isDash(c) -> out.add('-', source, false)
                c in '\u2018'..'\u201B' || c == '\u2032' || c == '\u00B4' || c == '`' -> out.add('\'', source, false)
                c in '\u201C'..'\u201F' || c == '\u2033' || c == '\u00AB' || c == '\u00BB' -> out.add('"', source, false)
                else -> out.add(c, source, false)
            }
        }
    }

    private fun isSpace(c: Char): Boolean = c.isWhitespace() || c == '\u00A0' || c == '\u202F' || c == '\u2007'

    private fun isDash(c: Char): Boolean = c == '-' || c in '\u2010'..'\u2015' || c == '\u2212'

    /** Characters that only say how to write the ones around them. */
    private fun isIgnored(c: Char): Boolean =
        c == '\u00AD' || c in '\u200B'..'\u200F' || c in '\u202A'..'\u202E' || c in '\u2060'..'\u2064' ||
            c in '\uFE00'..'\uFE0F' || c == '\uFEFF' || c == '\u0640'

    /** Marks of accents and optional vowels, not the vowel signs that Hindi or Thai words need. */
    private fun isAccent(c: Char): Boolean =
        c in '\u0300'..'\u036F' || c in '\u0591'..'\u05C7' || c in '\u064B'..'\u065F' || c == '\u0670' ||
            c in '\u1AB0'..'\u1AFF' || c in '\u1DC0'..'\u1DFF' || c in '\u20D0'..'\u20FF' || c in '\uFE20'..'\uFE2F'

    /** The usual Chinese characters, kana and Korean syllables: nothing to change in them. */
    private fun isUnified(c: Char): Boolean =
        c in '\u4E00'..'\u9FFF' || c in '\u3400'..'\u4DBF' || c in '\u3041'..'\u3096' || c in '\u30A1'..'\u30FA' ||
            c in '\uAC00'..'\uD7A3'

    /** Chinese and Japanese, and their punctuation. Korean does have spaces between its words. */
    private fun writtenTogether(c: Char): Boolean =
        c in '\u2E80'..'\u30FF' || c in '\u31F0'..'\u31FF' || c in '\u3400'..'\u4DBF' || c in '\u4E00'..'\u9FFF' ||
            c in '\uF900'..'\uFAFF' || c in '\uFF00'..'\uFFEF' || c.isSurrogate()

    private class Growing(private var text: CharArray) {
        private var source = IntArray(text.size)
        private var optional = BooleanArray(text.size)
        var size = 0
            private set

        val lastIsOptional: Boolean get() = optional[size - 1]

        fun add(c: Char, from: Int, skippable: Boolean) {
            if (size == text.size) {
                text = text.copyOf(size * 2)
                source = source.copyOf(size * 2)
                optional = optional.copyOf(size * 2)
            }
            text[size] = c
            source[size] = from
            optional[size] = skippable
            size++
        }

        fun build() = Folded(text.copyOf(size), source.copyOf(size), optional.copyOf(size))
    }
}
