/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import me.zhanghai.android.files.viewer.text.JsonTranslation.Entry
import me.zhanghai.android.files.viewer.text.JsonTranslation.ParseException

/**
 * The texts of an Android strings.xml (`<string>`, and the items of `<plurals>` and
 * `<string-array>`) for the translation mode, shown without tags, entities or escapes. Only the
 * inside of the edited ones is written back, so tags, attributes, comments, spacing and the
 * untouched texts stay byte for byte as they were.
 *
 * A text with inline markup (`<b>`, `<xliff:g>`…) keeps its tags and entities in view, because
 * the translation has to place them.
 */
object XmlTranslation {

    private const val CDATA_START = "<![CDATA["
    private const val CDATA_END = "]]>"
    private const val SPACES = " \t\r\n"

    private val ATTRIBUTE = Regex("""([\w:.-]+)\s*=\s*("[^"]*"|'[^']*')""")
    private val REFERENCE = Regex("""@(?:\+?[\w.]+:)?[a-z]+/[\w.]+""")
    private val KNOWN_ENTITY = Regex("""&(amp|lt|gt|quot|apos|#\d+|#x[0-9a-fA-F]+);""")
    private val QUOTE_ENTITY = Regex("""&(?:quot|#34|#x22|(apos|#39|#x27));""")
    /** Declared in the file's DOCTYPE, such as `&app_name;`. */
    private val OWN_ENTITY = Regex("""&(?!(?:amp|lt|gt|quot|apos);)[A-Za-z_][\w.-]*;""")
    private val BARE_AMPERSAND = Regex("""&(?!(?:#\d+|#x[0-9a-fA-F]+|[A-Za-z_][\w.-]*);)""")
    private val BARE_LESS_THAN = Regex("""<(?![/!A-Za-z_])""")
    private val MARKUP = Regex(
        """<!--[\s\S]*?-->|<!\[CDATA\[[\s\S]*?\]\]>|<(?:[^<>"']++|"[^"]*+"|'[^']*+')*+>"""
    )

    fun scan(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var container: String? = null
        var index = 0
        var key: String? = null
        var start = 0
        var depth = 0
        walk(text) { tag, parents ->
            val current = key
            if (current != null) {
                if (tag.isClose && parents.size == depth) {
                    addEntry(text, current, start, tag.start, out)
                    key = null
                }
                return@walk
            }
            if (tag.isClose) {
                if (parents.size == 1) container = null
                return@walk
            }
            val parent = container
            if (parents.size == 1 && parents[0] == "resources") {
                val attributes = attributes(text, tag)
                val name = attributes["name"]
                if (name == null || tag.isEmpty || attributes["translatable"] == "false") return@walk
                when (tag.name) {
                    "string" -> key = name
                    "plurals", "string-array" -> {
                        container = name
                        index = 0
                    }
                }
            } else if (parents.size == 2 && parent != null && tag.name == "item") {
                val id = attributes(text, tag)["quantity"] ?: index.toString()
                index++
                if (!tag.isEmpty) key = "$parent[$id]"
            }
            start = tag.end
            depth = parents.size
        }
        return out
    }

    /** [text] with the values in [changes] (entry index to new value) written in place. */
    fun apply(text: String, entries: List<Entry>, changes: Map<Int, String>): String {
        if (changes.isEmpty()) return text
        val raws = entries.map { Raw(text.substring(it.start, it.end)) }
        // Files exported from an app have apostrophes as they are; a project's have to escape them.
        val plainApostrophes = raws.any { it.hasPlainApostrophe }
        val sb = StringBuilder(text.length + 64)
        var last = 0
        for ((index, entry) in entries.withIndex()) {
            val value = changes[index] ?: continue
            if (value == entry.value) continue
            sb.append(text, last, entry.start)
            sb.append(raws[index].encode(value, plainApostrophes))
            last = entry.end
        }
        sb.append(text, last, text.length)
        return sb.toString()
    }

    /** The language of a resources folder: `values-zh-rTW` is `zh-TW`; null for `values` or `values-v31`. */
    fun targetLangFromFolder(folder: String): String? =
        folder.takeIf { it.startsWith("values-") }
            ?.let { JsonTranslation.targetLangFromFileName(it.removePrefix("values-")) }

