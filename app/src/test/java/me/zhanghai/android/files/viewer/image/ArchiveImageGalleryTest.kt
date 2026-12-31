/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.image

import java8.nio.file.Path
import me.zhanghai.android.files.coil.ArchiveThumbnailPolicy
import me.zhanghai.android.files.file.asMimeType
import me.zhanghai.android.files.file.isViewableImage
import me.zhanghai.android.files.provider.archive.ArchiveFileSystem
import me.zhanghai.android.files.provider.archive.ArchiveFileSystemProvider
import me.zhanghai.android.files.provider.archive.ArchivePath
import me.zhanghai.android.files.provider.archive.NestedArchiveCache
import me.zhanghai.android.files.provider.archive.archiver.IndexedZipEntry
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.ByteStringPath
import me.zhanghai.android.files.provider.common.toByteString
import me.zhanghai.android.files.util.UriListCodec
import me.zhanghai.android.files.viewer.video.VideoPlaylist
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.URLEncoder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.random.Random

/** The images of an archive's folder in the viewer, to swipe through (灰调蓝, TG #1265). */
class ArchiveImageGalleryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val pages = (1..12).associate { "comic/page%02d.png".format(it) to png(it) }

    /** A PNG header with an alpha channel, then noise that does not pack. */
    private fun png(seed: Int): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 13) +
            "IHDR".toByteArray() + byteArrayOf(0, 0, 0, 8, 0, 0, 0, 8, 8, 6, 0, 0, 0) +
            Random(seed).nextBytes(200_000)

    private fun comic(): File = File(folder.root, "comic.cbz").apply {
        ZipOutputStream(outputStream()).use { zip ->
            for ((name, bytes) in pages) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(bytes)
                zip.closeEntry()
            }
        }
    }

    private fun unpack(archive: File, name: String, directory: File, max: Long): File =
        NestedArchiveCache.getOrCopy(
            directory, NestedArchiveCache.fileName(NestedArchiveCache.key(name), name),
            pages.getValue(name).size.toLong(), { Long.MAX_VALUE }, max
        ) {
            IndexedZipEntry.open(
                archive, name, pages.getValue(name).size.toLong(), Charsets.UTF_8
            ) ?: throw IOException(name)
        }!!

    @Test
    fun everyPageOfAZipIsReadBackAndTheCopiesStayUnderTheirLimit() {
        val archive = comic()
        val directory = File(folder.root, "pages")
        val max = 900_000L
        for ((name, bytes) in pages) {
            val file = unpack(archive, name, directory, max)
            assertArrayEquals(bytes, file.readBytes())
            // The type is told by the extension too.
            assertTrue(file.name.endsWith(".png"))
            assertTrue(ImageDisplayPlan.hasTransparency(file.readBytes().copyOf(1024)))
            assertTrue(directory.listFiles()!!.sumOf { it.length() } <= max)
        }
        assertTrue(ArchiveThumbnailPolicy.canSkipEntries(archive.readBytes().copyOf(512)))
    }

    @Test
    fun aDamagedPageFailsAloneAndLeavesNoCopy() {
        val archive = comic()
        // The data of the first page.
        RandomAccessFile(archive, "rw").use { it.seek(50_000); it.write(ByteArray(64) { 0x55 }) }
        val directory = File(folder.root, "pages")
        val names = pages.keys.toList()
        val result = runCatching { unpack(archive, names[0], directory, 1L shl 30) }
        assertTrue(result.exceptionOrNull() is IOException)
        assertEquals(0, directory.listFiles()!!.size)
        val file = unpack(archive, names[1], directory, 1L shl 30)
        assertArrayEquals(pages[names[1]], file.readBytes())
    }

    @Test
    fun aLongComicIsAWindowAroundTheTappedPage() {
        val files = (1..2500).flatMap { listOf("p$it.jpg" to "image/jpeg", "p$it.psd" to "image/vnd.adobe.photoshop") } +
            ("ComicInfo.xml" to "text/xml")
        val images = files.filter { it.second.asMimeType().isViewableImage }.map { it.first }
        assertEquals(2500, images.size)
        val (window, position) = VideoPlaylist.window(images, "p1800.jpg", 1000)
        assertEquals(1000, window.size)
        assertEquals("p1800.jpg", window[position])
        assertEquals("p1801.jpg", window[position + 1])
        assertEquals("p1799.jpg", window[position - 1])
    }

    @Test
    fun theWindowFitsInAnIntentWithALongNonAsciiPath() {
        fun encode(text: String) = URLEncoder.encode(text, "UTF-8")
        val archive = "file:///storage/emulated/0/" + encode("漫画収集/とても長い名前のフォルダー/".repeat(4)) + ".zip"
        val uris = (1..1000).map { "archive:///${encode(archive)}?${encode("/第一巻/ページ $it.jpg")}" }
        assertTrue(uris.sumOf { it.length } > 1_000_000)
        val bytes = UriListCodec.encode(uris)
        assertTrue("${bytes.size} bytes", bytes.size < 100_000)
        assertEquals(uris, UriListCodec.decode(bytes))
        assertEquals(emptyList<String>(), UriListCodec.decode(UriListCodec.encode(emptyList())))
    }

    @Test
    fun imagesInAnArchiveAreNotDeletedAndAreSharedAsCopies() {
        val local: Path = ByteStringPath("/sdcard/a.jpg".toByteString())
        val archiveFile = ByteStringPath("/sdcard/comic.zip".toByteString())
        val fileSystem = ArchiveFileSystem(ArchiveFileSystemProvider, archiveFile)
        val archived: Path = ArchivePath(fileSystem, "/comic/a.jpg".toByteString())
        assertTrue(archived.isArchivePath)
        assertFalse(local.isArchivePath)
        assertFalse(ImageViewerActions.canDelete(listOf(archived)))
        assertTrue(ImageViewerActions.sharesCopies(listOf(local, archived)))
        assertTrue(ImageViewerActions.canDelete(listOf(local)))
        assertFalse(ImageViewerActions.sharesCopies(listOf(local)))
    }
}
