/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppStoragePathsTest {
    private fun isOther(path: String, isAttributeAccess: Boolean = false) =
        AppStoragePaths.isOfAnotherApp(path, "com.y.om", isAttributeAccess)

    @Test
    fun foldersOfOtherApps() {
        assertTrue(isOther("/storage/emulated/0/Android/data"))
        assertTrue(isOther("/storage/emulated/0/Android/data/tv.danmaku.bili"))
        assertTrue(isOther("/storage/emulated/0/Android/data/tv.danmaku.bili/files/a b.txt"))
        assertTrue(isOther("/storage/1234-ABCD/android/obb/a.b"))
        assertTrue(isOther("/sdcard/Android/data/a.b/"))
    }

    @Test
    fun ownAndSharedFolders() {
        assertFalse(isOther("/storage/emulated/0/Android/data/com.y.om"))
        assertFalse(isOther("/storage/emulated/0/Android/data/com.y.om/files/x"))
        assertTrue(isOther("/storage/emulated/0/Android/data/com.y.om2"))
        assertFalse(isOther("/storage/emulated/0/Android"))
        assertFalse(isOther("/storage/emulated/0/Android/media/a.b"))
        assertFalse(isOther("/storage/emulated/0/Android/database"))
        assertFalse(isOther("/storage/emulated/0/Download/Android/data/a.b"))
        assertFalse(isOther("/data/data/a.b"))
    }

    @Test
    fun attributes() {
        // Told by Android/data itself, for hundreds of apps at once.
        assertFalse(isOther("/storage/emulated/0/Android/data", true))
        assertFalse(isOther("/storage/emulated/0/Android/data/a.b", true))
        assertTrue(isOther("/storage/emulated/0/Android/data/a.b/cache", true))
    }

    @Test
    fun obb() {
        assertEquals(true, AppStoragePaths.isObb("/storage/emulated/0/Android/obb/a.b"))
        assertEquals(false, AppStoragePaths.isObb("/storage/emulated/0/Android/data/obb"))
    }
}
