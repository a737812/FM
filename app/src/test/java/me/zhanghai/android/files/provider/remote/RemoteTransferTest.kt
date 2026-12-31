/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.remote

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Asking the root service for 1 MB at once always failed: the reply does not fit in the Binder
 * buffer (1 MB - 8 KB for the whole process). So no script of root was ever checked before a run.
 */
class RemoteTransferTest {
    private val binderBuffer = 1024 * 1024 - 8 * 1024

    @Test
    fun severalTransfersFitInTheBinderBuffer() {
        assertTrue(4 * remoteTransferSize(Int.MAX_VALUE) < binderBuffer)
        assertTrue(remoteTransferSize(1024 * 1024 + 1) < binderBuffer)
    }

    @Test
    fun smallTransfersAreWhole() {
        assertEquals(0, remoteTransferSize(0))
        assertEquals(8192, remoteTransferSize(8192))
        assertEquals(MAX_REMOTE_TRANSFER_BYTES, remoteTransferSize(MAX_REMOTE_TRANSFER_BYTES))
    }

    @Test
    fun everyRemoteBufferIsLimited() {
        val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")
        for (name in listOf("RemoteInputStream.kt", "RemoteSeekableByteChannel.kt")) {
            val source = File(main, "java/me/zhanghai/android/files/provider/remote/$name").readText()
            val buffers = Regex("""= ByteArray\((.*)""").findAll(source).map { it.groupValues[1] }.toList()
            assertFalse(name, buffers.isEmpty())
            assertTrue("$name: $buffers", buffers.all { it.startsWith("remoteTransferSize(") })
        }
    }
}
