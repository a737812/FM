/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.text

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import me.zhanghai.android.files.provider.linux.SdCardAccess

/**
 * A text file too big for the editor, opened in parts as MT Manager does: each part is about
 * [partSize] bytes, ends after a line break (or, in a line longer than the search window, between
 * two values or on a UTF-8 character boundary), so no character and, when possible, no line is cut
 * in two. Only the
 * part on screen is in memory; saving a part splices its new bytes into the file.
 */
object TextFilePages {
    /** Part sizes offered in Settings and in the editor's "Open in parts". */
    val PART_SIZES = longArrayOf(
        64 * 1024L, 128 * 1024L, 256 * 1024L, 512 * 1024L, 1024 * 1024L, 2 * 1024 * 1024L
    )
    const val DEFAULT_PART_SIZE = 1024 * 1024L

    /** How far past the nominal cut a line break is looked for. */
    internal const val LINE_SEARCH = 64 * 1024

    /** In a line longer than that, how far a comma, space, semicolon or tag end is looked for. */
    internal const val SEPARATOR_SEARCH = 4 * 1024

    /** How much of the start of a file tells text from binary. */
    internal const val HEAD_SIZE = 8192

    /** The file is not the one the parts were cut from: writing one would put it in the wrong place. */
    class FileChangedException(path: String) : IOException("$path has changed")

    /**
     * Start offsets of every part of a file of [size] bytes. [readAt] fills the buffer from a
     * position and returns how many bytes it read (-1 at the end). [utf16] is the byte order of a
     * file in UTF-16, null for any other encoding (see [utf16Of]).
     */
    fun partStarts(
        size: Long,
        partSize: Long,
        utf16: Charset? = null,
        readAt: (Long, ByteArray) -> Int
    ): LongArray {
        require(partSize > 0)
        val starts = ArrayList<Long>()
        starts += 0L
        val window = ByteArray(LINE_SEARCH)
        var nominal = partSize
        while (nominal < size) {
            val prev = starts.last()
            // Never before the previous part's start: a part is at least one byte.
            val from = maxOf(nominal, prev + 1)
            if (from >= size) break
            val cut = if (utf16 == null) {
                cutAfter(from, size, window, readAt)
            } else {
                cutUtf16After(from, size, window, utf16, readAt)
            }
            if (cut >= size) break
            if (cut > prev) starts += cut
            nominal = cut + partSize
        }
        return starts.toLongArray()
    }

    /** The first offset at or after [from] where a part may start. */
    private fun cutAfter(from: Long, size: Long, window: ByteArray, readAt: (Long, ByteArray) -> Int): Long {
        val n = readAt(from, window)
        if (n <= 0) return size
        for (i in 0 until n) {
            if (window[i] == '\n'.code.toByte()) return from + i + 1
        }
        // One very long line (minified JSON, JavaScript or HTML): between two of its values. These
        // bytes are never part of a longer character, neither in UTF-8 nor in GBK or Shift JIS.
        for (i in 0 until minOf(n, SEPARATOR_SEARCH)) {
            when (window[i].toInt().toChar()) {
                ',', ';', '>', ' ', '\t' -> return from + i + 1
            }
        }
        // Nothing to cut at: on a character boundary (never inside a UTF-8 sequence).
        for (i in 0 until minOf(n, 4)) {
            if (window[i].toInt() and 0xC0 != 0x80) return from + i
        }
        return from
    }

    /** [cutAfter] for UTF-16: characters start at even offsets, and a line break is two bytes. */
    private fun cutUtf16After(
        from: Long,
        size: Long,
        window: ByteArray,
        utf16: Charset,
        readAt: (Long, ByteArray) -> Int
    ): Long {
        val start = if (from % 2 == 0L) from else from + 1
        if (start >= size) return size
        val units = readAt(start, window) / 2
        if (units <= 0) return size
        fun unit(index: Int): Char = utf16Unit(window[index * 2], window[index * 2 + 1], utf16)
        for (i in 0 until units) {
            if (unit(i) == '\n') return start + (i + 1) * 2
        }
        for (i in 0 until minOf(units, SEPARATOR_SEARCH / 2)) {
            when (unit(i)) {
                ',', ';', '>', ' ', '\t' -> return start + (i + 1) * 2
            }
        }
        // Never between the two halves of an emoji.
        return if (unit(0).isLowSurrogate()) start + 2 else start
    }

    private fun utf16Unit(first: Byte, second: Byte, utf16: Charset): Char {
        val a = first.toInt() and 0xFF
        val b = second.toInt() and 0xFF
        return (if (utf16 == StandardCharsets.UTF_16LE) (b shl 8) or a else (a shl 8) or b).toChar()
    }

    private fun readHead(file: File): ByteArray =
        RandomAccessFile(file, "r").use { raf ->
            val head = ByteArray(HEAD_SIZE)
            head.copyOf(raf.read(head).coerceAtLeast(0))
        }

    /** The byte order of a text in UTF-16, by its mark or its first characters; null if it is not. */
    fun utf16Of(file: File): Charset? = utf16Of(readHead(file))

    internal fun utf16Of(head: ByteArray): Charset? =
        TextEncodingDetector.detect(head)
            .takeIf { it == StandardCharsets.UTF_16LE || it == StandardCharsets.UTF_16BE }

    /** True if the first 8 KB of [file] hold a NUL byte and are not text in UTF-16. */
    fun looksBinary(file: File): Boolean = looksBinary(readHead(file))

    internal fun looksBinary(head: ByteArray): Boolean = head.any { it == 0.toByte() } && utf16Of(head) == null

