/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.IOException
import java.io.InputStream
import java.nio.ByteBuffer

/**
 * The data of the current entry. [fill] puts what comes next in the buffer it is given, or
 * nothing at the end. [buffer] belongs to the archive and is used by one entry at a time.
 */
internal class ArchiveDataInputStream(
    private val buffer: ByteBuffer,
    private val fill: (ByteBuffer) -> Unit
) : InputStream() {
    init {
        buffer.limit(0)
    }

    @Throws(IOException::class)
    override fun read(): Int = if (refill()) buffer.get().toInt() and 0xFF else -1

    @Throws(IOException::class)
    override fun read(b: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (!refill()) return -1
        val count = minOf(len, buffer.remaining())
        buffer.get(b, off, count)
        return count
    }

    private fun refill(): Boolean {
        if (buffer.hasRemaining()) return true
        buffer.clear()
        var successful = false
        try {
            fill(buffer)
            successful = true
        } finally {
            if (successful) buffer.flip() else buffer.limit(0)
        }
        return buffer.hasRemaining()
    }
}
