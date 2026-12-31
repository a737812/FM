/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.json.JSONArray

/**
 * The last folders visited, newest first and without repeats (#1287). Folders are kept as URIs, so
 * cards and servers fit too. Plain logic over a [Storage]; [RecentFolders] is the one of the app.
 */
class RecentFoldersStore(private val storage: Storage, private val maxSize: Int = MAX_FOLDERS) {

    interface Storage {
        fun read(): String?
        fun write(value: String?)
    }

    private var cached: List<String>? = null

    val folders: List<String>
        get() = cached ?: deserialize(storage.read(), maxSize).also { cached = it }

    /** Puts [folder] first; nothing is written when it already was. */
    fun visit(folder: String) {
        if (folder.isBlank() || folders.firstOrNull() == folder) return
        save((listOf(folder) + folders.filter { it != folder }).take(maxSize))
    }

    fun remove(folder: String) {
        if (folder in folders) save(folders.filter { it != folder })
    }

    fun clear() {
        save(emptyList())
    }

    private fun save(folders: List<String>) {
        cached = folders
        storage.write(if (folders.isEmpty()) null else serialize(folders))
    }

    companion object {
        const val MAX_FOLDERS = 15

        /** Folders of the system that only exist while it runs, or that are emptied by themselves. */
        private val TRANSIENT_ROOTS = listOf("/proc", "/sys", "/dev", "/data/local/tmp")

        /** Always in the side menu already. */
        private val STORAGE_ROOTS = setOf("", "/storage", "/storage/emulated", "/storage/emulated/0", "/sdcard")

        fun serialize(folders: List<String>): String = JSONArray(folders).toString()

        /** What [serialize] wrote; damaged data is an empty list, not a crash. */
        fun deserialize(raw: String?, maxSize: Int = MAX_FOLDERS): List<String> {
            if (raw.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(raw)
                (0 until array.length()).map { array.optString(it) }
            }.getOrDefault(emptyList()).filter { it.isNotBlank() }.distinct().take(maxSize)
        }

        /**
         * Whether the phone's folder [path] is worth remembering: not the storage roots, nor
         * temporary folders, nor the private ones of this app ([packageName]), where it unpacks
         * and receives files.
         */
        fun isWorthKeeping(path: String, packageName: String): Boolean {
            val folder = path.trimEnd('/')
            if (folder in STORAGE_ROOTS) return false
            if (TRANSIENT_ROOTS.any { folder == it || folder.startsWith("$it/") }) return false
            val names = folder.split('/')
            val ownFolder = names.indexOf(packageName)
            if (ownFolder <= 0) return true
            val isAppData = names[1] == "data" ||
                (names[ownFolder - 1] in setOf("data", "obb", "media") && names.getOrNull(ownFolder - 2) == "Android")
            return !isAppData
        }
    }
}
