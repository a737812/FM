/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import java.io.File
import java.io.InputStream
import java.io.OutputStream

/**
 * A file over the editor's limit that Android cannot open at any position (another app's document,
 * a server, a folder only root reads): it is copied to the cache and the parts come from the copy.
 * Saving a part changes the copy and then writes the copy, whole, where the file is.
 */
internal object LargeTextCopy {
    /** Over this, copying it back and forth is not a way to edit it. */
    const val MAX_SIZE = 512 * 1024 * 1024L

    /** Left free in the cache's disk after the copy. */
    private const val SPARE_SPACE = 64 * 1024 * 1024L
    private const val MAX_AGE_MS = 3L * 24 * 60 * 60 * 1000
    private const val BUFFER_SIZE = 64 * 1024

    /** Null when the copy cannot be made: [size] is too much, or [input] is not text. */
    fun create(directory: File, size: Long, input: InputStream, maxSize: Long = MAX_SIZE): File? {
        directory.mkdirs()
        deleteOld(directory)
        val limit = minOf(maxSize, directory.usableSpace - SPARE_SPACE)
        if (size > limit) return null
        val head = readHead(input)
        if (TextFilePages.looksBinary(head)) return null
        val copy = File.createTempFile("text", null, directory)
        var isComplete = false
        try {
            copy.outputStream().use { output ->
                output.write(head)
                val buffer = ByteArray(BUFFER_SIZE)
                var total = head.size.toLong()
                while (true) {
                    // The editor was closed, or another file opened in it.
                    if (Thread.interrupted()) throw InterruptedException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    total += count
                    // The size reported may be 0 or wrong.
                    if (total > limit) return null
                    output.write(buffer, 0, count)
                }
            }
            isComplete = true
            return copy
        } finally {
            if (!isComplete) copy.delete()
        }
    }

    fun writeBack(copy: File, output: OutputStream) {
        copy.inputStream().use { input -> input.copyTo(output, BUFFER_SIZE) }
        output.flush()
    }

    private fun readHead(input: InputStream): ByteArray {
        val head = ByteArray(TextFilePages.HEAD_SIZE)
        var count = 0
        while (count < head.size) {
            val read = input.read(head, count, head.size - count)
            if (read < 0) break
            count += read
        }
        return head.copyOf(count)
    }

    /** Those of an app that was closed at once, which did not delete them. */
    private fun deleteOld(directory: File) {
        val oldest = System.currentTimeMillis() - MAX_AGE_MS
        directory.listFiles()?.forEach { if (it.lastModified() < oldest) it.delete() }
    }
}
