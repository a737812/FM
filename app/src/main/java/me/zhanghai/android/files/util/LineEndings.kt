/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.util

import java8.nio.file.Files
import java8.nio.file.Path
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Line endings, byte by byte. The text is never decoded: a script in GBK, Shift JIS or Latin-1 keeps
 * every other byte as it was (0x0D and 0x0A are never the second byte of a character in them).
 */
object LineEndings {
    private const val CR = 0x0D.toByte()
    private const val LF = 0x0A.toByte()
    private const val BUFFER_SIZE = 64 * 1024

    class Summary(val lineCount: Int, val hasCrlf: Boolean)

    fun hasCrlf(bytes: ByteArray): Boolean = (1..<bytes.size).any { bytes[it] == LF && bytes[it - 1] == CR }

    /** Reads to the end with a small buffer, whatever the size of the file. */
    @Throws(IOException::class)
    fun summarize(input: InputStream): Summary {
        val buffer = ByteArray(BUFFER_SIZE)
        var lines = 0
        var hasCrlf = false
        var isEmpty = true
        var previous: Byte = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            if (read > 0) isEmpty = false
            for (i in 0..<read) {
                val byte = buffer[i]
                if (byte == LF) {
                    lines++
                    if (previous == CR) hasCrlf = true
                }
                previous = byte
            }
        }
        return Summary(if (lines == 0 && !isEmpty) 1 else lines, hasCrlf)
    }

    /**
     * [bytes] with CRLF and lone CR turned into LF. The same array when there is nothing to change,
     * and also when it is not text in a one-byte-unit encoding (UTF-16, binary files).
     */
    fun toLf(bytes: ByteArray): ByteArray {
        if (CR !in bytes || 0.toByte() in bytes) return bytes
        val out = ByteArray(bytes.size)
        var size = 0
        for (i in bytes.indices) {
            val byte = bytes[i]
            if (byte == CR) {
                out[size++] = LF
            } else if (byte != LF || i == 0 || bytes[i - 1] != CR) {
                out[size++] = byte
            }
        }
        return out.copyOf(size)
    }

    /** Copies [input] with CRLF and lone CR turned into LF, a buffer at a time. Returns the size written. */
    @Throws(IOException::class)
    fun toLf(input: InputStream, output: OutputStream): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        val out = ByteArray(BUFFER_SIZE)
        var total = 0L
        var previous: Byte = 0
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            var size = 0
            for (i in 0..<read) {
                val byte = buffer[i]
                if (byte == CR) {
                    out[size++] = LF
                } else if (byte != LF || previous != CR) {
                    out[size++] = byte
                }
                previous = byte
            }
            output.write(out, 0, size)
            total += size
        }
        return total
    }

    /** Whether [toLf] has something to do: there is a CR, and no NUL (UTF-16, binary files). */
    @Throws(IOException::class)
    fun needsLf(input: InputStream): Boolean {
        val buffer = ByteArray(BUFFER_SIZE)
        var hasCr = false
        while (true) {
            val read = input.read(buffer)
            if (read == -1) return hasCr
            for (i in 0..<read) {
                val byte = buffer[i]
                if (byte == 0.toByte()) return false
                if (byte == CR) hasCr = true
            }
        }
    }

    /**
     * Converts the file and returns its new size. A file with nothing to change is not written. The
     * file is never whole in memory: the result waits in a temporary file, and is then written over
     * the original, which keeps its owner and mode.
     */
    @Throws(IOException::class)
    fun convertToLf(path: Path): Long {
        if (!Files.newInputStream(path).use { needsLf(it) }) return Files.size(path)
        val converted = File.createTempFile("om-lf", null)
        try {
            val size = Files.newInputStream(path).use { input ->
                converted.outputStream().use { toLf(input, it) }
            }
            converted.inputStream().use { input ->
                Files.newOutputStream(path).use { input.copyTo(it, BUFFER_SIZE) }
            }
            return size
        } finally {
            converted.delete()
        }
    }
}
