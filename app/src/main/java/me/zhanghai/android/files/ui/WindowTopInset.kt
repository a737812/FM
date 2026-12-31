/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.ui

import androidx.core.view.WindowInsetsCompat

/**
 * What covers the top of the window. In a freeform window (tablets, desktop mode) Android draws the
 * caption bar with the minimize and close buttons over the app, taller than the status bar: a screen
 * that only leaves room for the status bar gets its title cut off (issue #41). Everywhere else the
 * caption bar is 0 and the result is the same as without it.
 */
object WindowTopInset {

    /** Status, navigation and caption bars, the display cutout and, if asked, the keyboard. */
    fun edgeToEdgeTypes(includeIme: Boolean = false): Int =
        WindowInsetsCompat.Type.systemBars() or
            WindowInsetsCompat.Type.captionBar() or
            WindowInsetsCompat.Type.displayCutout() or
            (if (includeIme) WindowInsetsCompat.Type.ime() else 0)

    /** They overlap each other, so the tallest one counts; [minimum] is a floor for the result. */
    fun compute(statusBar: Int, captionBar: Int, displayCutout: Int, minimum: Int = 0): Int =
        maxOf(maxOf(statusBar, captionBar), maxOf(displayCutout, minimum))

    fun of(insets: WindowInsetsCompat, minimum: Int = 0): Int = compute(
        statusBar = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top,
        captionBar = insets.getInsets(WindowInsetsCompat.Type.captionBar()).top,
        displayCutout = insets.getInsets(WindowInsetsCompat.Type.displayCutout()).top,
        minimum = minimum
    )
}