    private fun addEntry(text: String, key: String, from: Int, to: Int, out: MutableList<Entry>) {
        // The spaces around the text (an indented one, on its own line) belong to the layout.
        var start = from
        var end = to
        while (start < end && text[start] in SPACES) start++
        while (end > start && text[end - 1] in SPACES) end--
        val raw = text.substring(start, end)
        if (REFERENCE.matches(raw)) return
        out += Entry(key, start, end, Raw(raw).decode())
    }

    private class Tag(
        val name: String, val start: Int, val end: Int, val isClose: Boolean, val isEmpty: Boolean
    )

    /** Calls [onTag] with each tag and the names of the elements it is in; fails if they do not match. */
    private fun walk(s: String, onTag: (Tag, List<String>) -> Unit) {
        val open = ArrayList<String>()
        var pos = 0
        while (true) {
            val lt = s.indexOf('<', pos)
            if (lt < 0) break
            pos = when {
                s.startsWith("<!--", lt) -> after(s, "-->", lt, 4)
                s.startsWith(CDATA_START, lt) -> after(s, CDATA_END, lt, CDATA_START.length)
                s.startsWith("<?", lt) -> after(s, "?>", lt, 2)
                s.startsWith("<!", lt) -> doctypeEnd(s, lt)
                else -> {
                    val tag = readTag(s, lt)
                    if (tag.isClose) {
                        if (open.lastOrNull() != tag.name) throw ParseException("unexpected </${tag.name}>", lt)
                        open.removeAt(open.size - 1)
                    }
                    onTag(tag, open)
                    if (!tag.isClose && !tag.isEmpty) open += tag.name
                    tag.end
                }
            }
        }
        if (open.isNotEmpty()) throw ParseException("<${open.last()}> is not closed", s.length)
    }

    private fun after(s: String, end: String, start: Int, skip: Int): Int {
        val at = s.indexOf(end, start + skip)
        if (at < 0) throw ParseException("'$end' is missing", start)
        return at + end.length
    }

    private fun doctypeEnd(s: String, start: Int): Int {
        var brackets = 0
        for (i in start until s.length) {
            when (s[i]) {
                '[' -> brackets++
                ']' -> brackets--
                '>' -> if (brackets <= 0) return i + 1
            }
        }
        throw ParseException("'>' is missing", start)
    }

    private fun readTag(s: String, start: Int): Tag {
        val isClose = s.startsWith("</", start)
        val nameStart = if (isClose) start + 2 else start + 1
        var nameEnd = nameStart
        while (nameEnd < s.length && s[nameEnd] !in " \t\r\n/<>") nameEnd++
        if (nameEnd == nameStart || !(s[nameStart].isLetter() || s[nameStart] == '_')) {
            throw ParseException("unexpected '<'", start)
        }
        var quote = '\u0000'
        for (i in nameEnd until s.length) {
            val c = s[i]
            when {
                quote != '\u0000' -> if (c == quote) quote = '\u0000'
                c == '"' || c == '\'' -> quote = c
                c == '<' -> throw ParseException("unexpected '<'", i)
                c == '>' -> return Tag(
                    s.substring(nameStart, nameEnd), start, i + 1, isClose, !isClose && s[i - 1] == '/'
                )
            }
        }
        throw ParseException("'>' is missing", start)
    }

    private fun attributes(text: String, tag: Tag): Map<String, String> =
        ATTRIBUTE.findAll(text.substring(tag.start, tag.end))
            .associate { it.groupValues[1] to it.groupValues[2].drop(1).dropLast(1) }

    /** A text as the file has it, and how to write another one the same way. */
    private class Raw(raw: String) {
        private val isCdata = raw.startsWith(CDATA_START) && raw.indexOf(CDATA_END) == raw.length - CDATA_END.length
        private val isMarkup = !isCdata && ('<' in raw || OWN_ENTITY.containsMatchIn(raw))
        private val body = if (isCdata) raw.substring(CDATA_START.length, raw.length - CDATA_END.length) else raw

        /** The body with its tags blanked: the quotes in them are not part of the text. */
        private val plain = if (isMarkup) MARKUP.replace(body) { " ".repeat(it.value.length) } else body

        /** "In quotes": Android keeps the spaces and needs no escaped apostrophes there. */
        private val isQuoted = body.length >= 2 && unescaped(plain, '"') == listOf(0, body.length - 1)
        private val hasPlainQuotes = !isQuoted && unescaped(quotesDecoded(plain), '"').isNotEmpty()
        val hasPlainApostrophe = !isQuoted && unescaped(quotesDecoded(plain), '\'').isNotEmpty()

