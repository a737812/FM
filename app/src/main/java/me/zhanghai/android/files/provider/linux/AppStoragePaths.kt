/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.provider.linux

/** Android/data and Android/obb of any storage: since Android 11 each app only sees its own. */
internal object AppStoragePaths {
    private val PATTERN = Regex(
        "(?:/storage/emulated/\\d+|/storage/[^/]+|/sdcard|/storage/self/primary)" +
            "/Android/(data|obb)(?:/([^/]+)(/.+)?)?/*",
        RegexOption.IGNORE_CASE
    )

    /**
     * Whether listing or reading [path] (or its attributes, which the folder that has it tells)
     * needs more than the storage permission.
     */
    fun isOfAnotherApp(path: String, ownPackage: String, isAttributeAccess: Boolean = false): Boolean {
        val match = PATTERN.matchEntire(path) ?: return false
        val packageName = match.groupValues[2]
        if (packageName == ownPackage) return false
        return !isAttributeAccess || match.groupValues[3].isNotEmpty()
    }

    fun isObb(path: String): Boolean =
        PATTERN.matchEntire(path)?.groupValues?.get(1).equals("obb", ignoreCase = true)
}
