/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.ClosedChannelException
import java.nio.channels.NonReadableChannelException
import java.nio.channels.WritableByteChannel
import java8.nio.channels.SeekableByteChannel

/**
 * Cuts what is written to it into volumes of exactly [volumeSize] bytes, the last one with the
 * rest: name.7z.001, .002, … as 7-Zip does, which [SplitVolumes] reads back. Nothing is kept in
 * memory nor written twice. [openVolume] makes a volume by its number, from 0, only when there is a
 * byte for it, once the one before is closed.
 *
 * It is a [SeekableByteChannel] because that is what [ArchiveWriter] takes (the MCP plugin is
 * already built with it), but libarchive only ever writes forward.
 */
internal class SplitWriteChannel(
    private val volumeSize: Long,
    private val openVolume: (Int) -> WritableByteChannel
) : SeekableByteChannel {
    private var volume: WritableByteChannel? = null
    private var volumeCount = 0
    private var volumeWritten = 0L
    private var written = 0L
    private var isOpen = true

    init {
        require(volumeSize > 0) { "volumeSize $volumeSize" }
    }

    @Throws(IOException::class)
    override fun write(src: ByteBuffer): Int {
        if (!isOpen) throw ClosedChannelException()
        val limit = src.limit()
        val size = src.remaining()
        try {
            while (src.position() < limit) {
                val volume = volumeWithRoom()
                val count = minOf((limit - src.position()).toLong(), volumeSize - volumeWritten).toInt()
                src.limit(src.position() + count)
                while (src.hasRemaining()) {
                    val n = volume.write(src)
                    volumeWritten += n
                    written += n
                }
            }
        } finally {
            src.limit(limit)
        }
        return size
    }

    private fun volumeWithRoom(): WritableByteChannel {
        volume?.let {
            if (volumeWritten < volumeSize) return it
            volume = null
            it.close()
        }
        return openVolume(volumeCount).also {
            volume = it
            ++volumeCount
            volumeWritten = 0
        }
    }

    override fun read(dst: ByteBuffer): Int = throw NonReadableChannelException()

    override fun position(): Long = written

    override fun position(newPosition: Long): SeekableByteChannel {
        if (newPosition != written) throw UnsupportedOperationException("Volumes are written in order")
        return this
    }

    override fun size(): Long = written

    override fun truncate(size: Long): SeekableByteChannel {
        if (size < written) throw UnsupportedOperationException("Volumes are written in order")
        return this
    }

    override fun isOpen(): Boolean = isOpen

    @Throws(IOException::class)
    override fun close() {
        isOpen = false
        val volume = volume ?: return
        this.volume = null
        volume.close()
    }
}
