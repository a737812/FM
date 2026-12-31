/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException

/** "Export file list" with everything inside the folders (#46). */
class FileTreeExportTest {
    private val texts = FileTreeExport.Texts("unreadable") { "$it unreadable" }

    private fun folder(path: String) =
        FileTreeExport.Node(path, path.substringAfterLast('/'), path, true, false, 4096, 0)

    private fun file(path: String, size: Long = 1) =
        FileTreeExport.Node(path, path.substringAfterLast('/'), path, false, false, size, 0)

    private fun link(path: String, toFolder: Boolean) =
        FileTreeExport.Node(path, path.substringAfterLast('/'), path, toFolder, true, 0, 0)

    private val tree = mapOf(
        "/a" to listOf(folder("/a/b"), folder("/a/locked"), file("/a/one.txt", 2048)),
        "/a/b" to listOf(folder("/a/b/c"), link("/a/b/loop", true)),
        "/a/b/c" to listOf(file("/a/b/c/deep.txt"))
    )
    private val source = FileTreeExport.Source<String> { tree[it.path] ?: throw IOException("EACCES") }

    private fun write(format: Int, roots: List<FileTreeExport.Node<String>> = listOf(folder("/a"), file("/z.txt"))): String =
        StringBuilder().also { FileTreeExport.write(roots, source, format, texts, it) }.toString()

    @Test
    fun namesAreATreeOfAllLevels() {
        assertEquals(
            """
            a/
            ├── b/
            │   ├── c/
            │   │   └── deep.txt
            │   └── loop ->
            ├── locked/  [unreadable]
            └── one.txt
            z.txt

            # 1 unreadable
            # /a/locked
            """.trimIndent() + "\n",
            write(FileTreeExport.FORMAT_NAMES)
        )
        assertTrue(write(FileTreeExport.FORMAT_NAMES_SIZES).contains("└── one.txt\t2.0 KB\n"))
    }

    @Test
    fun pathsAreOnePerLine() {
        val lines = write(FileTreeExport.FORMAT_PATHS).lines()
        assertEquals(
            listOf("/a", "/a/b", "/a/b/c", "/a/b/c/deep.txt", "/a/b/loop", "/a/locked", "/a/one.txt", "/z.txt"),
            lines.takeWhile { it.isNotEmpty() }
        )
        assertTrue(write(FileTreeExport.FORMAT_DETAILS).lines().first { it.startsWith("one.txt") }.endsWith("\t/a/one.txt"))
    }

    @Test
    fun linksAreNeverFollowed() {
        val visited = ArrayList<String>()
        FileTreeExport.write(
            listOf(link("/loop", true)), { visited.add(it.path); emptyList() }, FileTreeExport.FORMAT_NAMES, texts, StringBuilder()
        )
        assertEquals(emptyList<String>(), visited)
    }

    @Test
    fun goesOnPastFoldersThatCannotBeRead() {
        val roots = (1..150).map { folder("/locked$it") } + file("/last.txt")
        val out = StringBuilder()
        val result = FileTreeExport.write(roots, source, FileTreeExport.FORMAT_PATHS, texts, out)
        assertEquals(151, result.items)
        assertEquals(150, result.unreadable)
        assertTrue(out.contains("/last.txt\n"))
        // Bounded: the first ones by name, the rest only counted.
        assertEquals(FileTreeExport.MAX_UNREADABLE_LISTED + 2, out.lines().count { it.startsWith("# ") })
        assertTrue(out.endsWith("# …\n"))
    }

    @Test
    fun canBeCancelled() {
        val out = StringBuilder()
        try {
            FileTreeExport.write(listOf(folder("/a")), source, FileTreeExport.FORMAT_NAMES, texts, out) { it < 3 }
            fail("not cancelled")
        } catch (_: FileTreeExport.CancelledException) {
        }
        assertFalse(out.contains("one.txt"))
    }

    @Test
    fun veryDeepTreesDoNotOverflowTheStack() {
        val endless = FileTreeExport.Source<Int> {
            if (it.ref == 20_000) emptyList()
            else listOf(FileTreeExport.Node(it.ref + 1, "d", "/d", true, false, 0, 0))
        }
        val result = FileTreeExport.write(
            listOf(FileTreeExport.Node(1, "d", "/d", true, false, 0, 0)), endless, FileTreeExport.FORMAT_PATHS, texts, StringBuilder()
        )
        assertEquals(20_000, result.folders)
    }

    @Test
    fun aNameWithALineBreakIsOneLine() {
        assertEquals("a\\nb\n", write(FileTreeExport.FORMAT_NAMES, listOf(file("/a\nb"))))
    }

    @Test
    fun clipboardTextIsLimited() {
        val text = FileTreeExport.LimitedText(5)
        text.append("abc").append('d')
        assertEquals("abcd", text.toString())
        try {
            text.append("ef")
            fail("over the limit")
        } catch (_: FileTreeExport.LimitedText.TooLongException) {
        }
    }
}
