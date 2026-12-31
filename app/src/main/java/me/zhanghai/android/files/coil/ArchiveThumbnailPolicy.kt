/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import java8.nio.file.Path
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.readFully
import me.zhanghai.android.files.provider.common.size

/**
 * Pictures inside a big 7z, RAR or compressed tar get their type's icon: each thumbnail unpacks
 * everything before its file, several at once, each with a dictionary of up to hundreds of MB.
 * A ZIP and a plain tar go straight to the file, whatever their size.
 */
internal object ArchiveThumbnailPolicy {
    /** The biggest side of a picture in the list or the grid; the viewer asks for more. */
    const val MAX_THUMBNAIL_PX = 768

    const val MAX_SEQUENTIAL_BYTES = 64L * 1024 * 1024

    private const val HEAD_SIZE = 512

    fun allows(archiveFile: Path): Boolean {
        // An archive inside another one is read from its unpacked copy.
        if (archiveFile.isArchivePath) return true
        return allows(archiveFile.size()) { readHead(archiveFile) }
    }

    internal fun allows(archiveSize: Long, readHead: () -> ByteArray): Boolean =
        archiveSize <= MAX_SEQUENTIAL_BYTES || canSkipEntries(readHead())

    /** Whether one of its files can be read without unpacking the ones before it. */
    fun canSkipEntries(archiveFile: Path): Boolean = canSkipEntries(readHead(archiveFile))

    private fun readHead(archiveFile: Path): ByteArray {
        val head = ByteArray(HEAD_SIZE)
        val length = archiveFile.newInputStream().use { it.readFully(head, 0, head.size) }
        return head.copyOf(length)
    }

    internal fun canSkipEntries(head: ByteArray): Boolean =
        head.hasAt(0, "PK\u0003\u0004") || head.hasAt(257, "ustar")

    private fun ByteArray.hasAt(offset: Int, text: String): Boolean =
        size >= offset + text.length && text.indices.all { this[offset + it] == text[it].code.toByte() }
}
