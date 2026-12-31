/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import me.zhanghai.android.libarchive.Archive

/**
 * Compression levels of the "Create archive" dialog (Valknut_77 request, like MP/MT Manager):
 * Store, Fastest, Fast, Normal, Maximum and Ultra, turned into libarchive's 0–9 levels.
 * Normal is libarchive's own default, so archives made before keep the same size.
 */
object CompressionLevels {
    const val STORE = 0
    const val FASTEST = 1
    const val FAST = 2
    const val NORMAL = 3
    const val MAXIMUM = 4
    const val ULTRA = 5
    const val COUNT = 6

    /** libarchive's default: no option is set. */
    const val LIBARCHIVE_DEFAULT = -1

    private const val LZMA_ULTRA_MIN_RAM = 6L * 1024 * 1024 * 1024

    /** xz and 7z (LZMA2) need hundreds of MB at presets 8–9 (674 MB at 9). */
    fun isLzma(format: Int, filter: Int): Boolean =
        format == Archive.FORMAT_7ZIP || filter == Archive.FILTER_XZ

    /**
     * The libarchive level (0–9, 1–19 for zstd) of [choice] for an archive of [format] and [filter]
     * on a device with [totalRamBytes] of memory: LZMA presets stop at 7 (186 MB) unless the phone
     * has 6 GB.
     */
    fun libarchiveLevel(choice: Int, format: Int, filter: Int, totalRamBytes: Long): Int {
        when (filter) {
            // Its own scale, with 3 by default. From 20 on, unpacking takes far more memory too.
            Archive.FILTER_ZSTD -> return when (choice) {
                STORE, FASTEST -> 1
                FAST -> 2
                MAXIMUM -> 12
                ULTRA -> 19
                else -> LIBARCHIVE_DEFAULT
            }
            // Already 9 by default: the others are only faster.
            Archive.FILTER_BZIP2 -> return when (choice) {
                STORE, FASTEST -> 1
                FAST -> 5
                else -> LIBARCHIVE_DEFAULT
            }
            // 1 by default; from 3 on it is LZ4 HC, slower and smaller.
            Archive.FILTER_LZ4 -> return when (choice) {
                MAXIMUM -> 6
                ULTRA -> 9
                else -> LIBARCHIVE_DEFAULT
            }
        }
        val lzma = isLzma(format, filter)
        return when (choice) {
            STORE -> 0
            FASTEST -> 1
            FAST -> 3
            NORMAL -> LIBARCHIVE_DEFAULT
            MAXIMUM -> if (lzma) 7 else 8
            ULTRA -> if (lzma && totalRamBytes < LZMA_ULTRA_MIN_RAM) 7 else 9
            else -> LIBARCHIVE_DEFAULT
        }
    }

    class Option(val filter: Boolean, val module: String, val key: String, val value: String)

    /** The libarchive options that set [level] (from [libarchiveLevel]) for [format]/[filter]. */
    fun options(format: Int, filter: Int, level: Int): List<Option> {
        val levels = if (filter == Archive.FILTER_ZSTD) 1..19 else 0..9
        if (level !in levels) return emptyList()
        return when {
            format == Archive.FORMAT_ZIP -> if (level == 0) {
                listOf(Option(false, "zip", "compression", "store"))
            } else {
                listOf(
                    Option(false, "zip", "compression", "deflate"),
                    Option(false, "zip", "compression-level", level.toString())
                )
            }
            format == Archive.FORMAT_7ZIP -> if (level == 0) {
                listOf(Option(false, "7zip", "compression", "store"))
            } else {
                listOf(Option(false, "7zip", "compression-level", level.toString()))
            }
            else -> {
                val module = filterModule(filter) ?: return emptyList()
                listOf(Option(true, module, "compression-level", level.toString()))
            }
        }
    }

    private fun filterModule(filter: Int): String? = when (filter) {
        Archive.FILTER_GZIP -> "gzip"
        Archive.FILTER_BZIP2 -> "bzip2"
        Archive.FILTER_XZ -> "xz"
        Archive.FILTER_LZ4 -> "lz4"
        Archive.FILTER_ZSTD -> "zstd"
        else -> null
    }
}
