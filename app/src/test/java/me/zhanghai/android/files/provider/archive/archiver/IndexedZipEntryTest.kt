/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.File
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class IndexedZipEntryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val noise = ByteArray(100_000).also { Random(1).nextBytes(it) }

    private fun open(file: File, name: String, size: Int) =
        IndexedZipEntry.open(file, name, size.toLong(), Charsets.UTF_8)

    private fun zip(): File {
        val file = folder.newFile()
        ZipOutputStream(file.outputStream()).use { zip ->
            zip.putNextEntry(ZipEntry("dir/"))
            for (i in 0 until 50) {
                zip.putNextEntry(ZipEntry("dir/$i.txt"))
                zip.write("text $i".toByteArray())
            }
            zip.putNextEntry(ZipEntry("dir/stored.bin").apply {
                method = ZipEntry.STORED
                size = noise.size.toLong()
                crc = CRC32().apply { update(noise) }.value
            })
            zip.write(noise)
        }
        return file
    }

    @Test
    fun deflatedAndStoredEntriesAreRead() {
        val file = zip()
        assertArrayEquals("text 37".toByteArray(), open(file, "dir/37.txt", 7)!!.use { it.readBytes() })
        assertArrayEquals(noise, open(file, "dir/stored.bin", noise.size)!!.use { it.readBytes() })
    }

    @Test
    fun anythingUnexpectedIsLeftToLibarchive() {
        val file = zip()
        assertNull(open(file, "dir/none.txt", 7))
        assertNull(open(file, "dir/37.txt", 8))
        assertNull(open(file, "dir", 0))
        // A self-extracting ZIP: libarchive finds where it starts.
        val prefixed = folder.newFile().apply { writeBytes(ByteArray(64) + file.readBytes()) }
        assertNull(open(prefixed, "dir/37.txt", 7))
        assertNull(open(folder.newFile(), "dir/37.txt", 7))
        assertNull(open(File(folder.root, "gone.zip"), "dir/37.txt", 7))
    }

    @Test
    fun aDamagedEntryIsAnError() {
        val file = zip()
        val bytes = file.readBytes()
        // Somewhere in the stored entry, which takes most of the file.
        val middle = bytes.size - 50_000
        bytes[middle] = (bytes[middle].toInt() xor 1).toByte()
        file.writeBytes(bytes)
        val stream = open(file, "dir/stored.bin", noise.size)
        assertNotNull(stream)
        stream!!.use { assertThrows(ZipException::class.java) { it.readBytes() } }
    }

    @Test
    fun aCancelledJobStopsReading() {
        open(zip(), "dir/stored.bin", noise.size)!!.use {
            Thread.currentThread().interrupt()
            assertThrows(InterruptedIOException::class.java) { it.readBytes() }
            assertFalse(Thread.interrupted())
        }
    }

    /** A 5 GB file before the one that is opened: sizes and offsets only ZIP64 can hold. */
    @Test
    fun anEntryPastFourGigabytesIsRead() {
        val content = "after five gigabytes".toByteArray()
        val crc = CRC32().apply { update(content) }.value.toInt()
        val bigSize = 5L shl 30
        val big = "big.bin".toByteArray()
        val small = "small.txt".toByteArray()
        val file = folder.newFile()

        fun record(size: Int, fill: ByteBuffer.() -> Unit): ByteArray =
            ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN).apply(fill).array()

        fun local(name: ByteArray, size: Int, crc: Int) = record(30 + name.size) {
            putInt(0x04034B50).putShort(45).putShort(0).putShort(0).putInt(0x00210000)
            putInt(crc).putInt(size).putInt(size).putShort(name.size.toShort()).putShort(0).put(name)
        }

        fun central(name: ByteArray, size: Int, crc: Int, offset: Int, vararg zip64: Long) =
            record(46 + name.size + 4 + zip64.size * 8) {
                putInt(0x02014B50).putShort(45).putShort(45).putShort(0).putShort(0).putInt(0x00210000)
                putInt(crc).putInt(size).putInt(size)
                putShort(name.size.toShort()).putShort((4 + zip64.size * 8).toShort())
                putShort(0).putShort(0).putShort(0).putInt(0).putInt(offset).put(name)
                putShort(1).putShort((zip64.size * 8).toShort())
                for (value in zip64) putLong(value)
            }

        RandomAccessFile(file, "rw").use { out ->
            out.write(local(big, -1, 0))
            // A hole: the 5 GB take no room on the disk.
            out.seek(out.filePointer + bigSize)
            val smallOffset = out.filePointer
            out.write(local(small, content.size, crc))
            out.write(content)
            val directoryOffset = out.filePointer
            out.write(central(big, -1, 0, 0, bigSize, bigSize))
            out.write(central(small, content.size, crc, -1, smallOffset))
            val endOffset = out.filePointer
            out.write(record(56) {
                putInt(0x06064B50).putLong(44).putShort(45).putShort(45).putInt(0).putInt(0)
                putLong(2).putLong(2).putLong(endOffset - directoryOffset).putLong(directoryOffset)
            })
            out.write(record(20) { putInt(0x07064B50).putInt(0).putLong(endOffset).putInt(1) })
            out.write(record(22) {
                putInt(0x06054B50).putShort(0).putShort(0).putShort(2).putShort(2)
                putInt((endOffset - directoryOffset).toInt()).putInt(-1).putShort(0)
            })
        }

        assertArrayEquals(content, open(file, "small.txt", content.size)!!.use { it.readBytes() })
        IndexedZipEntry.open(file, "big.bin", bigSize, Charsets.UTF_8)!!.use { stream ->
            assertArrayEquals(ByteArray(10), ByteArray(10).also { stream.read(it) })
        }
    }
}
