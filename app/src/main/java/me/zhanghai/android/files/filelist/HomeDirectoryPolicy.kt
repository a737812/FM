/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

/**
 * Which folder a panel opens in and which home "Set as home" changes. Plain logic, without Android,
 * so it can be tested: the home used to be copied into each panel when the app was opened, and a
 * panel that Android restored later went back to that old copy instead of the home set since.
 */
object HomeDirectoryPolicy {

    /** Whether a panel opened for [requested] (null: just the app) starts at the user's home. */
    fun startsAtHome(requested: Any?): Boolean = requested == null

    /**
     * The folder a panel without history opens: the home as it is set now, unless the panel was
     * opened for a folder of its own (a file from another app, a shortcut…).
     */
    fun <P : Any> startDirectory(startsAtHome: Boolean, requested: P?, home: P): P =
        if (startsAtHome || requested == null) home else requested

    /**
     * The panels (0 left, 1 right) whose home "Set as home" changes: the active one. One panel at
     * a time the app always opens on the left one, so a home set from the right one would never be
     * seen: there both take it.
     */
    fun panelsToSet(activePanel: Int, isSinglePanel: Boolean): List<Int> =
        if (isSinglePanel) listOf(0, 1) else listOf(activePanel)

    /** Where Home leads: when the home itself is what cannot be shown, to [fallback]. */
    fun <P : Any> homeTarget(home: P, current: P?, fallback: P): P =
        if (home == current) fallback else home
}
