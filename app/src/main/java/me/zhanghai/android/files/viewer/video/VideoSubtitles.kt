/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import androidx.media3.common.MimeTypes
import java.util.Locale

/**
 * Pure matching and MIME-type mapping for external local subtitle files (`.srt`, `.vtt`, `.ass`, `.ssa`).
 */
object VideoSubtitles {
    private val EXTENSION_PRIORITY = listOf("ass", "ssa", "srt", "vtt")
    val SUPPORTED_EXTENSIONS: Set<String> = EXTENSION_PRIORITY.toSet()

    fun mimeTypeForFileName(name: String): String? =
        when (name.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "srt" -> MimeTypes.APPLICATION_SUBRIP
            "vtt" -> MimeTypes.TEXT_VTT
            "ass", "ssa" -> MimeTypes.TEXT_SSA
            else -> null
        }

    fun isSubtitleFile(name: String): Boolean = mimeTypeForFileName(name) != null

    /**
     * Finds the best matching subtitle file name among [siblingFileNames] for [videoFileName]:
     * 1. Exact stem match (`movie.mp4` -> `movie.ass` / `movie.srt` / `movie.vtt`).
     * 2. Stem + tag match (`movie.mp4` -> `movie.en.srt` / `movie.zh.ass`).
     */
    fun findMatchingSubtitle(videoFileName: String, siblingFileNames: Iterable<String>): String? {
        val dot = videoFileName.lastIndexOf('.')
        val stem = if (dot > 0) videoFileName.substring(0, dot) else videoFileName
        if (stem.isEmpty()) return null
        val stemLower = stem.lowercase(Locale.ROOT)
        val candidates = siblingFileNames.filter { isSubtitleFile(it) }
        if (candidates.isEmpty()) return null

        val exactMatches = candidates.filter { name ->
            val subDot = name.lastIndexOf('.')
            subDot > 0 && name.substring(0, subDot).equals(stem, ignoreCase = true)
        }
        if (exactMatches.isNotEmpty()) {
            return exactMatches.minByOrNull { priorityOf(it) }
        }

        val prefix = "$stemLower."
        val taggedMatches = candidates.filter { name ->
            val subDot = name.lastIndexOf('.')
            subDot > prefix.length && name.substring(0, subDot).lowercase(Locale.ROOT).startsWith(prefix)
        }
        if (taggedMatches.isNotEmpty()) {
            return taggedMatches.minByOrNull { priorityOf(it) }
        }
        return null
    }

    /** Lists all subtitle files in [siblingFileNames], putting matching ones first. */
    fun listSiblingSubtitles(videoFileName: String, siblingFileNames: Iterable<String>): List<String> {
        val dot = videoFileName.lastIndexOf('.')
        val stemLower = (if (dot > 0) videoFileName.substring(0, dot) else videoFileName).lowercase(Locale.ROOT)
        return siblingFileNames
            .filter { isSubtitleFile(it) }
            .sortedWith(
                compareBy<String>(
                    { !it.lowercase(Locale.ROOT).startsWith("$stemLower.") },
                    { priorityOf(it) },
                    { it.lowercase(Locale.ROOT) }
                )
            )
    }

    private fun priorityOf(name: String): Int {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return EXTENSION_PRIORITY.indexOf(ext).takeIf { it >= 0 } ?: EXTENSION_PRIORITY.size
    }
}
