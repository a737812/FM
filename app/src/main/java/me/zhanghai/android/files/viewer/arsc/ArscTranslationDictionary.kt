/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.arsc

import me.zhanghai.android.files.viewer.translation.TranslationExchange
import org.json.JSONObject
import java.util.Locale

/**
 * Serialization and parsing for translation dictionaries compatible with MT Manager `.txt` / `.mtd`
 * (`source=target` with `\n`, `\t`, `\=`, `\\` escapes and `#` comments) as well as `.json`, `.csv`
 * and the files of [TranslationExchange].
 *
 * A line may also be a rule: `partial:word=translation` for a word or phrase inside a text, and
 * `regex:(\d+) files=$1 archivos` for a regular expression. In a CSV or a JSON list, the field
 * `match` says so.
 */
object ArscTranslationDictionary {

    enum class DictionaryMode {
        SOURCE_TO_TARGET,
        KEY_TO_TARGET
    }

    data class Rule(val pattern: String, val replacement: String, val isRegex: Boolean)

    data class ParsedDictionary(
        val bySource: Map<String, String>,
        val byKey: Map<String, String>,
        val mode: DictionaryMode,
        val totalEntries: Int,
        val rules: List<Rule> = emptyList()
    )

    private const val PARTIAL_PREFIX = "partial:"
    private const val REGEX_PREFIX = "regex:"

