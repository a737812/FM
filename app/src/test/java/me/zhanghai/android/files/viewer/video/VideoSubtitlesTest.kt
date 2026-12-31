/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.video

import androidx.media3.common.MimeTypes
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoSubtitlesTest {
    @Test
    fun mapsSubtitleExtensionsToMedia3MimeTypes() {
        assertEquals(MimeTypes.APPLICATION_SUBRIP, VideoSubtitles.mimeTypeForFileName("movie.srt"))
        assertEquals(MimeTypes.TEXT_VTT, VideoSubtitles.mimeTypeForFileName("movie.VTT"))
        assertEquals(MimeTypes.TEXT_SSA, VideoSubtitles.mimeTypeForFileName("anime.ass"))
        assertEquals(MimeTypes.TEXT_SSA, VideoSubtitles.mimeTypeForFileName("anime.ssa"))
        assertNull(VideoSubtitles.mimeTypeForFileName("movie.mp4"))
        assertNull(VideoSubtitles.mimeTypeForFileName("readme.txt"))
    }

    @Test
    fun autoMatchesExactStemBeforeTaggedSubtitle() {
        val siblings = listOf("movie.en.srt", "movie.srt", "movie.ass", "other.srt", "movie.mp4")
        assertEquals("movie.ass", VideoSubtitles.findMatchingSubtitle("movie.mp4", siblings))
        assertEquals("movie.en.srt", VideoSubtitles.findMatchingSubtitle("movie.mp4", listOf("movie.en.srt", "other.srt")))
        assertNull(VideoSubtitles.findMatchingSubtitle("movie.mp4", listOf("other.srt", "movie.mp4")))
    }

    @Test
    fun holdSpeedNormalizesToSupportedPresets() {
        assertEquals(2f, VideoGestures.normalizeHoldSpeed(2f), 0.001f)
        assertEquals(5f, VideoGestures.normalizeHoldSpeed(5f), 0.001f)
        assertEquals(1.5f, VideoGestures.normalizeHoldSpeed(0.5f), 0.001f)
        assertEquals(5f, VideoGestures.normalizeHoldSpeed(8f), 0.001f)
    }

    @Test
    fun openAsDialogUsesThemeColorsNotHardcodedDark() {
        val resDir = listOf(File("src/main/res"), File("app/src/main/res")).first { it.isDirectory }
        val bg = resDir.resolve("drawable/open_as_dialog_background.xml").readText()
        assertFalse("open_as_dialog_background must not hardcode #2D2D2D", bg.contains("#2D2D2D"))
        assertTrue(bg.contains("?attr/colorSurface"))

        val dialog = resDir.resolve("layout/open_file_as_dialog.xml").readText()
        assertFalse("open_file_as_dialog must not hardcode #FFFFFF title", dialog.contains("#FFFFFF"))
        assertTrue(dialog.contains("?android:attr/textColorPrimary"))

        val item = resDir.resolve("layout/open_file_as_item.xml").readText()
        assertFalse("open_file_as_item must not hardcode #EAEAEA", item.contains("#EAEAEA"))
        assertTrue(item.contains("?android:attr/textColorPrimary"))
    }
}
