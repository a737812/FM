/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import java.util.concurrent.atomic.AtomicInteger

/**
 * A value that is slow to load (the listing of an archive), kept until a [refresh].
 *
 * [refresh] never waits: the main thread calls it, and loading a big archive holds the lock for as
 * long as it takes. One that comes during a load is not lost, the next [get] loads again.
 */
internal class RefreshableValue<T : Any> {
    private val lock = Any()
    private val wanted = AtomicInteger()
    private var loaded = 0
    private var value: T? = null

    fun refresh() {
        wanted.incrementAndGet()
    }

    fun get(load: () -> T): T =
        synchronized(lock) {
            val version = wanted.get()
            value?.takeIf { loaded == version } ?: load().also {
                value = it
                loaded = version
            }
        }

    fun clear() {
        synchronized(lock) { value = null }
    }
}