    fun escape(value: String, equals: Boolean = true): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                '=' -> sb.append(if (equals) "\\=" else "=")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun unescape(value: String): String {
        val sb = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val ch = value[i]
            if (ch == '\\' && i + 1 < value.length) {
                val next = value[i + 1]
                when (next) {
                    '\\' -> {
                        sb.append('\\')
                        i += 2
                    }
                    'n' -> {
                        sb.append('\n')
                        i += 2
                    }
                    'r' -> {
                        sb.append('\r')
                        i += 2
                    }
                    't' -> {
                        sb.append('\t')
                        i += 2
                    }
                    '=' -> {
                        sb.append('=')
                        i += 2
                    }
                    ':' -> {
                        sb.append(':')
                        i += 2
                    }
                    'u' -> {
                        if (i + 5 < value.length) {
                            val hex = value.substring(i + 2, i + 6)
                            val cp = hex.toIntOrNull(16)
                            if (cp != null) {
                                sb.append(cp.toChar())
                                i += 6
                            } else {
                                sb.append(next)
                                i += 2
                            }
                        } else {
                            sb.append(next)
                            i += 2
                        }
                    }
                    else -> {
                        sb.append(next)
                        i += 2
                    }
                }
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    /** A key that would be read as a comment or as a rule gets a backslash. */
    private fun escapeKey(key: String): String {
        val escaped = escape(key)
        val text = escaped.trimStart()
        return when {
            text.startsWith("#") || text.startsWith("//") -> escaped.dropLast(text.length) + "\\" + text
            text.startsWith(PARTIAL_PREFIX) || text.startsWith(REGEX_PREFIX) -> escaped.replaceFirst(":", "\\:")
            else -> escaped
        }
    }

    /** With [includeEmpty], the texts without a translation are `source=`, which [parse] skips. */
    fun exportMtText(
        entries: Map<String, String>,
        mode: DictionaryMode,
        sourceLabel: String,
        targetLabel: String,
        includeEmpty: Boolean = false
    ): String {
        val cleanPairs = LinkedHashMap<String, String>(entries.size)
        for ((k, v) in entries) {
            if (k.isNotEmpty() && (includeEmpty || v.isNotEmpty())) {
                cleanPairs[k] = v
            }
        }
        val sb = StringBuilder(cleanPairs.size * 48 + 160)
        sb.append("# OpenManager Translation Dictionary\n")
        sb.append("# Mode: ").append(mode.name).append('\n')
        sb.append("# Source: ").append(sourceLabel).append(" -> Target: ").append(targetLabel).append('\n')
        sb.append("# Entries: ").append(cleanPairs.size).append('\n')
        sb.append('\n')
        for ((k, v) in cleanPairs) {
            sb.append(escapeKey(k)).append('=').append(escape(v)).append('\n')
        }
        return sb.toString()
    }

    fun exportJson(
        entries: Map<String, String>,
        mode: DictionaryMode,
        sourceLabel: String,
        targetLabel: String
    ): String {
        val entriesObj = JSONObject()
        for ((k, v) in entries) {
            if (k.isNotEmpty() && v.isNotEmpty()) {
                entriesObj.put(k, v)
            }
        }
        val root = JSONObject()
        root.put("mode", mode.name)
        root.put("source", sourceLabel)
        root.put("target", targetLabel)
        root.put("entries", entriesObj)
        return root.toString(2) + "\n"
    }

    fun parse(rawText: String): ParsedDictionary {
        val cleanText = TranslationExchange.clean(rawText)
        TranslationExchange.parseTable(cleanText)?.let { return fromTable(it) }
        val trimmed = cleanText.trim()
        if (trimmed.startsWith("{")) {
            return parseJson(trimmed)
        }
        return parseMtText(cleanText)
    }

    private fun fromTable(entries: List<TranslationExchange.Entry>): ParsedDictionary {
        val bySource = LinkedHashMap<String, String>()
        val byKey = LinkedHashMap<String, String>()
        val rules = ArrayList<Rule>()
        for (entry in entries) {
            val text = entry.translation
            if (text.isEmpty()) continue
            val isRegex = entry.match == TranslationExchange.MATCH_REGEX
            when {
                entry.source.isEmpty() -> if (entry.key.isNotEmpty()) byKey[entry.key.removePrefix("@string/")] = text
                isRegex || entry.match == TranslationExchange.MATCH_PARTIAL -> rules += Rule(entry.source, text, isRegex)
                // By its text only: the same key may be another text in another app.
                entry.source !in bySource -> bySource[entry.source] = text
            }
        }
        return ParsedDictionary(
            bySource, byKey, DictionaryMode.SOURCE_TO_TARGET, bySource.size + byKey.size + rules.size, rules
        )
    }

    private fun parseJson(trimmedJson: String): ParsedDictionary {
        val root = JSONObject(trimmedJson)
        val hasMetadataEntries = root.has("entries") && root.optJSONObject("entries") != null
        val modeName = root.optString("mode", "")
        val explicitKeyMode = modeName.equals(DictionaryMode.KEY_TO_TARGET.name, ignoreCase = true)
        val explicitSourceMode = modeName.equals(DictionaryMode.SOURCE_TO_TARGET.name, ignoreCase = true)

        val bySource = LinkedHashMap<String, String>()
        val byKey = LinkedHashMap<String, String>()
        val mapObj = if (hasMetadataEntries) root.getJSONObject("entries") else root

        val keys = mapObj.keys()
        var count = 0
        while (keys.hasNext()) {
            val rawKey = keys.next()
            val v = mapObj.opt(rawKey)
            if (v !is String || rawKey.isEmpty() || v.isEmpty()) continue
            count++
            when {
                explicitKeyMode -> byKey[rawKey.removePrefix("@string/")] = v
                explicitSourceMode -> bySource[rawKey] = v
                else -> {
                    // Flat JSON dictionary: usable both by source match and by key match.
                    bySource[rawKey] = v
                    byKey[rawKey.removePrefix("@string/")] = v
                }
            }
        }
        val mode = if (explicitKeyMode) DictionaryMode.KEY_TO_TARGET else DictionaryMode.SOURCE_TO_TARGET
        return ParsedDictionary(bySource = bySource, byKey = byKey, mode = mode, totalEntries = count)
    }

    private fun parseMtText(rawText: String): ParsedDictionary {
        var mode = DictionaryMode.SOURCE_TO_TARGET
        val pairs = ArrayList<Pair<String, String>>()
        val rules = ArrayList<Rule>()

        for (rawLine in rawText.lineSequence()) {
            val line = rawLine.trimEnd('\r')
            val stripped = line.trimStart()
            if (stripped.isEmpty()) continue
            if (stripped.startsWith("#") || stripped.startsWith("//")) {
                val lower = stripped.lowercase(Locale.ROOT)
                if ("key_to_target" in lower) {
                    mode = DictionaryMode.KEY_TO_TARGET
                } else if ("source_to_target" in lower) {
                    mode = DictionaryMode.SOURCE_TO_TARGET
                }
                continue
            }
            val splitIdx = findFirstUnescapedEquals(line)
            if (splitIdx > 0) {
                val rawKey = line.substring(0, splitIdx)
                val rawVal = line.substring(splitIdx + 1)
                val k = unescape(rawKey)
                val v = unescape(rawVal)
                when {
                    k.isEmpty() || v.isEmpty() -> {}
                    // The backslashes of a regular expression are its own.
                    rawKey.startsWith(REGEX_PREFIX) ->
                        rules += Rule(rawKey.removePrefix(REGEX_PREFIX).replace("\\=", "="), v, isRegex = true)
                    rawKey.startsWith(PARTIAL_PREFIX) ->
                        rules += Rule(k.removePrefix(PARTIAL_PREFIX), v, isRegex = false)
                    else -> pairs.add(k to v)
                }
                continue
            }
            val tabIdx = line.indexOf('\t')
            if (tabIdx > 0) {
                val k = unescape(line.substring(0, tabIdx))
                val v = unescape(line.substring(tabIdx + 1))
                if (k.isNotEmpty() && v.isNotEmpty()) {
                    pairs.add(k to v)
                }
            }
        }

        val bySource = LinkedHashMap<String, String>()
        val byKey = LinkedHashMap<String, String>()
        for ((k, v) in pairs) {
            if (mode == DictionaryMode.KEY_TO_TARGET) {
                byKey[k.removePrefix("@string/")] = v
            } else {
                bySource[k] = v
            }
        }
        return ParsedDictionary(bySource = bySource, byKey = byKey, mode = mode, totalEntries = pairs.size + rules.size, rules = rules)
    }

    private fun findFirstUnescapedEquals(line: String): Int {
        var escaped = false
        for (i in line.indices) {
            val ch = line[i]
            if (escaped) {
                escaped = false
            } else if (ch == '\\') {
                escaped = true
            } else if (ch == '=') {
                return i
            }
        }
        return -1
    }

    fun suggestFileName(
        baseName: String,
        sourceQualifiers: String,
        targetQualifiers: String,
        ext: String = "txt"
    ): String {
        fun cleanToken(s: String, fallback: String): String {
            val cleaned = s.removePrefix("-").trim()
                .replace(Regex("""[^A-Za-z0-9._-]+"""), "_")
                .trim('_')
            return cleaned.ifEmpty { fallback }
        }
        val base = cleanToken(baseName.removeSuffix(".apk").removeSuffix(".arsc"), "resources")
        val src = cleanToken(sourceQualifiers, "default")
        val dst = cleanToken(targetQualifiers, "default")
        val cleanExt = ext.trimStart('.').ifEmpty { "txt" }
        return "dict_${base}_${src}_to_${dst}.$cleanExt"
    }
}
