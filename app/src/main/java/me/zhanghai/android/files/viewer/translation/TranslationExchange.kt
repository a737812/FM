/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary
import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary.DictionaryMode
import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary.ParsedDictionary
import me.zhanghai.android.files.viewer.dex.DexTranslationEngine
import me.zhanghai.android.files.viewer.text.JsonTranslation
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * The entries of a translation mode as a file to edit elsewhere (a spreadsheet, an AI...) and
 * back, the ones without a translation included.
 */
object TranslationExchange {

    enum class Format(val extension: String) { JSON("json"), CSV("csv"), TXT("txt"), MTD("mtd") }

    data class Entry(
        /** Name of the resource or path in the JSON; may be empty or repeated. */
        val key: String,
        val source: String,
        /** Empty while it has none. */
        val translation: String = "",
        val isTranslated: Boolean = translation.isNotEmpty(),
        /** How a dictionary uses it: [MATCH_PARTIAL], [MATCH_REGEX] or, with anything else, the whole text. */
        val match: String = ""
    )

    /** What to write, by index, and how many translations were left out and why. */
    class Plan(val changes: Map<Int, String>, val alreadyTranslated: Int, val broken: Int)

    const val MATCH_PARTIAL = "partial"
    const val MATCH_REGEX = "regex"

