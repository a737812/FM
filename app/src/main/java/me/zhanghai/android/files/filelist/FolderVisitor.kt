/*
 * Copyright (c) 2026 FM
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/** Gets what a folder holds, one entry at a time. */
interface FolderVisitor {
    fun onFolder(name: String)
    fun onFile(name: String, bytes: Long)
}
