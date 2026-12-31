/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.archive

import java.io.IOException
import java.io.InterruptedIOException
import me.zhanghai.android.libarchive.ArchiveException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FinalArchiveErrorTest {
    @Test
    fun aCancelledOrLockedArchiveIsNotReadAgain() {
        assertTrue(InterruptedIOException().isFinalArchiveError)
        assertTrue(ArchiveException(-1, "Passphrase required for this entry").isFinalArchiveError)
        assertTrue(ArchiveException(-1, "Incorrect passphrase").isFinalArchiveError)
    }

    @Test
    fun aDamagedOrOddArchiveIsTriedInOtherWays() {
        assertFalse(ArchiveException(-1, "Truncated ZIP file header").isFinalArchiveError)
        assertFalse(IOException("Input/output error").isFinalArchiveError)
    }
}