        fun decode(): String {
            val inner = if (isQuoted) body.substring(1, body.length - 1) else body
            return when {
                isMarkup -> outsideMarkup(inner) { unescape(quotesDecoded(it)) }
                isCdata -> unescape(inner)
                else -> unescape(KNOWN_ENTITY.replace(inner) { entity(it) })
            }
        }

        fun encode(value: String, plainApostrophes: Boolean): String {
            var out = when {
                isMarkup -> {
                    val fixed = BARE_AMPERSAND.replace(BARE_LESS_THAN.replace(value, "&lt;"), "&amp;")
                    val escaped = outsideMarkup(fixed) { escape(it, plainApostrophes) }
                    // Tags that do not match would break the file: they go as text.
                    if (runCatching { walk(escaped) { _, _ -> } }.isSuccess) {
                        escaped
                    } else {
                        escaped.replace("<", "&lt;").replace(">", "&gt;")
                    }
                }
                isCdata -> escape(value, plainApostrophes).replace(CDATA_END, "]]$CDATA_END$CDATA_START>")
                else -> escape(value, plainApostrophes)
                    .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            }
            if (isQuoted) {
                out = "\"$out\""
            } else {
                // Android drops the spaces around a text, and reads @ and ? as a reference.
                if (out.startsWith(' ')) out = "\\u0020" + out.drop(1)
                if (out.endsWith(' ')) out = out.dropLast(1) + "\\u0020"
                if (out.startsWith('@') || out.startsWith('?')) out = "\\" + out
            }
            return if (isCdata) CDATA_START + out + CDATA_END else out
        }

        private fun outsideMarkup(s: String, change: (String) -> String): String = buildString(s.length + 16) {
            var last = 0
            for (match in MARKUP.findAll(s)) {
                append(change(s.substring(last, match.range.first)))
                append(match.value)
                last = match.range.last + 1
            }
            append(change(s.substring(last)))
        }

        private fun unescape(s: String): String = buildString(s.length) {
            var i = 0
            while (i < s.length) {
                val c = s[i++]
                if (c == '\\' && i < s.length) {
                    when (val e = s[i++]) {
                        'n' -> append('\n')
                        't' -> append('\t')
                        '\'', '"', '\\', '@', '?', '#', ' ' -> append(e)
                        'u' -> {
                            val code = if (i + 4 <= s.length) s.substring(i, i + 4).toIntOrNull(16) else null
                            if (code != null) {
                                append(code.toChar())
                                i += 4
                            } else {
                                append(c).append(e)
                            }
                        }
                        else -> append(c).append(e)
                    }
                } else if ((c == '\n' || c == '\r') && !isQuoted) {
                    // A line break of the file, not of the text: Android reads one space.
                    while (isNotEmpty() && (last() == ' ' || last() == '\t')) setLength(length - 1)
                    while (i < s.length && s[i] in SPACES) i++
                    append(' ')
                } else {
                    append(c)
                }
            }
        }

        private fun escape(s: String, plainApostrophes: Boolean): String = buildString(s.length + 8) {
            for (c in s) {
                when (c) {
                    '\\' -> append("\\\\")
                    '\n' -> append("\\n")
                    '\t' -> append("\\t")
                    '\'' -> append(if (isQuoted || plainApostrophes) "'" else "\\'")
                    '"' -> append(if (hasPlainQuotes) "\"" else "\\\"")
                    else -> if (c >= ' ') append(c)
                }
            }
        }
    }

    private fun quotesDecoded(s: String): String =
        QUOTE_ENTITY.replace(s) { if (it.groupValues[1].isEmpty()) "\"" else "'" }

    private fun entity(match: MatchResult): String {
        val name = match.groupValues[1]
        val code = when {
            name == "amp" -> return "&"
            name == "lt" -> return "<"
            name == "gt" -> return ">"
            name == "quot" -> return "\""
            name == "apos" -> return "'"
            name.startsWith("#x") -> name.drop(2).toIntOrNull(16)
            else -> name.drop(1).toIntOrNull()
        }
        return if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
    }

    /** Where [quote] is in [s] without a backslash before it. */
    private fun unescaped(s: String, quote: Char): List<Int> {
        val out = ArrayList<Int>()
        var i = 0
        while (i < s.length) {
            if (s[i] == '\\') i++ else if (s[i] == quote) out += i
            i++
        }
        return out
    }
}
