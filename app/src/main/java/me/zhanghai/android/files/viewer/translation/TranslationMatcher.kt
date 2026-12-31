/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.translation

import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary.ParsedDictionary
import me.zhanghai.android.files.viewer.arsc.ArscTranslationDictionary.Rule
import me.zhanghai.android.files.viewer.dex.DexTranslationFilter
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadFactory
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * Translates with a dictionary: the whole text first, then its regular expressions and then its
 * words and phrases inside a longer text. With [insideTexts] every pair is also such a phrase.
 *
 * Not for several threads at once.
 */
class TranslationMatcher(private val dictionary: ParsedDictionary, insideTexts: Boolean = false) {

    private class RegexRule(val regex: Regex, val replacement: String)

    private val regexRules = ArrayList<RegexRule>()

    /** By first letter, the longest first. */
    private val phrases: Map<Char, List<Pair<String, String>>>

    /** Regular expressions that are not valid or take too long. */
    var ignoredRules = 0
        private set

    init {
        val (regexes, partials) = dictionary.rules.partition { it.isRegex }
        for (rule in regexes) {
            val regex = compile(rule)
            if (regex != null) regexRules += RegexRule(regex, rule.replacement) else ignoredRules++
        }
        val pairs = partials.map { it.pattern to it.replacement } +
            if (insideTexts) dictionary.bySource.toList() else emptyList()
        phrases = pairs.filter { it.first.isNotBlank() }.distinctBy { it.first }
            .groupBy { it.first[0] }.mapValues { (_, list) -> list.sortedByDescending { it.first.length } }
    }

    fun exact(key: String, source: String): String? =
        (if (key.isEmpty()) null else dictionary.byKey[key]) ?: dictionary.bySource[source]

    /**
     * The translation of [source], or null when the dictionary has none that [fit] accepts. It is
     * [source] itself when the dictionary says to leave it as it is.
     */
    fun translate(key: String, source: String, fit: (String, String) -> String? = TranslationExchange::fit): String? {
        exact(key, source)?.let { if (it == source) return it else fit(source, it) }?.let { return it }
        replaceRegexes(source)?.let { fit(source, it) }?.let { return it }
        return replacePhrases(source)?.let { fit(source, it) }
    }

    // -----------------------------------------------------------------------------------------
    // Regular expressions
    // -----------------------------------------------------------------------------------------

    private fun compile(rule: Rule): Regex? =
        if (rule.pattern.isEmpty() || rule.pattern.length > MAX_PATTERN || mayExplode(rule.pattern)) {
            null
        } else {
            // PatternSyntaxException is one.
            try { Regex(rule.pattern) } catch (_: IllegalArgumentException) { null }
        }

    /**
     * Whether a group that repeats without limit has another repetition or a choice inside, as in
     * `(a+)+`: on some texts it would try every way of splitting them, for years.
     */
    private fun mayExplode(pattern: String): Boolean {
        // For each open group, whether it repeats or chooses.
        val groups = arrayListOf(false)
        var isGroupEnd = false
        var i = 0
        while (i < pattern.length) {
            val followsRiskyGroup = isGroupEnd
            isGroupEnd = false
            when (pattern[i]) {
                '\\' -> i++
                '[' -> i = classEnd(pattern, i)
                '(' -> groups.add(false)
                ')' -> if (groups.size > 1) {
                    isGroupEnd = groups.removeAt(groups.lastIndex)
                    if (isGroupEnd) groups[groups.lastIndex] = true
                }
                '|' -> groups[groups.lastIndex] = true
                '*', '+', '{' -> if (pattern[i] != '{' || UNLIMITED.matchesAt(pattern, i)) {
                    if (followsRiskyGroup) return true
                    groups[groups.lastIndex] = true
                }
            }
            i++
        }
        return false
    }

    private fun classEnd(pattern: String, start: Int): Int {
        var i = start + 1
        if (pattern.startsWith("^", i)) i++
        if (pattern.startsWith("]", i)) i++
        while (i < pattern.length && pattern[i] != ']') i += if (pattern[i] == '\\') 2 else 1
        return i
    }

    /**
     * In a thread of its own, because a match cannot be interrupted: a rule that takes too long is
     * left behind and not used again.
     */
    private fun replaceRegexes(source: String): String? {
        if (regexRules.isEmpty() || source.length > MAX_REGEX_TEXT) return null
        val rules = regexRules.toList()
        val progress = Progress()
        val task = worker.submit(Callable {
            rules.foldIndexed(source) { i, text, rule ->
                progress.rule = i
                rule.regex.replace(text) { match ->
                    GROUP.replace(rule.replacement) { match.groupValues.getOrNull(it.groupValues[1].toInt()) ?: it.value }
                }
            }
        })
        val isTooSlow = try {
            return task.get(REGEX_TIMEOUT_MILLIS, TimeUnit.MILLISECONDS).takeIf { it != source }
        } catch (_: TimeoutException) {
            true
        } catch (_: ExecutionException) {
            // It ran out of stack.
            false
        }
        if (isTooSlow) worker = newWorker()
        regexRules.remove(rules[progress.rule])
        ignoredRules++
        return null
    }

    private class Progress {
        @Volatile
        var rule = 0
    }

    private var worker = newWorker()

    /** Its thread ends by itself when it has nothing to do. */
    private fun newWorker() = ThreadPoolExecutor(0, 1, 1, TimeUnit.SECONDS, LinkedBlockingQueue(), ThreadFactory { task ->
        Thread(task, "TranslationRegex").apply { isDaemon = true }
    })

    // -----------------------------------------------------------------------------------------
    // Words and phrases
    // -----------------------------------------------------------------------------------------

    /** In one pass, so that what is already translated is not translated again. */
    private fun replacePhrases(source: String): String? {
        if (phrases.isEmpty()) return null
        val out = StringBuilder(source.length + 16)
        var mark = MARK.find(source)
        var i = 0
        while (i < source.length) {
            val limit = mark?.range?.first ?: source.length
            if (mark != null && i == limit) {
                out.append(mark.value)
                i += mark.value.length
                mark = mark.next()
                continue
            }
            val phrase = phrases[source[i]]?.firstOrNull { (text, _) ->
                i + text.length <= limit && source.startsWith(text, i) &&
                    !isInsideWord(source, i) && !isInsideWord(source, i + text.length)
            }
            if (phrase == null) {
                out.append(source[i++])
            } else {
                out.append(phrase.second)
                i += phrase.first.length
            }
        }
        return out.toString().takeIf { it != source }
    }

    /** Whether [index] cuts a word, in the languages that separate them with spaces. */
    private fun isInsideWord(text: String, index: Int): Boolean =
        index > 0 && index < text.length && isWordLetter(text[index - 1]) && isWordLetter(text[index])

    private fun isWordLetter(c: Char): Boolean = c.isLetterOrDigit() && !DexTranslationFilter.writesWithoutSpaces(c)

    companion object {
        private const val MAX_PATTERN = 500
        private const val MAX_REGEX_TEXT = 2000
        private const val REGEX_TIMEOUT_MILLIS = 400L

        private val UNLIMITED = Regex("""\{\d*,\}""")
        private val GROUP = Regex("""\$(\d)""")

        /** Format marks, variables, tags and addresses: no word inside them is text. */
        private val MARK = Regex(
            """%(?:\d+\$)?[-#+0,(]*\d*(?:\.\d+)?[a-zA-Z%]|\{[^{}]*\}|</?[a-zA-Z][^<>]*>|[a-zA-Z]+://\S+"""
        )
    }
}
