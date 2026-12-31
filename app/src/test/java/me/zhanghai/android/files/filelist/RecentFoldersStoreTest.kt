/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecentFoldersStoreTest {

    private class MemoryStorage(var value: String? = null) : RecentFoldersStore.Storage {
        var writes = 0

        override fun read(): String? = value

        override fun write(value: String?) {
            this.value = value
            writes++
        }
    }

    private val storage = MemoryStorage()
    private val store = RecentFoldersStore(storage)

    @Test
    fun newestFirstWithoutRepeats() {
        listOf("a", "b", "c", "a").forEach(store::visit)
        assertEquals(listOf("a", "c", "b"), store.folders)
    }

    @Test
    fun theOldestOnesAreDroppedPastTheLimit() {
        for (i in 1..20) store.visit("folder$i")
        assertEquals(15, RecentFoldersStore.MAX_FOLDERS)
        assertEquals((20 downTo 6).map { "folder$it" }, store.folders)
        // Going back to one that is there drops none.
        store.visit("folder6")
        assertEquals(15, store.folders.size)
        assertEquals("folder6", store.folders.first())
        assertEquals("folder7", store.folders.last())
    }

    @Test
    fun stayingInAFolderWritesNothing() {
        store.visit("a")
        store.visit("a")
        store.visit(" ")
        assertEquals(1, storage.writes)
        assertEquals(listOf("a"), store.folders)
    }

    @Test
    fun removeAndClear() {
        listOf("a", "b", "c").forEach(store::visit)
        store.remove("b")
        assertEquals(listOf("c", "a"), store.folders)
        val writes = storage.writes
        store.remove("not there")
        assertEquals(writes, storage.writes)
        store.clear()
        assertTrue(store.folders.isEmpty())
        assertNull(storage.value)
        assertTrue(RecentFoldersStore(storage).folders.isEmpty())
    }

    @Test
    fun theListSurvivesARestart() {
        val folders = listOf(
            "file:///storage/emulated/0/Mis%20fotos",
            "file:///storage/emulated/0/最近, \"notas\" [1]\\2",
            "sftp://root@10.0.0.2:22/var/www"
        )
        folders.reversed().forEach(store::visit)
        assertEquals(folders, RecentFoldersStore(storage).folders)
        assertEquals(folders, RecentFoldersStore.deserialize(RecentFoldersStore.serialize(folders)))
    }

    @Test
    fun damagedOrOversizedDataIsRepaired() {
        assertTrue(RecentFoldersStore.deserialize(null).isEmpty())
        assertTrue(RecentFoldersStore.deserialize("").isEmpty())
        assertTrue(RecentFoldersStore.deserialize("[\"a\"").isEmpty())
        assertEquals(listOf("a", "b"), RecentFoldersStore.deserialize("[\"a\",\"\",\"b\",\"a\"]"))
        val many = RecentFoldersStore.serialize((1..40).map { "f$it" })
        assertEquals((1..15).map { "f$it" }, RecentFoldersStore.deserialize(many))
    }

    @Test
    fun temporaryAndOwnFoldersAreLeftOut() {
        fun kept(path: String) = RecentFoldersStore.isWorthKeeping(path, "com.y.om")
        for (path in listOf(
            "/", "/storage/emulated/0", "/storage/emulated/0/", "/sdcard", "/proc/1", "/sys", "/dev/block",
            "/data/local/tmp", "/data/local/tmp/x", "/data/data/com.y.om/cache", "/data/user/0/com.y.om",
            "/storage/emulated/0/Android/data/com.y.om/files/Received", "/storage/1234-5678/Android/data/com.y.om"
        )) assertFalse(path, kept(path))
        for (path in listOf(
            "/storage/emulated/0/Download", "/storage/1234-5678", "/data/app", "/data/data/com.other.app",
            "/storage/emulated/0/Android/data/com.other.app", "/storage/emulated/0/Projects/com.y.om",
            "/development", "/storage/emulated/0/temp"
        )) assertTrue(path, kept(path))
    }
}
