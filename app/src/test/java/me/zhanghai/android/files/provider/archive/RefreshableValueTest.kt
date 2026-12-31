/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class RefreshableValueTest {
    private val value = RefreshableValue<Int>()
    private var loads = 0

    @Test
    fun itIsLoadedOnceUntilARefresh() {
        repeat(3) { assertEquals(1, value.get { ++loads }) }
        value.refresh()
        repeat(3) { assertEquals(2, value.get { ++loads }) }
    }

    /** The main thread refreshes while a 3 GB archive is being listed: waiting is an ANR. */
    @Test(timeout = 30_000)
    fun aRefreshDoesNotWaitForTheLoadAndIsNotLost() {
        val loading = CountDownLatch(1)
        val refreshed = CountDownLatch(1)
        val executor = Executors.newSingleThreadExecutor()
        try {
            val first = executor.submit<Int> {
                value.get {
                    loading.countDown()
                    check(refreshed.await(20, TimeUnit.SECONDS)) { "The refresh waited for the load" }
                    ++loads
                }
            }
            loading.await()
            value.refresh()
            refreshed.countDown()
            assertEquals(1, first.get())
            assertEquals(2, value.get { ++loads })
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun aFailedLoadIsTriedAgain() {
        assertThrows(IOException::class.java) { value.get { throw IOException("cancelled") } }
        assertEquals(1, value.get { ++loads })
    }
}
