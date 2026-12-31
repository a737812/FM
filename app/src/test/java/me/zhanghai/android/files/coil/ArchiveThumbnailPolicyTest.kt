/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.coil

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArchiveThumbnailPolicyTest {
    private val big = 3L shl 30
    private val sevenZip = byteArrayOf(0x37, 0x7A, 0xBC.toByte(), 0xAF.toByte(), 0x27, 0x1C) + ByteArray(506)

    @Test
    fun aBigArchiveThatMustBeUnpackedInOrderHasNoThumbnails() {
        assertFalse(ArchiveThumbnailPolicy.allows(big) { sevenZip })
        assertFalse(ArchiveThumbnailPolicy.allows(big) { ByteArray(0) })
        assertTrue(ArchiveThumbnailPolicy.allows(ArchiveThumbnailPolicy.MAX_SEQUENTIAL_BYTES) { sevenZip })
    }

    @Test
    fun aZipAndAPlainTarAlwaysHaveThem() {
        assertTrue(ArchiveThumbnailPolicy.allows(big) { "PK\u0003\u0004".toByteArray() + ByteArray(508) })
        val tar = ByteArray(512)
        "ustar".toByteArray().copyInto(tar, 257)
        assertTrue(ArchiveThumbnailPolicy.allows(big) { tar })
    }
}
