/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

/**
 * How much of an archive to read at once. A header after a jump needs little, so listing an
 * archive with an index stays cheap; a big entry read in order grows to [MAX_SIZE], which asks
 * eight times less often than [MIN_SIZE] (3 GB took 393,216 calls from native code).
 */
internal class ReadAhead {
    private var size = MIN_SIZE

    fun next(): Int = size.also { size = (size * 2).coerceAtMost(MAX_SIZE) }

    fun onJump() {
        size = MIN_SIZE
    }

    companion object {
        const val MIN_SIZE = 8 * 1024
        const val MAX_SIZE = 64 * 1024
    }
}
