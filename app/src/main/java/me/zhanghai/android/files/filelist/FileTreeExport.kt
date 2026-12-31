/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Writes the list of everything under some files and folders, at every level (#46). Each line goes
 * out as soon as it is known and only the folders on the way to the current one are in memory, so
 * the size of the tree does not matter. Links are listed but never followed, and a folder that
 * cannot be read is noted and skipped. Free of Android and of the file systems, for tests.
 */
object FileTreeExport {
    const val FORMAT_NAMES = 0
    const val FORMAT_NAMES_SIZES = 1
    const val FORMAT_PATHS = 2
    const val FORMAT_DETAILS = 3

    /** Folders that could not be read, listed at the end; the rest are only counted. */
    const val MAX_UNREADABLE_LISTED = 100

    class Node<T>(
        val ref: T,
        val name: String,
        val path: String,
        val isDirectory: Boolean,
        val isLink: Boolean,
        val size: Long,
        val modifiedMillis: Long
    )

    fun interface Source<T> {
        /** What a folder holds, in the order to write it. */
        @Throws(IOException::class)
        fun children(folder: Node<T>): List<Node<T>>
    }

    class Texts(
        /** Beside a folder that could not be read. */
        val unreadable: String,
        /** Before the list of them at the end, with their number. */
        val unreadableSummary: (Int) -> String
    )

    class Result(val items: Int, val folders: Int, val unreadable: Int)

    class CancelledException : IOException()

    private class Level<T>(val nodes: List<Node<T>>, val indentLength: Int) {
        var next = 0
    }

    /**
     * [onProgress] gets the items written so far, after each folder, and tells whether to go on.
     *
     * @throws CancelledException when [onProgress] says to stop
     */
    @Throws(IOException::class)
    fun <T> write(
        roots: List<Node<T>>,
        source: Source<T>,
        format: Int,
        texts: Texts,
        out: Appendable,
        onProgress: (items: Int) -> Boolean = { true }
    ): Result {
        val isTree = format == FORMAT_NAMES || format == FORMAT_NAMES_SIZES
        val dateFormat = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        var items = 0
        var folders = 0
        var unreadable = 0
        val unreadablePaths = ArrayList<String>()
        // Not recursive: a very deep tree cannot overflow the stack.
        val levels = ArrayList<Level<T>>()
        levels.add(Level(roots, 0))
        // The one of the current level: one text per level would take the square of the depth.
        val indent = StringBuilder()
        while (levels.isNotEmpty()) {
            val level = levels[levels.size - 1]
            if (level.next == level.nodes.size) {
                levels.removeAt(levels.size - 1)
                continue
            }
            indent.setLength(level.indentLength)
            val node = level.nodes[level.next++]
            if (items % CHECK_EVERY == 0 && !onProgress(items)) throw CancelledException()
            items++
            val entersFolder = node.isDirectory && !node.isLink
            var children: List<Node<T>>? = null
            var failed = false
            if (entersFolder) {
                folders++
                if (!onProgress(items)) throw CancelledException()
                try {
                    children = source.children(node)
                } catch (_: IOException) {
                    failed = true
                } catch (_: RuntimeException) {
                    // DirectoryIteratorException, SecurityException and the like, from a provider.
                    failed = true
                }
            }
            // Cancelling can be what made the reading fail.
            if (failed && !onProgress(items)) throw CancelledException()
            val isLast = level.next == level.nodes.size
            val isRoot = levels.size == 1
            if (isTree && !isRoot) out.append(indent).append(if (isLast) "└── " else "├── ")
            when (format) {
                FORMAT_PATHS -> out.append(oneLine(node.path))
                FORMAT_DETAILS -> out.append(oneLine(node.name)).append('\t')
                    .append(sizeText(node)).append('\t')
                    .append(dateFormat.format(Date(node.modifiedMillis))).append('\t')
                    .append(oneLine(node.path))
                else -> {
                    out.append(oneLine(node.name))
                    if (node.isLink) out.append(" ->") else if (node.isDirectory) out.append('/')
                    if (format == FORMAT_NAMES_SIZES && !node.isDirectory) out.append('\t').append(sizeText(node))
                }
            }
            if (failed) {
                unreadable++
                if (unreadablePaths.size < MAX_UNREADABLE_LISTED) unreadablePaths.add(node.path)
                if (isTree) out.append("  [").append(texts.unreadable).append(']')
            }
            out.append('\n')
            if (!children.isNullOrEmpty()) {
                if (isTree && !isRoot) indent.append(if (isLast) "    " else "│   ")
                levels.add(Level(children, indent.length))
            }
        }
        if (unreadable > 0) {
            out.append('\n').append("# ").append(texts.unreadableSummary(unreadable)).append('\n')
            for (path in unreadablePaths) out.append("# ").append(oneLine(path)).append('\n')
            if (unreadable > unreadablePaths.size) out.append("# …\n")
        }
        return Result(items, folders, unreadable)
    }

    private fun sizeText(node: Node<*>): String = if (node.isDirectory) "-" else formatSize(node.size)

    /** A name can hold line breaks, which would look like another file. */
    private fun oneLine(name: String): String =
        if (name.none { it == '\n' || it == '\r' }) name else name.replace("\n", "\\n").replace("\r", "\\r")

    fun formatSize(bytes: Long): String {
        if (bytes <= 0) return "0 B"
        if (bytes < 1024) return "$bytes B"
        val kb = bytes.toDouble() / 1024
        if (kb < 1024) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024
        if (mb < 1024) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1024
        return String.format(Locale.US, "%.2f GB", gb)
    }

    /** Text up to [limit] characters, for the clipboard: a longer one is refused by Android. */
    class LimitedText(private val limit: Int) : Appendable {
        class TooLongException : IOException()

        private val text = StringBuilder()

        override fun append(csq: CharSequence?): Appendable = apply {
            val value = csq ?: "null"
            check(value.length)
            text.append(value)
        }

        override fun append(csq: CharSequence?, start: Int, end: Int): Appendable = apply {
            check(end - start)
            text.append(csq ?: "null", start, end)
        }

        override fun append(c: Char): Appendable = apply {
            check(1)
            text.append(c)
        }

        private fun check(more: Int) {
            if (text.length + more > limit) throw TooLongException()
        }

        override fun toString(): String = text.toString()
    }

    private const val CHECK_EVERY = 256
}
