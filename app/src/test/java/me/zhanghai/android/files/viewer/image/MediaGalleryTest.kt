/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import me.zhanghai.android.files.viewer.image.MediaGallery.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaGalleryTest {
    private fun kindOf(name: String): Kind = when (name.substringAfterLast('.')) {
        "jpg", "png" -> Kind.IMAGE
        "mp4", "mkv" -> Kind.VIDEO
        else -> Kind.OTHER
    }

    private fun pages(
        names: List<String>, opened: String, max: Int = 1000, withVideos: Boolean = true
    ): Pair<List<String>, Int> = MediaGallery.pages(names, opened, max, withVideos, { it }, ::kindOf)

    @Test
    fun imagesAndVideosAreMixedInTheOrderOfTheList() {
        val names = listOf("z.jpg", "b.mp4", "notes.txt", "a.png", "c.mkv", "song.mp3")
        assertEquals(listOf("z.jpg", "b.mp4", "a.png", "c.mkv") to 2, pages(names, "a.png"))
    }

    @Test
    fun withoutVideosOnlyTheImages() {
        // In an archive.
        val names = listOf("a.jpg", "b.mp4", "c.jpg")
        assertEquals(listOf("a.jpg", "c.jpg") to 1, pages(names, "c.jpg", withVideos = false))
    }

    @Test
    fun theOpenedFileIsAlwaysAPage() {
        val names = listOf("a.jpg", "photo", "b.jpg")
        assertEquals(listOf("a.jpg", "photo", "b.jpg") to 1, pages(names, "photo"))
    }

    @Test
    fun aHugeFolderIsCutAroundTheOpenedFile() {
        val names = (0 until 5000).map { if (it % 3 == 0) "$it.mp4" else "$it.jpg" }
        for (opened in listOf(0, 1, 2500, 4999)) {
            val (pages, index) = pages(names, names[opened])
            assertEquals(1000, pages.size)
            assertEquals(names[opened], pages[index])
            // Still the same files in a row, videos included.
            val first = names.indexOf(pages[0])
            assertEquals(names.subList(first, first + 1000), pages)
            assertTrue(pages.any { it.endsWith(".mp4") })
        }
    }
}
