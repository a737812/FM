/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import android.os.Build
import androidx.annotation.RequiresApi
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.nio.charset.Charset
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipFile

/**
 * Opens one entry of a ZIP straight from its central directory. libarchive has no way to jump to
 * an entry: it visits every one before it, so taking out N files one by one takes N² / 2 visits.
 */
internal object IndexedZipEntry {
    /**
     * Null when [file] is not a plain ZIP or does not have exactly this entry, stored or
     * deflated: libarchive then opens it.
     */
    @RequiresApi(Build.VERSION_CODES.N)
    fun open(file: File, name: String, size: Long, charset: Charset): InputStream? {
        var zip: ZipFile? = null
        return try {
            if (!startsAsZip(file)) return null
            val opened = ZipFile(file, charset)
            zip = opened
            val entry = opened.getEntry(name) ?: return null
            if (entry.isDirectory || entry.size != size || entry.crc < 0 ||
                (entry.method != ZipEntry.STORED && entry.method != ZipEntry.DEFLATED)
            ) {
                return null
            }
            val input = opened.getInputStream(entry) ?: return null
            zip = null
            CheckedInputStream(opened, input, entry)
        } catch (_: Exception) {
            null
        } finally {
            try { zip?.close() } catch (_: IOException) {}
        }
    }

    private fun startsAsZip(file: File): Boolean {
        val head = ByteArray(4)
        file.inputStream().use { if (it.read(head) != head.size) return false }
        return head.contentEquals(byteArrayOf(0x50, 0x4B, 3, 4))
    }

    /** [ZipFile] does not check what it reads and cannot be interrupted, as libarchive's can. */
    private class CheckedInputStream(
        private val zip: ZipFile,
        private val input: InputStream,
        private val entry: ZipEntry
    ) : InputStream() {
        private val crc = CRC32()
        private var count = 0L
        private val oneByte = ByteArray(1)

        @Throws(IOException::class)
        override fun read(): Int =
            if (read(oneByte, 0, 1) == -1) -1 else oneByte[0].toInt() and 0xFF

        @Throws(IOException::class)
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (Thread.interrupted()) throw InterruptedIOException()
            val read = input.read(b, off, len)
            if (read == -1) {
                if (count != entry.size || crc.value != entry.crc) throw damaged()
                return -1
            }
            count += read
            if (count > entry.size) throw damaged()
            crc.update(b, off, read)
            return read
        }

        private fun damaged() = ZipException("ZIP bad CRC or size: ${entry.name}")

        @Throws(IOException::class)
        override fun close() {
            try {
                input.close()
            } finally {
                zip.close()
            }
        }
    }
}
