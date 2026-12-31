package me.zhanghai.android.files.provider.ftp.client

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.util.Locale

/**
 * Tells in which encoding an FTP server sends its file names, from the bytes of a listing.
 *
 * UTF-8 is checked strictly first, because text in any other encoding is hardly ever valid UTF-8.
 * The legacy encodings overlap (almost any Chinese name is also "valid" windows-1251), so each one
 * gets a score instead: how much of the text would be made of characters that are common in it.
 * Only the byte structure is looked at, so the result doesn't depend on the converters of the
 * device.
 */
internal object FtpEncodingDetector {
    const val UTF_8 = "UTF-8"
    const val GB18030 = "GB18030"
    const val BIG5 = "Big5"
    const val SHIFT_JIS = "Shift_JIS"
    const val EUC_KR = "EUC-KR"
    const val WINDOWS_1251 = "windows-1251"
    const val WINDOWS_1252 = "windows-1252"

    private const val MAX_LINES = 2000

    /** Decides between encodings that explain the text equally well, and nothing more than that. */
    private const val LOCALE_BONUS = 0.1

    private const val INVALID = -1.0

    // The first one wins a tie.
    private val CANDIDATES = listOf(
        Candidate(GB18030, this::measureGb18030),
        Candidate(BIG5, this::measureBig5),
        Candidate(SHIFT_JIS, this::measureShiftJis),
        Candidate(EUC_KR, this::measureEucKr) { tally ->
            // Hangul only takes a part of the rows of the common Chinese characters, so a text that
            // never leaves that part is Korean as soon as it's long enough not to be by chance.
            if (tally.units >= 8 && tally.average >= 0.95) 0.15 else 0.0
        },
        Candidate(WINDOWS_1251, this::measureWindows1251) { tally ->
            // Same for upper case words, which are pairs of common Chinese characters.
            if (tally.units >= 6 && tally.average >= 0.98) 0.1 else 0.0
        },
        Candidate(WINDOWS_1252, this::measureWindows1252)
    )

    /**
     * @param sample a listing, or names separated by line breaks
     * @return the name of the charset, or `null` if everything is ASCII and there is nothing to
     * tell it from.
     */
    fun detect(sample: ByteArray, locale: Locale = Locale.getDefault()): String? {
        val lines = mutableListOf<ByteArray>()
        var start = 0
        for (index in 0..sample.size) {
            if (index == sample.size || sample[index] == '\n'.code.toByte()) {
                lines += sample.copyOfRange(start, index)
                start = index + 1
            }
        }
        return detect(lines, locale)
    }

    /** @see detect */
    fun detect(lines: List<ByteArray>, locale: Locale = Locale.getDefault()): String? {
        val textLines = lines.asSequence().filter { !isAscii(it) }.take(MAX_LINES).toList()
        if (textLines.isEmpty()) {
            return null
        }
        val legacyLines = textLines.filter { !isStrictUtf8(it) }
        // A few broken names on a UTF-8 server must not garble all the others.
        if (legacyLines.size <= textLines.size - legacyLines.size) {
            return UTF_8
        }
        val localeCharset = getLocaleCharset(locale)
        return CANDIDATES.maxByOrNull {
            it.score(legacyLines) + if (it.charset == localeCharset) LOCALE_BONUS else 0.0
        }!!.charset
    }