    private const val BOM = "\uFEFF"
    private const val TRANSLATED = "translated"
    private const val UNTRANSLATED = "untranslated"
    private val COLUMNS = listOf("key", "source", "translation", "status")
    private val FIELD = Regex(
        """(key|source|translation|status|match)\s*[:：] ?(.*)""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )

    // -----------------------------------------------------------------------------------------
    // Export
    // -----------------------------------------------------------------------------------------

    fun export(entries: List<Entry>, format: Format, sourceLabel: String, targetLabel: String): String =
        when (format) {
            Format.JSON -> toJson(entries, sourceLabel, targetLabel)
            Format.CSV -> toCsv(listOf(COLUMNS) + entries.map { listOf(it.key, it.source, it.translation, status(it)) })
            Format.TXT -> toBlocks(entries, sourceLabel, targetLabel)
            Format.MTD -> toMtd(entries)
        }

    /** RFC 4180, with the mark that makes Excel read it as UTF-8. */
    fun toCsv(rows: List<List<String>>): String = buildString {
        append(BOM)
        for (row in rows) {
            row.joinTo(this, ",", postfix = "\r\n") { cell ->
                val isPlain = cell.none { it in "\",;\t\r\n" } && cell == cell.trim()
                if (isPlain) cell else "\"" + cell.replace("\"", "\"\"") + "\""
            }
        }
    }

    private fun status(entry: Entry): String = if (entry.isTranslated) TRANSLATED else UNTRANSLATED

    private fun toJson(entries: List<Entry>, sourceLabel: String, targetLabel: String): String = buildString {
        append("{\n  \"from\": ").append(JsonTranslation.encode(sourceLabel))
        append(",\n  \"to\": ").append(JsonTranslation.encode(targetLabel))
        append(",\n  \"entries\": [")
        entries.forEachIndexed { i, entry ->
            append(if (i == 0) "\n    {" else ",\n    {")
            val values = listOf(entry.key, entry.source, entry.translation, status(entry))
            COLUMNS.zip(values).joinTo(this) { (name, value) -> "\"$name\": " + JsonTranslation.encode(value) }
            append('}')
        }
        append("\n  ]\n}\n")
    }

    private fun toBlocks(entries: List<Entry>, sourceLabel: String, targetLabel: String): String = buildString {
        append("# OpenManager translations: ").append(sourceLabel).append(" -> ").append(targetLabel).append('\n')
        append("# Write each one after \"translation:\". \\n is a line break, \\t a tab and \\\\ a backslash.\n")
        for (entry in entries) {
            append('\n')
            val values = listOf(entry.key, entry.source, entry.translation, status(entry))
            for ((name, value) in COLUMNS.zip(values)) {
                append(name).append(": ").append(ArscTranslationDictionary.escape(value, equals = false)).append('\n')
            }
        }
    }

    /**
     * MT Manager `.mtd` block format:
     * ```
     * {
     *   "source"
     *   "translation"
     * }
     * ```
     * Deduplicated by source text (keeping a non-empty translation when a text appears multiple times).
     */
    private fun toMtd(entries: List<Entry>): String {
        val pairs = LinkedHashMap<String, String>()
        for (entry in entries) {
            if (entry.source.isEmpty()) continue
            if (pairs[entry.source].isNullOrEmpty()) pairs[entry.source] = entry.translation
        }
        return buildString(pairs.size * 48) {
            for ((source, translation) in pairs) {
                append("{\n  ")
                append(JsonTranslation.encode(source))
                append("\n  ")
                append(JsonTranslation.encode(translation))
                append("\n}\n")
            }
        }
    }

    // -----------------------------------------------------------------------------------------
    // Import
    // -----------------------------------------------------------------------------------------

    /** The entries of a file in any [Format], or of a dictionary. */
    fun parse(raw: String): List<Entry> = parseTable(clean(raw)) ?: ofDictionary(ArscTranslationDictionary.parse(raw))

    /** [raw] without its byte order mark, nor the fence an AI puts around a file. */
    fun clean(raw: String): String {
        val text = raw.removePrefix(BOM)
        val trimmed = text.trim()
        if (!trimmed.startsWith("```") || '\n' !in trimmed) return text
        return trimmed.substringAfter('\n').substringBeforeLast("```")
    }

    /** The rows of an MT Manager `.mtd` file, a JSON array, a CSV or a text of `key: / source: / translation:`; null for anything else. */
    fun parseTable(text: String): List<Entry>? {
        val start = text.trimStart()
        return when {
            start.startsWith("{") -> parseMtdBlocks(start) ?: parseJson(start)
            start.startsWith("[") -> parseJson(start)
            isBlocks(text) -> parseBlocks(text)
            else -> parseCsv(text)
        }
    }

    /**
     * Parses MT Manager `.mtd` brace-block pairs:
     * ```
     * {
     *   "source string"
     *   "translated string"
     * }
     * ```
     * Returns `null` if the input is standard JSON (where a `:` follows the first quoted string)
     * or does not match the block structure.
     */
    fun parseMtdBlocks(text: String): List<Entry>? {
        val entries = ArrayList<Entry>()
        val n = text.length
        var i = 0
        fun skipWs() {
            while (i < n && text[i].isWhitespace()) i++
        }
        fun readQuotedString(): String? {
            if (i >= n || text[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < n) {
                val c = text[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= n) return null
                        when (val esc = text[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > n) return null
                                val cp = text.substring(i, i + 4).toIntOrNull(16) ?: return null
                                sb.append(cp.toChar())
                                i += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(c)
                }
            }
            return null
        }

        skipWs()
        if (i >= n || text[i] != '{') return null
        while (i < n) {
            skipWs()
            if (i >= n) break
            if (text[i] != '{') return null
            i++
            skipWs()
            val source = readQuotedString() ?: return null
            skipWs()
            // Standard JSON object has a colon after the key: let parseJson handle it.
            if (i < n && text[i] == ':') return null
            val translation = readQuotedString() ?: return null
            skipWs()
            if (i >= n || text[i] != '}') return null
            i++
            entries += Entry(key = "", source = source, translation = translation)
        }
        return entries.takeIf { it.isNotEmpty() }
    }

    private fun entryOf(field: (String) -> String?): Entry = Entry(
        key = field("key").orEmpty(),
        source = field("source").orEmpty(),
        translation = field("translation").orEmpty(),
        match = field("match").orEmpty().trim().lowercase(Locale.ROOT)
    )

    private fun parseJson(text: String): List<Entry>? {
        val array = runCatching {
            if (text.startsWith("[")) JSONArray(text) else JSONObject(text).optJSONArray("entries")
        }.getOrNull() ?: return null
        return (0 until array.length()).mapNotNull { array.optJSONObject(it) }
            .map { row -> entryOf { name -> row.opt(name)?.takeIf { it != JSONObject.NULL }?.toString() } }
            .takeIf { it.isNotEmpty() }
    }

    private fun isBlocks(text: String): Boolean {
        val lines = text.lineSequence().filter { it.isNotBlank() && !it.startsWith("#") }
        if (lines.firstOrNull()?.let { FIELD.matches(it) } != true) return false
        val names = lines.mapNotNullTo(HashSet()) { FIELD.matchEntire(it)?.groupValues?.get(1)?.lowercase(Locale.ROOT) }
        return "translation" in names && ("source" in names || "key" in names)
    }

    private fun parseBlocks(text: String): List<Entry> {
        val entries = ArrayList<Entry>()
        val fields = HashMap<String, String>()
        fun finish() {
            if (fields.isNotEmpty()) entries += entryOf { name -> fields[name]?.let { ArscTranslationDictionary.unescape(it) } }
            fields.clear()
        }
        var open: String? = null
        for (line in text.lineSequence()) {
            val field = FIELD.matchEntire(line)
            val name = open
            if (field != null) {
                val started = field.groupValues[1].lowercase(Locale.ROOT)
                if (started in fields) finish()
                fields[started] = field.groupValues[2]
                open = started
            } else if (line.isBlank()) {
                open = null
            } else if (name != null) {
                // A line break written as it is instead of as \n.
                fields[name] = fields[name] + "\n" + line
            }
        }
        finish()
        return entries
    }

    private fun parseCsv(text: String): List<Entry>? {
        val header = text.lineSequence().first()
        fun names(cells: List<String>) = cells.map { it.trim(' ', '"').lowercase(Locale.ROOT) }
        // Excel separates with semicolons in the languages that write decimals with a comma.
        val separator = charArrayOf(',', ';', '\t').firstOrNull {
            val names = names(header.split(it))
            "translation" in names && ("source" in names || "key" in names)
        } ?: return null
        val rows = csvRows(text, separator)
        val columns = names(rows.first())
        return rows.drop(1).map { row -> entryOf { name -> row.getOrNull(columns.indexOf(name)) } }
    }

    private fun csvRows(text: String, separator: Char): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val cell = StringBuilder()
        var isQuoted = false
        fun endCell() {
            row.add(cell.toString())
            cell.setLength(0)
        }
        var i = 0
        while (i < text.length) {
            val c = text[i++]
            if (isQuoted) {
                if (c != '"') {
                    cell.append(c)
                } else if (i < text.length && text[i] == '"') {
                    cell.append(c)
                    i++
                } else {
                    isQuoted = false
                }
            } else if (c == '"' && cell.isEmpty()) {
                isQuoted = true
            } else if (c == separator) {
                endCell()
            } else if (c == '\r' || c == '\n') {
                if (c == '\r' && i < text.length && text[i] == '\n') i++
                endCell()
                rows.add(row)
                row = ArrayList()
            } else {
                cell.append(c)
            }
        }
        if (cell.isNotEmpty() || row.isNotEmpty()) {
            endCell()
            rows.add(row)
        }
        // A blank line is a row with one empty cell.
        return rows.filter { it.size > 1 }
    }

    private fun ofDictionary(dictionary: ParsedDictionary): List<Entry> =
        dictionary.bySource.map { (source, text) ->
            Entry(if (dictionary.byKey[source] == text) source else "", source, text)
        } + dictionary.byKey.filterKeys { it !in dictionary.bySource }.map { (key, text) -> Entry(key, "", text) }

    // -----------------------------------------------------------------------------------------
    // What changes
    // -----------------------------------------------------------------------------------------

    /** [text] if it keeps the format marks of [source] (`%s`, `%1$d`, `{0}`, tags), null if it would break them. */
    fun fit(source: String, text: String): String? = text.takeUnless { DexTranslationEngine.changesFormat(source, it) }

    /**
     * Brings [imported] to [current]: by key when it is one entry on both sides, or by text. A key
     * that now has another text gives way to the row of that text (the items of an array move).
     */
    fun plan(
        current: List<Entry>,
        imported: List<Entry>,
        overwrite: Boolean,
        useKeys: Boolean = true,
        fit: (String, String) -> String? = TranslationExchange::fit
    ): Plan {
        val byKey = if (useKeys) {
            imported.filter { it.key.isNotEmpty() }.groupBy { it.key.removePrefix("@string/") }.filterValues { it.size == 1 }
        } else {
            emptyMap()
        }
        val keyCounts = current.groupingBy { it.key }.eachCount()
        val bySource = HashMap<String, String>()
        for (entry in imported) {
            if (entry.source.isNotEmpty() && entry.translation.isNotBlank() && entry.source !in bySource) {
                bySource[entry.source] = entry.translation
            }
        }
        return plan(current, overwrite, fit) { entry ->
            val sameKey = byKey[entry.key]?.single()?.takeIf {
                keyCounts[entry.key] == 1 &&
                    (it.source.isEmpty() || it.source == entry.source || entry.source !in bySource)
            }
            if (sameKey != null) sameKey.translation else bySource[entry.source]
        }
    }

    /** The [candidate] of each entry, but the blank and unchanged ones and those that [fit] refuses. */
    fun plan(
        current: List<Entry>,
        overwrite: Boolean,
        fit: (String, String) -> String?,
        candidate: (Entry) -> String?
    ): Plan {
        val changes = LinkedHashMap<Int, String>()
        var alreadyTranslated = 0
        var broken = 0
        current.forEachIndexed { i, entry ->
            val text = candidate(entry)
            if (text.isNullOrBlank() || text == entry.translation || text == entry.source) return@forEachIndexed
            if (!overwrite && entry.isTranslated && entry.translation != entry.source) {
                alreadyTranslated++
                return@forEachIndexed
            }
            val fitted = fit(entry.source, text)
            if (fitted == null) broken++ else if (fitted != entry.translation) changes[i] = fitted
        }
        return Plan(changes, alreadyTranslated, broken)
    }
}
