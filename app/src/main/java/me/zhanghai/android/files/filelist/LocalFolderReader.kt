/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import java.io.File

/**
 * Lists local folders with one call per entry, which is what costs on the shared storage (each one
 * is a round trip to its FUSE daemon). Links are never followed.
 */
object LocalFolderReader {
    /** Not real files, or another view of others: their sizes mean nothing. */
    private val VIRTUAL_FOLDERS = listOf("/proc", "/sys", "/dev", "/acct", "/config")

    fun isVirtual(path: String): Boolean = VIRTUAL_FOLDERS.any { path == it || path.startsWith("$it/") }

    /** Whether [folder] could be read. */
    fun read(folder: String, visitor: FolderVisitor): Boolean {
        val names = File(folder).list() ?: return false
        val prefix = if (folder.endsWith("/")) folder else "$folder/"
        for (name in names) {
            val stat = try {
                Os.lstat(prefix + name)
            } catch (_: ErrnoException) {
                // Gone meanwhile, or not for this app.
                continue
            }
            if (OsConstants.S_ISDIR(stat.st_mode)) {
                visitor.onFolder(name)
            } else {
                visitor.onFile(name, if (OsConstants.S_ISREG(stat.st_mode)) stat.st_size else 0)
            }
        }
        return true
    }
}
