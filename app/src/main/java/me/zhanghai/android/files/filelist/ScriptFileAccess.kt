/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.util.Base64
import com.topjohnwu.superuser.Shell
import java8.nio.file.Files
import java8.nio.file.Path
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.escapeShellArg
import java.io.File
import java.io.InputStream

/**
 * Size and first bytes of a script that may be in a folder only root can read (/data/adb,
 * /data/local/tmp…). `java.io.File` answers 0 for a file it has no access to, so "0 bytes" is only
 * believed when the file could really be read. Everything goes through the file provider (which uses
 * the root service when it is needed), and then through the root shell.
 *
 * These read the disk: not for the main thread.
 */
object ScriptFileAccess {
    /** What is read of a script to check it, whatever its size. */
    const val MAX_HEAD_BYTES = 1024 * 1024

    /** The first bytes of a file; [truncated] when it goes on after them. */
    class Head(val bytes: ByteArray, val truncated: Boolean)

    /** The size of the file, or null when nobody can tell. */
    fun size(path: Path): Long? {
        val file = localFile(path)
        return knownSize({ Files.size(path) }, file, { file?.let { rootSize(it) } })
    }

    /** Only true for a file that was opened and had nothing in it. */
    fun isEmpty(path: Path): Boolean = isKnownEmpty(size(path)) { path.newInputStream().use { it.read() } }

    /** The first [maxBytes] of the file, or null when it cannot be read. */
    fun head(path: Path, maxBytes: Int = MAX_HEAD_BYTES): Head? =
        try {
            path.newInputStream().use { readHead(it, maxBytes) }
        } catch (_: Exception) {
            localFile(path)?.let { file -> runCatching { rootHead(file, maxBytes) }.getOrNull() }
        }

    internal fun knownSize(providerSize: () -> Long, file: File?, rootSize: () -> Long?): Long? {
        runCatching(providerSize).getOrNull()?.let { return it }
        if (file != null) {
            val length = file.length()
            if (length > 0 || file.canRead()) return length
        }
        return runCatching(rootSize).getOrNull()
    }

    internal fun isKnownEmpty(size: Long?, firstByte: () -> Int): Boolean =
        size == 0L && runCatching(firstByte).getOrNull() == -1

    internal fun readHead(input: InputStream, maxBytes: Int): Head {
        val buffer = ByteArray(maxBytes + 1)
        var total = 0
        while (total < buffer.size) {
            val read = input.read(buffer, total, buffer.size - total)
            if (read <= 0) break
            total += read
        }
        return Head(buffer.copyOf(minOf(total, maxBytes)), total > maxBytes)
    }

    private fun localFile(path: Path): File? =
        if (path.isLinuxPath) runCatching { path.toFile() }.getOrNull() else null

    private fun rootSize(file: File): Long? {
        if (Shell.isAppGrantedRoot() != true) return null
        val result = Shell.cmd("stat -L -c %s ${file.absolutePath.escapeShellArg()} 2>/dev/null").exec()
        return result.out.firstOrNull()?.trim()?.toLongOrNull()
    }

    private fun rootHead(file: File, maxBytes: Int): Head? {
        if (Shell.isAppGrantedRoot() != true) return null
        val blocks = maxBytes / ROOT_BLOCK_BYTES + 1
        val result = Shell.cmd(
            "dd if=${file.absolutePath.escapeShellArg()} bs=$ROOT_BLOCK_BYTES count=$blocks 2>/dev/null | base64"
        ).exec()
        val bytes = Base64.decode(result.out.joinToString(""), Base64.DEFAULT)
        // Nothing is also what a refused read prints.
        return if (bytes.isEmpty()) null else readHead(bytes.inputStream(), maxBytes)
    }

    private const val ROOT_BLOCK_BYTES = 64 * 1024
}
