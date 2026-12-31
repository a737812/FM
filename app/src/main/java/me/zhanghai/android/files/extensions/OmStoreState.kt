/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.extensions

import me.zhanghai.android.files.update.UpdateChecker

/** What is left to do with an extension of the store, by what is published and what is installed. */
enum class OmStoreState {
    NOT_INSTALLED,
    /** What is published is newer. */
    UPDATE,
    /** The same version or a later one, but its code is not the one this version of the app works with. */
    REPAIR,
    INSTALLED;

    companion object {
        fun of(published: String, installed: String?, isCodeReady: Boolean = true): OmStoreState = when {
            installed == null -> NOT_INSTALLED
            UpdateChecker.isVersionNewer(published, installed) -> UPDATE
            !isCodeReady -> REPAIR
            else -> INSTALLED
        }
    }
}