    fun isStrictUtf8(bytes: ByteArray): Boolean =
        try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes))
            true
        } catch (e: CharacterCodingException) {
            false
        }

    private fun isAscii(bytes: ByteArray): Boolean = bytes.all { it >= 0 }

    private fun getLocaleCharset(locale: Locale): String? =
        when (locale.language) {
            "zh" -> when {
                locale.script == "Hans" -> GB18030
                locale.script == "Hant" || locale.country in setOf("TW", "HK", "MO") -> BIG5
                else -> GB18030
            }
            "ja" -> SHIFT_JIS
            "ko" -> EUC_KR
            "ru", "uk", "be", "bg", "mk", "sr" -> WINDOWS_1251
            "ca", "da", "de", "es", "fi", "fr", "is", "it", "nb", "nl", "nn", "no", "pt", "sv" ->
                WINDOWS_1252
            else -> null
        }

    private class Candidate(
        val charset: String,
        /** Adds a line to the tally, and returns whether it's valid. */
        private val measure: (ByteArray, Tally) -> Boolean,
        private val getBonus: (Tally) -> Double = { 0.0 }
    ) {
        fun score(lines: List<ByteArray>): Double {
            val total = Tally()
            var invalidLines = 0
            for (line in lines) {
                val tally = Tally()
                if (measure(line, tally)) {
                    total += tally
                } else {
                    ++invalidLines
                }
            }
            if (invalidLines == lines.size) {
                return INVALID
            }
            return total.average + getBonus(total) - invalidLines.toDouble() / lines.size
        }
    }

    private class Tally {
        private var weight = 0.0
        private var bytes = 0

        /** Characters that aren't ASCII. */
        var units = 0
            private set

        val average: Double
            get() = if (bytes > 0) weight / bytes else 0.0

        fun add(unitWeight: Double, length: Int) {
            weight += unitWeight * length
            bytes += length
            ++units
        }

        operator fun plusAssign(other: Tally) {
            weight += other.weight
            bytes += other.bytes
            units += other.units
        }
    }

    /** The unsigned byte, or -1 past either end. */
    private fun ByteArray.at(index: Int): Int =
        if (index in indices) this[index].toInt() and 0xFF else -1

    private fun measureGb18030(line: ByteArray, tally: Tally): Boolean {
        var index = 0
        while (index < line.size) {
            val lead = line.at(index)
            if (lead < 0x80) {
                ++index
                continue
            }
            if (lead !in 0x81..0xFE) {
                return false
            }
            val trail = line.at(index + 1)
            if (trail in 0x30..0x39) {
                if (line.at(index + 2) !in 0x81..0xFE || line.at(index + 3) !in 0x30..0x39) {
                    return false
                }
                tally.add(0.2, 4)
                index += 4
                continue
            }
            if (trail !in 0x40..0xFE || trail == 0x7F) {
                return false
            }
            val weight = when {
                // What GBK added to GB2312.
                lead <= 0xA0 || (lead >= 0xA8 && trail <= 0xA0) -> 0.3
                trail <= 0xA0 -> 0.0
                // Punctuation and full width letters.
                lead <= 0xA3 -> 0.8
                // Kana.
                lead <= 0xA5 -> 0.5
                lead <= 0xA9 -> 0.3
                lead <= 0xAF -> 0.0
                // The common characters, sorted by pronunciation.
                lead <= 0xD7 -> 1.0
                // The others, sorted by radical.
                lead <= 0xF7 -> 0.3
                else -> 0.0
            }
            tally.add(weight, 2)
            index += 2
        }
        return true
    }

    private fun measureBig5(line: ByteArray, tally: Tally): Boolean =
        measureDoubleByte(line, tally) { lead, trail ->
            when {
                lead !in 0xA1..0xF9 || (trail !in 0x40..0x7E && trail !in 0xA1..0xFE) -> INVALID
                lead <= 0xA3 -> 0.7
                lead <= 0xC6 -> 1.0
                lead <= 0xC8 -> 0.0
                else -> 0.3
            }
        }

    private fun measureEucKr(line: ByteArray, tally: Tally): Boolean =
        measureDoubleByte(line, tally) { lead, trail ->
            when {
                lead !in 0xA1..0xFD || trail !in 0xA1..0xFE -> INVALID
                lead <= 0xAC -> 0.5
                lead <= 0xAF -> 0.0
                // Hangul.
                lead <= 0xC8 -> 1.0
                lead == 0xC9 -> 0.0
                // Hanja.
                else -> 0.2
            }
        }

    private inline fun measureDoubleByte(
        line: ByteArray,
        tally: Tally,
        getWeight: (Int, Int) -> Double
    ): Boolean {
        var index = 0
        while (index < line.size) {
            val lead = line.at(index)
            if (lead < 0x80) {
                ++index
                continue
            }
            val weight = getWeight(lead, line.at(index + 1))
            if (weight == INVALID) {
                return false
            }
            tally.add(weight, 2)
            index += 2
        }
        return true
    }

    private fun measureShiftJis(line: ByteArray, tally: Tally): Boolean {
        var index = 0
        while (index < line.size) {
            val lead = line.at(index)
            if (lead < 0x80) {
                ++index
                continue
            }
            if (lead in 0xA1..0xDF) {
                // Half width katakana, which nobody uses anymore.
                tally.add(0.2, 1)
                ++index
                continue
            }
            val trail = line.at(index + 1)
            if ((lead !in 0x81..0x9F && lead !in 0xE0..0xFC)
                || (trail !in 0x40..0x7E && trail !in 0x80..0xFC)) {
                return false
            }
            val weight = when (lead) {
                0x81 -> 0.8
                0x82 -> if (trail in 0x9F..0xF1) 1.0 else 0.6
                0x83 -> if (trail in 0x40..0x96) 1.0 else 0.3
                in 0x88..0x97 -> 0.9
                0x98 -> if (trail <= 0x72) 0.9 else 0.3
                in 0x99..0x9F, in 0xE0..0xEA -> 0.3
                else -> 0.0
            }
            tally.add(weight, 2)
            index += 2
        }
        return true
    }

    private fun isAsciiLetter(byte: Int): Boolean =
        byte in 'A'.code..'Z'.code || byte in 'a'.code..'z'.code

    private fun isCyrillicUpper(byte: Int): Boolean = byte in 0xC0..0xDF || byte == 0xA8

    private fun isCyrillicLower(byte: Int): Boolean = byte in 0xE0..0xFF || byte == 0xB8

    private fun measureWindows1251(line: ByteArray, tally: Tally): Boolean {
        for (index in line.indices) {
            val byte = line.at(index)
            if (byte < 0x80) {
                continue
            }
            if (byte == 0x98) {
                return false
            }
            val previous = line.at(index - 1)
            val weight = when {
                // Words don't mix both alphabets.
                isAsciiLetter(previous) || isAsciiLetter(line.at(index + 1)) -> 0.0
                // Nor do they have an upper case letter after a lower case one.
                isCyrillicUpper(byte) -> if (isCyrillicLower(previous)) 0.0 else 1.0
                isCyrillicLower(byte) -> 1.0
                // Ukrainian, Belarusian, Serbian and Macedonian letters.
                byte in UKRAINIAN_LETTERS -> 0.7
                else -> 0.2
            }
            tally.add(weight, 1)
        }
        return true
    }

    private val UKRAINIAN_LETTERS =
        setOf(0xA1, 0xA2, 0xA3, 0xA5, 0xAA, 0xAF, 0xB2, 0xB3, 0xB4, 0xBA, 0xBC, 0xBF)

    private fun isWesternLetter(byte: Int): Boolean =
        byte in 0xC0..0xFF && byte != 0xD7 && byte != 0xF7

    private fun measureWindows1252(line: ByteArray, tally: Tally): Boolean {
        for (index in line.indices) {
            val byte = line.at(index)
            if (byte < 0x80) {
                continue
            }
            if (byte in WINDOWS_1252_UNDEFINED) {
                return false
            }
            val weight = if (isWesternLetter(byte)) {
                var start = index
                while (isWesternLetter(line.at(start - 1))) {
                    --start
                }
                var end = index + 1
                while (isWesternLetter(line.at(end))) {
                    ++end
                }
                // Accented letters come one or two at a time, among plain ones.
                when {
                    end - start > 2 -> 0.2
                    isAsciiLetter(line.at(start - 1)) || isAsciiLetter(line.at(end)) -> 1.0
                    end - start == 1 -> 0.5
                    else -> 0.2
                }
            } else {
                if (byte in WINDOWS_1252_PUNCTUATION) 0.6 else 0.1
            }
            tally.add(weight, 1)
        }
        return true
    }

    private val WINDOWS_1252_UNDEFINED = setOf(0x81, 0x8D, 0x8F, 0x90, 0x9D)

    private val WINDOWS_1252_PUNCTUATION = setOf(
        0x80, 0x85, 0x91, 0x92, 0x93, 0x94, 0x96, 0x97, 0xA0, 0xA1, 0xA9, 0xAA, 0xAB, 0xAE, 0xB0,
        0xB4, 0xBA, 0xBB, 0xBF
    )
}