    /**
     * True if [file] holds a line longer than [maxLineBytes] (minified JSON, inline base64): such
     * a file opens in parts; ordinary text up to the editor's limit is loaded whole, as before.
     */
    fun hasLongLine(file: File, maxLineBytes: Int): Boolean =
        java.io.FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            var run = 0L
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                for (i in 0 until n) {
                    if (buffer[i] == '\n'.code.toByte()) {
                        run = 0
                    } else if (++run > maxLineBytes) {
                        return@use true
                    }
                }
            }
            false
        }

    /** For each part start, how many line breaks come before it (part i begins after that many lines). */
    fun linesBefore(file: File, starts: LongArray, utf16: Charset? = null): IntArray =
        java.io.FileInputStream(file).use { input ->
            val result = IntArray(starts.size)
            val buffer = ByteArray(64 * 1024)
            var pos = 0L
            var lines = 0
            var next = 1
            var previous: Byte = 0
            while (next < starts.size) {
                val n = input.read(buffer)
                if (n < 0) break
                for (i in 0 until n) {
                    while (next < starts.size && pos + i == starts[next]) result[next++] = lines
                    val isLineBreak = if (utf16 == null) {
                        buffer[i] == '\n'.code.toByte()
                    } else {
                        (pos + i) % 2 == 1L && utf16Unit(previous, buffer[i], utf16) == '\n'
                    }
                    if (isLineBreak) lines++
                    previous = buffer[i]
                }
                pos += n
            }
            while (next < starts.size) result[next++] = lines
            result
        }

    /**
     * The part holding file line [line] (1-based) and the line's number inside that part, from
     * [linesBefore]'s counts.
     */
    fun partOfLine(linesBefore: IntArray, line: Int): Pair<Int, Int> {
        var index = linesBefore.size - 1
        for (i in 0 until linesBefore.size - 1) {
            // Lines 1..linesBefore[i + 1] end before part i + 1 starts.
            if (linesBefore[i + 1] >= line) {
                index = i
                break
            }
        }
        return index to (line - linesBefore[index]).coerceAtLeast(1)
    }

    /** End offset (exclusive) of part [index]. */
    fun partEnd(starts: LongArray, index: Int, size: Long): Long =
        if (index + 1 < starts.size) starts[index + 1] else size

    /** [starts] after part [index] changed length by [delta] bytes. */
    fun shiftAfter(starts: LongArray, index: Int, delta: Long): LongArray =
        LongArray(starts.size) { if (it > index) starts[it] + delta else starts[it] }

    fun partStarts(file: File, partSize: Long, utf16: Charset? = null): LongArray =
        RandomAccessFile(file, "r").use { raf ->
            partStarts(raf.length(), partSize, utf16) { pos, buffer ->
                raf.seek(pos)
                var read = 0
                while (read < buffer.size) {
                    val n = raf.read(buffer, read, buffer.size - read)
                    if (n < 0) break
                    read += n
                }
                if (read == 0) -1 else read
            }
        }

    fun readPart(file: File, start: Long, end: Long): ByteArray =
        RandomAccessFile(file, "r").use { raf ->
            val length = (end - start).coerceAtLeast(0)
            if (length > Int.MAX_VALUE) throw IOException("Part too large: $length")
            val bytes = ByteArray(length.toInt())
            raf.seek(start)
            raf.readFully(bytes)
            bytes
        }

    /**
     * Replaces bytes [start, end) of [file] with [bytes]: the result is written next to the
     * file and renamed over it, so a failure (no space, the phone turned off) leaves the file as it
     * was. The bytes around go from file to file, never through the app's memory. [expectedSize] is
     * the size of the file the offsets are from, to check it is still that one.
     */
    fun splice(file: File, start: Long, end: Long, bytes: ByteArray, expectedSize: Long = -1L) {
        val length = file.length()
        if ((expectedSize >= 0 && length != expectedSize) || start < 0 || start > end || end > length) {
            throw FileChangedException(file.path)
        }
        // Renamed over a link, the link would become a second file and the real one stay as it was.
        val target = linkTarget(file)
        val isBlocked = SdCardAccess.isBlocked(target.parentFile ?: target)
        val temp = if (isBlocked) SdCardAccess.stagingFileFor(target)
        else File(target.parentFile, "." + target.name + ".om-part")
        try {
            RandomAccessFile(target, "r").use { input ->
                java.io.FileOutputStream(temp).use { output ->
                    val src = input.channel
                    val dst = output.channel
                    transfer(src, 0, start, dst)
                    val part = java.nio.ByteBuffer.wrap(bytes)
                    while (part.hasRemaining()) dst.write(part)
                    transfer(src, end, src.size() - end, dst)
                    output.fd.sync()
                }
            }
            if (isBlocked) {
                SdCardAccess.replace(temp, target)
            } else {
                // A script stays executable (the shared storage has no modes to keep).
                runCatching {
                    android.system.Os.chmod(temp.path, android.system.Os.stat(target.path).st_mode and 0xFFF)
                }
                if (!temp.renameTo(target)) throw IOException("Cannot replace ${target.path}")
            }
        } finally {
            temp.delete()
        }
    }

    /** The file that [file] is a link to, or [file] itself. */
    private fun linkTarget(file: File): File {
        val parent = file.absoluteFile.parentFile ?: return file
        return try {
            val place = File(parent.canonicalFile, file.name)
            val real = place.canonicalFile
            if (real == place) file else real
        } catch (_: IOException) {
            file
        }
    }

    /** In the kernel where it can: no part of a file of 100 MB is held in memory. */
    private fun transfer(src: java.nio.channels.FileChannel, from: Long, count: Long, dst: java.nio.channels.FileChannel) {
        var pos = from
        var left = count
        while (left > 0) {
            val n = src.transferTo(pos, left, dst)
            if (n <= 0) throw IOException("Short transfer at $pos")
            pos += n
            left -= n
        }
    }
}
