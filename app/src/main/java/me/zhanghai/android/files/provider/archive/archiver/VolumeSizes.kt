/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.math.BigDecimal

/** The sizes that "Split into volumes" offers. As in 7-Zip, 1 MB is 1024 × 1024 bytes. */
object VolumeSizes {
    const val KB = 1024L
    const val MB = 1024 * KB
    const val GB = 1024 * MB

    /** The archive is not split. */
    const val NONE = 0L

    val PRESETS = listOf(10 * MB, 50 * MB, 100 * MB, 500 * MB, GB)

    /** Smaller volumes only fill the folder with files. */
    const val MIN = 64 * KB

    private const val MAX = 1024 * GB

    /**
     * The bytes of a size typed by the user, "1.5" or "1,5" of [unit]; null when it is not a
     * number, or not one between [MIN] and 1 TB.
     */
    fun parse(text: String, unit: Long): Long? {
        val number = text.trim().replace(',', '.').toBigDecimalOrNull() ?: return null
        val bytes = number * BigDecimal.valueOf(unit)
        if (bytes < BigDecimal.valueOf(MIN) || bytes > BigDecimal.valueOf(MAX)) return null
        return bytes.toLong()
    }
}
