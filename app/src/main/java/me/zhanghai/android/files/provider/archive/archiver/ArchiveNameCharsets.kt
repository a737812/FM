/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import me.zhanghai.android.files.provider.ftp.client.FtpEncodingDetector
import java.nio.charset.Charset
import java.util.Locale

/**
 * Tells in which encoding an archive has the names that aren't UTF-8. Those of a FTP server have
 * the same problem, plus the DOS code pages that Windows still writes in a ZIP.
 */
internal object ArchiveNameCharsets {
    /** Null when there is nothing to tell it from, or this phone can't read what it is. */
    fun detect(names: List<ByteArray>, locale: Locale): Charset? {
        val legacyNames = names.filter { !FtpEncodingDetector.isStrictUtf8(it) }
        if (legacyNames.isEmpty()) return null
        if (isDosCyrillic(legacyNames)) charsetOrNull("IBM866")?.let { return it }
        if (locale.language !in CJK_LANGUAGES && isDosWestern(legacyNames)) {
            (charsetOrNull("IBM850") ?: charsetOrNull("IBM437"))?.let { return it }
        }
        return FtpEncodingDetector.detect(legacyNames, locale)?.let { charsetOrNull(it) }
    }

    private val CJK_LANGUAGES = setOf("zh", "ja", "ko")

    private const val MIN_CYRILLIC_LETTERS = 4

    /** CP866: every high byte is a letter, and no word has an upper case one after a lower case. */
    private fun isDosCyrillic(names: List<ByteArray>): Boolean {
        var letters = 0
        for (name in names) {
            var wasLower = false
            for (byte in name) {
                val c = byte.toInt() and 0xFF
                if (c < 0x80) {
                    wasLower = false
                    continue
                }
                val isUpper = c in 0x80..0x9F || c == 0xF0
                val isLower = c in 0xA0..0xAF || c in 0xE0..0xEF || c == 0xF1
                if (!isUpper && !isLower || isUpper && wasLower) return false
                wasLower = isLower
                ++letters
            }
        }
        return letters >= MIN_CYRILLIC_LETTERS
    }

    /** CP850 and CP437: accented letters one at a time among plain ones, below those of Windows. */
    private fun isDosWestern(names: List<ByteArray>): Boolean {
        var accented = 0
        var plain = 0
        for (name in names) {
            for (index in name.indices) {
                val c = name[index].toInt() and 0xFF
                if (c < 0x80) {
                    if (isAsciiLetter(c)) ++plain
                    continue
                }
                if (c !in 0x80..0xA5) return false
                val previous = if (index > 0) name[index - 1].toInt() and 0xFF else -1
                val next = if (index < name.lastIndex) name[index + 1].toInt() and 0xFF else -1
                if (previous >= 0x80 || next >= 0x80) return false
                if (!isAsciiLetter(previous) && !isAsciiLetter(next)) return false
                ++accented
            }
        }
        return accented > 0 && plain >= accented * 3
    }

    private fun isAsciiLetter(c: Int): Boolean = c in 'A'.code..'Z'.code || c in 'a'.code..'z'.code

    private fun charsetOrNull(name: String): Charset? =
        try {
            if (Charset.isSupported(name)) Charset.forName(name) else null
        } catch (e: IllegalArgumentException) {
            null
        }
}
