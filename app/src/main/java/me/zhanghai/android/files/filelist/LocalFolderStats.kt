/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import java8.nio.file.Paths
import me.zhanghai.android.files.app.application
import me.zhanghai.android.files.compat.mainExecutorCompat
import me.zhanghai.android.files.file.FileItem
import me.zhanghai.android.files.filejob.NativeWalk
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.IdleThreadPools
import java.io.File

/** The [FolderStats] of both panels: only folders of the phone, never a server's or an archive's. */
object LocalFolderStats : FolderStats.Measurer {
    val stats: FolderStats by lazy {
        FolderStats(
            IdleThreadPools.fixed("OMFolderCount", 1), IdleThreadPools.fixed("OMFolderSize", 1),
            application.mainExecutorCompat, this
        )
    }

    fun isMeasured(file: FileItem): Boolean = file.path.isLinuxPath && file.attributesNoFollowLinks.isDirectory &&
        !LocalFolderReader.isVirtual(file.path.toString())

    override fun countItems(path: String): Int? = File(path).list()?.size

    override fun measureBytes(path: String, isCancelled: () -> Boolean): Long? {
        NativeWalk.dirSize(Paths.get(path)) { _, _, _ -> !isCancelled() }?.let { return it[2] }
        if (isCancelled()) return null
        var total = 0L
        val pending = ArrayList<String>().apply { add(path) }
        while (pending.isNotEmpty()) {
            if (isCancelled()) return null
            val folder = pending.removeAt(pending.size - 1)
            LocalFolderReader.read(folder, object : FolderVisitor {
                override fun onFolder(name: String) {
                    pending.add("$folder/$name")
                }

                override fun onFile(name: String, bytes: Long) {
                    total += bytes
                }
            })
        }
        return total
    }
}
