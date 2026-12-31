/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive.archiver

import java.io.Closeable
import java.io.InputStream
import java.util.concurrent.CancellationException

/**
 * Takes entries out of an archive that can only be unpacked in order (a solid 7z or RAR, a .tar.gz).
 * It stays open where the last entry ended, so reading page after page unpacks the archive once,
 * not from its beginning for every page. Not thread-safe.
 */
internal class ForwardEntryReader(private val openSource: () -> Source) : Closeable {
    interface Source : Closeable {
        /** Moves to the next entry and returns its name, or null at the end. */
        fun next(): String?

        /** The data of the entry it is at, valid until the next move. */
        fun data(): InputStream
    }

    private var source: Source? = null
    private val passed = HashSet<String>()

    /**
     * The data of [name], valid until the next call, or null when the archive has no such entry.
     * When [isActive] turns false it stops between two entries, still usable from there.
     * Whoever reads the data must [close] this when that fails.
     */
    fun open(name: String, isActive: () -> Boolean): InputStream? {
        if (name in passed) close()
        var isUsable = false
        try {
            val source = source ?: openSource().also { this.source = it }
            while (true) {
                if (!isActive()) {
                    isUsable = true
                    throw CancellationException()
                }
                val next = source.next() ?: return null
                passed += next
                if (next == name) return source.data().also { isUsable = true }
            }
        } finally {
            if (!isUsable) close()
        }
    }

    override fun close() {
        passed.clear()
        val source = source ?: return
        this.source = null
        source.close()
    }
}
