/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.diskanalysis

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger

/** Disk analysis (#46): categories, totals by folder, the largest files, and its limits. */
class DiskAnalyzerTest {
    private val files = mapOf(
        "/s/DCIM/a.JPG" to 100L, "/s/DCIM/Camera/b.mp4" to 5000L, "/s/DCIM/Camera/c.jpg" to 300L,
        "/s/Music/d.mp3" to 700L, "/s/app.apk" to 900L, "/s/notes" to 10L, "/s/Download/e.zip" to 2000L
    )

    private val reader = DiskAnalyzer.Reader { folder, visitor ->
        val folders = HashSet<String>()
        for ((path, bytes) in files) {
            if (!path.startsWith("$folder/")) continue
            val rest = path.removePrefix("$folder/")
            if ('/' in rest) folders.add(rest.substringBefore('/')) else visitor.onFile(rest, bytes)
        }
        if (folder == "/s") folders.add("locked")
        folders.forEach(visitor::onFolder)
        !folder.endsWith("/locked")
    }

    private fun analyze() = DiskAnalyzer(reader).analyze("/s") { false }!!

    @Test
    fun categoriesComeFromTheExtension() {
        assertEquals(FileCategory.IMAGES, FileCategory.of("IMG_1.JPG"))
        assertEquals(FileCategory.VIDEO, FileCategory.of("movie.part1.mkv"))
        assertEquals(FileCategory.AUDIO, FileCategory.of("a.Opus"))
        assertEquals(FileCategory.DOCUMENTS, FileCategory.of("a.pdf"))
        assertEquals(FileCategory.APK, FileCategory.of("a.xapk"))
        assertEquals(FileCategory.ARCHIVES, FileCategory.of("a.tar.gz"))
        for (name in listOf("README", ".jpg", "a.", "a.unknownlong", "a.bin")) {
            assertEquals(name, FileCategory.OTHER, FileCategory.of(name))
        }
    }

    @Test
    fun largestItemsKeepsOnlyTheLargestOnes() {
        val random = Random(46)
        val sizes = List(20_000) { random.nextInt(1_000_000).toLong() }
        val largest = LargestItems<Long>(25)
        val created = AtomicInteger()
        for (size in sizes) largest.offer(size) { created.incrementAndGet(); size }
        assertEquals(sizes.sortedDescending().take(25), largest.sorted())
        assertTrue("made ${created.get()} of 20000", created.get() < 1000)
    }

    @Test
    fun addsUpByCategoryAndFolder() {
        val usage = analyze()
        assertEquals(9010, usage.root.bytes)
        assertEquals(7, usage.root.files)
        assertEquals(910, usage.root.ownBytes)
        assertEquals(400, usage.categoryBytes[FileCategory.IMAGES.ordinal])
        assertEquals(2, usage.categoryFiles[FileCategory.IMAGES.ordinal])
        assertEquals(9010, usage.categoryBytes.sum())
        assertEquals(listOf("DCIM", "Download", "Music", "locked"), usage.root.folders!!.map { it.name })
        val camera = usage.root.find("/s/DCIM/Camera")!!
        assertEquals(5300, camera.bytes)
        assertNull(usage.root.find("/s/DCIM/Cam"))
        assertEquals(listOf("b.mp4", "e.zip", "app.apk"), usage.largestFiles.take(3).map { it.name })
        assertEquals("/s/DCIM/Camera/b.mp4", usage.largestFiles.first().path)
    }

    @Test
    fun saysWhatItCouldNotRead() {
        val usage = analyze()
        assertEquals(1, usage.unreadableCount)
        assertEquals(listOf("/s/locked"), usage.unreadable)
    }

    @Test
    fun aDeletedFileIsTakenOffEverywhere() {
        val usage = analyze()
        val after = usage.without(usage.largestFiles.first())
        assertEquals(4010, after.root.bytes)
        assertEquals(6, after.root.files)
        assertEquals(910, after.root.ownBytes)
        assertEquals(300, after.root.find("/s/DCIM/Camera")!!.ownBytes)
        assertEquals("Download", after.root.folders!!.first().name)
        assertEquals(0, after.categoryBytes[FileCategory.VIDEO.ordinal])
        assertEquals("e.zip", after.largestFiles.first().name)
        // Twice (a second check of the same deletion) changes nothing.
        assertEquals(4010, after.without(usage.largestFiles.first()).root.bytes)
    }

    /** 30 folders with 30 each with 30 each, and 10 files in the innermost ones: 270 000 files. */
    private val big = DiskAnalyzer.Reader { folder, visitor ->
        val depth = folder.count { it == '/' }
        if (depth < 4) for (i in 0 until 30) visitor.onFolder("d$i")
        else for (i in 1..10) visitor.onFile("f$i.jpg", i.toLong())
        true
    }

    @Test
    fun memoryIsBoundedAndTheTotalsStayExact() {
        val usage = DiskAnalyzer(big, foldersKept = 10, maxNodes = 200, largestFiles = 5).analyze("/r") { false }!!
        assertEquals(270_000, usage.root.files)
        assertEquals(270_000L * 55 / 10, usage.root.bytes)
        assertEquals(usage.root.bytes, usage.categoryBytes[FileCategory.IMAGES.ordinal])
        assertEquals(10, usage.root.folders!!.size)
        assertEquals(20, usage.root.otherFolders)
        assertEquals(usage.root.bytes, usage.root.folders!!.sumOf { it.bytes } + usage.root.otherFoldersBytes)
        fun count(folder: FolderUsage): Int = 1 + folder.folders.orEmpty().sumOf { count(it) }
        assertTrue("kept ${count(usage.root)}", count(usage.root) <= 220)
        // What was forgotten says so, instead of looking empty.
        fun all(folder: FolderUsage): List<FolderUsage> = listOf(folder) + folder.folders.orEmpty().flatMap { all(it) }
        assertTrue(all(usage.root).filter { it.path.count { c -> c == '/' } < 4 }.all { it.folders == null || it.folders!!.isNotEmpty() })
        assertEquals(5, usage.largestFiles.size)
    }

    @Test
    fun theResultDoesNotDependOnTheThreads() {
        val one = DiskAnalyzer(reader, threads = 1).analyze("/s") { false }!!
        val eight = DiskAnalyzer(reader, threads = 8).analyze("/s") { false }!!
        assertEquals(one.root.bytes, eight.root.bytes)
        assertArrayEquals(one.categoryBytes, eight.categoryBytes)
        assertEquals(one.largestFiles.map { it.path }, eight.largestFiles.map { it.path })
    }

    @Test(timeout = 20_000)
    fun canBeCancelledAndAnErrorDoesNotHang() {
        val read = AtomicInteger()
        val endless = DiskAnalyzer.Reader { _, visitor -> read.incrementAndGet(); visitor.onFolder("d"); visitor.onFolder("e"); true }
        assertNull(DiskAnalyzer(endless).analyze("/r") { read.get() > 500 })
        val failing = DiskAnalyzer.Reader { _, _ -> throw IllegalStateException("broken") }
        val error = try {
            DiskAnalyzer(failing).analyze("/r") { false }
            null
        } catch (e: IllegalStateException) {
            e
        }
        assertNotNull(error)
    }
}
