/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.dex

/**
 * Tells the texts a user reads from the ones the code works with, among the strings of a DEX.
 *
 * Most strings of the code are keys, names, paths, queries... and an app stops working when one of
 * them changes, so a doubtful one counts as technical: "Show all strings" still lists it. What is
 * written in another alphabet or with accents is nearly always text, since code is ASCII.
 */
object DexTranslationFilter {

    /** printf (`%s`, `%1$d`, `%.2f`, `%tY`), MessageFormat (`{0}`) and named (`{x}`) marks. */
    private val FORMAT_TOKEN = Regex(
        """%%|%(?:\d+\$)?[-#+0,(]*\d*(?:\.\d+)?(?:[tT][a-zA-Z]|[a-zA-Z])|\$?\{[\w.]*(?:,[^{}]*)?\}"""
    )

    /** The tags that Html.fromHtml() reads: what is between them is text. */
    private val INLINE_TAG = Regex(
        """</?(?:a|b|i|u|s|p|br|hr|em|tt|li|ul|ol|big|del|div|sub|sup|font|span|small|strike|strong|h[1-6])(?:\s[^<>]*)?/?>""",
        RegexOption.IGNORE_CASE
    )
    private val ANY_TAG = Regex("""<[/?!]?[A-Za-z][^<>]*>|<!--|-->|/>""")

    private val SCHEME = Regex("""^[A-Za-z][A-Za-z0-9+.\-]*://.*""", RegexOption.DOT_MATCHES_ALL)
    /** With something after the colon: "File:" and "About:" are labels. */
    private val OPAQUE_URI = Regex(
        """^(?:mailto|tel|sms|smsto|mms|geo|data|market|package|javascript|about|urn|blob|file|http|https|content|intent):\S+""",
        RegexOption.IGNORE_CASE
    )
    /** In lower case, as they are written: "Audio/Video" is a label. */
    private val MIME = Regex(
        """^(?:application|audio|chemical|font|image|message|model|multipart|text|video|vnd|x-[\w\-]+)/[\w.+*\-]+(?:\s*;.*)?$"""
    )
    private val JSON = Regex("""^\s*[\[{]\s*["\[{].*|.*"[\w.\-]+"\s*:.*""", RegexOption.DOT_MATCHES_ALL)

    private val SQL_START = Regex(
        """^(?:SELECT\s.*\sFROM\s.*|SELECT\s+(?:[*(]|\w+\().*|INSERT\s+(?:OR\s+\w+\s+)?INTO\s.*|REPLACE\s+INTO\s.*|""" +
            """UPDATE\s+(?:OR\s+\w+\s+)?\S+\s+SET\s.*|DELETE\s+FROM\s.*|PRAGMA\s.*|""" +
            """CREATE\s+(?:TEMP|TEMPORARY|TABLE|UNIQUE|INDEX|VIEW|TRIGGER|VIRTUAL)\s.*|ALTER\s+TABLE\s.*|""" +
            """DROP\s+(?:TABLE|INDEX|VIEW|TRIGGER)\s.*|ATTACH\s+DATABASE.*|DETACH\s+DATABASE.*|""" +
            """BEGIN\s+(?:TRANSACTION|IMMEDIATE|EXCLUSIVE|DEFERRED).*|ROLLBACK\s+TO\s.*|RELEASE\s+SAVEPOINT\s.*)$""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val SQL_PIECE = Regex(
        """(?:[<>=]|\bLIKE)\s*\(?\s*\?|\bIN\s*\(\s*\?|\b(?:ORDER|GROUP) BY [a-z_`"]|\bWHERE [a-z_(`"]|""" +
            """\bJOIN [a-z_`"]|\bNOT NULL\b|\bPRIMARY KEY\b|\bFOREIGN KEY\b"""
    )
    /** What tells a query in lower case from "delete from history". */
    private val SQL_SIGN = Regex("""[*=_?()]""")

    /** Source code: shaders, scripts, regular expressions, conditions. */
    private val CODE = Regex(
        """\bgl_\w+|\bvoid main\b|;\s*\n|\);|\};|\{\s*\n|&&|\|\||==|!=|=>|\\[dwsDWSbB]|\[\^|\(\?[:=!<i]|\bfunction\s*\("""
    )
    /** A range of characters in a regular expression: `[a-z]`, `[а-я]`. */
    private val CHARACTER_RANGE = Regex("""\[\^?\S-\S""")
    /** `Person(name=`, `, age=`, `State{id=`: the pieces of toString(). */
    private val TO_STRING_PIECE = Regex("""=\s*$|^\W*[\w$.]+\s*[({\[]\s*[\w$]+\s*=.*""", RegexOption.DOT_MATCHES_ALL)

    private val DATE_PATTERN = Regex("""^(?:[GyMLdEHhKkmsSzZXT]|\ba\b|'[^']*'|[^A-Za-z'])+$""")
    private val DATE_FIELD = Regex("""yy|MM|dd|HH|hh|mm|ss|EEE""")
    private val HEX_GROUPS = Regex("""^[0-9A-Fa-f]{2}(?:[\s:]+[0-9A-Fa-f]{2}){3,}$""")
    private val SHELL = Regex(
        """^(?:su|sh|cmd|chmod|chown|rm|cp|mv|cat|mount|umount|echo|logcat|getprop|setprop|dumpsys|ls|ps|kill|mkdir|ln|dd|iptables)\s+[-/$\d].*|""" +
            """^(?:pm|am)\s+(?:-|install|uninstall|list|path|grant|revoke|clear|enable|disable|hide|start|broadcast|force-stop|kill).*""",
        RegexOption.DOT_MATCHES_ALL
    )
    /** Written by the Kotlin and Java compilers in every app: nobody reads them. */
    private val COMPILER_TEXT = listOf(
        "null cannot be cast to non-null type",
        "Parameter specified as non-null is null",
        "lateinit property ",
        "call to 'resume' before 'invoke' with coroutine",
        "Super calls with default arguments not supported"
    )

    private val DESCRIPTOR = Regex("""^\[*L[\w/$\-]+;$|^\(\S*\)\[*(?:[VZBSCIJFD]|L\S+;)$|^\[+[ZBSCIJFD]$""")
    private val DOTTED_NAME = Regex("""^[\w$\-]+(?:\.[\w$*\-]+)+$""")
    /** A path and what follows it: "/system/bin/sh -c id". */
    private val PATH_START = Regex("""^/\w[\w.\-]*/.*""", RegexOption.DOT_MATCHES_ALL)
    /** "On/Off" and "Play/Pause" are not paths... */
    private val CHOICE = Regex("""^[A-Z][a-z]+(?:/[A-Z][a-z]+)+[.:!?]*$""")
    /** ...but "Europe/Madrid" is a key. */
    private val TIME_ZONE = Regex(
        """^(?:Africa|America|Antarctica|Arctic|Asia|Atlantic|Australia|Brazil|Canada|Chile|Etc|Europe|Indian|Mexico|Pacific|US)/.*"""
    )
    /** One word with the marks around it: `"Cancel"`, `Email:`, `Loading...`. */
    private val SINGLE_WORD = Regex("""^[\s"'(\[*•–\-]*([A-Za-z]+(?:'[a-z]+)?(?:-[A-Za-z]+)*)([\s.,:;!?)\]"'*…\-]*)$""")
    private val HYPHENATED_UI = setOf("wi-fi", "pop-up", "log-in", "sign-in", "sign-up", "sign-out", "log-out", "check-in")
    private val HEADER_NAMES = setOf("Authorization", "Bearer", "Cookie", "Referer")

    private val WHITESPACE = Regex("""\s+""")
    private val WORD_EDGES =
        charArrayOf('"', '\'', '(', ')', '[', ']', '.', ',', ':', ';', '!', '?', '*', '-', '…', '•', '“', '”', '’', '«', '»')
    /** snake_case, camelCase, dotted.name, /path, key=value, a1b2c3d4. */
    private val TECHNICAL_WORD = Regex(
        """.*[_=$\\{}|<>@#].*|[a-z]+[A-Z]\w*|[\w$\-]+(?:\.[\w$\-]+)+|/\S*|\S*/\S*/\S*|(?=.*\d)(?=.*[A-Za-z])[A-Za-z\d]{8,}"""
    )

    private const val MAX_LENGTH = 5000
    private const val MAX_WORD = 30
    private const val MAX_FOREIGN_WORD = 64
    private const val MAX_DATE_PATTERN = 64

    /** True when [text] looks like something shown to the user. */
    fun isTranslatable(text: String): Boolean {
        if (text.length > MAX_LENGTH || hasBinaryData(text)) return false
        val trimmed = text.trim()
        if (trimmed.length < 2 || isAddress(trimmed) || isStructured(trimmed)) return false

        // From here on, only what is left without its HTML and its format marks.
        val withoutTags = INLINE_TAG.replace(trimmed, " ")
        if (ANY_TAG.containsMatchIn(withoutTags)) return false
        val body = FORMAT_TOKEN.replace(withoutTags, " ").trim()
        if (!hasWord(body) || CHARACTER_RANGE.containsMatchIn(trimmed)) return false
        if (body.any { it.isLetter() && it.code > 0x7f }) return isForeignText(body)

        if (isCode(trimmed)) return false
        val words = body.split(WHITESPACE)
        if (words.size > 1) return isPhrase(words)
        // "%d items" and " items" (joined to a number by the code) are text; "items" is a key.
        return isInterfaceWord(body, inPhrase = text.any { it.isWhitespace() })
    }

    /** Descriptors of protobuf, tables of parsers and the like, kept in strings. */
    private fun hasBinaryData(text: String): Boolean {
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c < ' ' && c != '\n' && c != '\r' && c != '\t' -> return true
                c in '\u007f'..'\u009f' || c == '\ufffe' || c == '\uffff' -> return true
                c.isHighSurrogate() -> {
                    if (i + 1 >= text.length || !text[i + 1].isLowSurrogate()) return true
                    i++
                }
                c.isLowSurrogate() -> return true
            }
            i++
        }
        return false
    }

    /** URLs, MIME types, paths, descriptors and names with dots. */
    private fun isAddress(text: String): Boolean {
        if (SCHEME.matches(text) || MIME.matches(text)) return true
        if (text.any { it.isWhitespace() }) {
            return PATH_START.matches(text) || text.startsWith("Mozilla/")
        }
        return OPAQUE_URI.matches(text) || text.startsWith("www.", ignoreCase = true) ||
            DESCRIPTOR.matches(text) || DOTTED_NAME.matches(text) ||
            ('/' in text && "</" !in text && "/>" !in text && isPath(text))
    }

    private fun isPath(text: String): Boolean {
        if (text.any { it.isLetter() && it.code > 0x7f }) {
            return text.startsWith("/") || text.startsWith("./") || text.endsWith("/")
        }
        return !CHOICE.matches(text) || TIME_ZONE.matches(text)
    }

    /** SQL, JSON, keys, dates and commands. */
    private fun isStructured(text: String): Boolean {
        if (text.startsWith("-----BEGIN") || text.startsWith("-----END")) return true
        if (JSON.matches(text) || HEX_GROUPS.matches(text) || SHELL.matches(text)) return true
        if (SQL_PIECE.containsMatchIn(text)) return true
        if (SQL_START.matches(text)) {
            // "Delete from history" and "Select an app from the list" are written by people.
            val verb = text.takeWhile { it.isLetter() }
            if (verb.none { it.isLowerCase() }) return true
            if (verb.none { it.isUpperCase() } && SQL_SIGN.containsMatchIn(text)) return true
        }
        return text.length <= MAX_DATE_PATTERN && DATE_FIELD.containsMatchIn(text) && DATE_PATTERN.matches(text)
    }

    private fun isCode(text: String): Boolean =
        CODE.containsMatchIn(text) || TO_STRING_PIECE.containsMatchIn(text) ||
            COMPILER_TEXT.any { text.startsWith(it) }

    /** Two letters together, or one that can be a whole word in its language ("%d天"). */
    private fun hasWord(text: String): Boolean {
        var previous = false
        for (c in text) {
            val letter = c.isLetter()
            if (letter && (previous || c.code >= 0x2e80)) return true
            previous = letter
        }
        return false
    }

    /** Written with accents or in another alphabet, and not a table of characters. */
    private fun isForeignText(text: String): Boolean =
        text.split(WHITESPACE).none { word ->
            word.length > MAX_FOREIGN_WORD && word.none { writesWithoutSpaces(it) }
        }

    /** Chinese, Japanese, Korean, Thai, Lao, Burmese and Khmer. */
    fun writesWithoutSpaces(c: Char): Boolean =
        c.code >= 0x2e80 || c in '\u0e00'..'\u0eff' || c in '\u1000'..'\u109f' || c in '\u1780'..'\u17ff'

    /** Several words: text unless half of them or more are identifiers. */
    private fun isPhrase(words: List<String>): Boolean {
        var plain = 0
        var technical = 0
        for (word in words) {
            val bare = word.trim(*WORD_EDGES)
            when {
                bare.length > MAX_WORD || TECHNICAL_WORD.matches(bare) -> technical++
                bare.any { it.isLetter() } -> plain++
            }
        }
        return plain > technical
    }

    /** A single ASCII word: the hardest case, as keys, enum names and log tags look alike. */
    private fun isInterfaceWord(text: String, inPhrase: Boolean): Boolean {
        val match = SINGLE_WORD.matchEntire(text) ?: return CHOICE.matches(text)
        val word = match.groupValues[1]
        val marks = match.groupValues[2]
        if (word.length !in 2..MAX_WORD) return false
        val capitalized = word[0].isUpperCase() && word.drop(1).none { it.isUpperCase() }
        // "Sign-in" and "E-mail" but not "Content-Type" nor "read-only".
        if ('-' in word) return capitalized || word.lowercase() in HYPHENATED_UI
        if (word == "OK") return true
        if (capitalized) return word !in HEADER_NAMES
        if (word.any { it.isUpperCase() }) return false
        // "loading..." and "done!" are said to somebody.
        return (inPhrase && word.length >= 3) || marks.any { it == '!' || it == '?' || it == '…' } || "..." in marks
    }
}
