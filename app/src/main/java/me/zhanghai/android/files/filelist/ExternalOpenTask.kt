/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import android.content.Intent
import android.os.SystemClock
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat

/**
 * Files opened from other apps get their own entry in the recent apps (issue #36) instead of
 * living inside the task of the app that sent them.
 *
 * It is done with flags when OpenManager opens its own viewer, never with
 * `android:documentLaunchMode` or `launchMode` in the manifest: those would also move the pickers
 * (GET_CONTENT, OPEN_DOCUMENT, CREATE_DOCUMENT) to another task, and Android cancels the result of
 * an activity that starts in another task.
 */
object ExternalOpenTask {

    /** Distinguishes one request from the next (see [prepareExplorerIntent]). */
    private const val CATEGORY_PREFIX = "me.zhanghai.android.files.category.EXTERNAL_OPEN_"

    val isEnabled: Boolean
        get() = Settings.EXTERNAL_INTENT_NEW_TASK.valueCompat

    /**
     * Flags for a viewer. Android keeps one task per file (viewer and URI) and removes it from the
     * recent apps when the viewer closes. Opening the same URI again starts the viewer afresh, as
     * apps reuse a URI for another content; with [keepsEdits] the open one comes back instead, so
     * its unsaved text is not lost.
     */
    fun viewerFlags(enabled: Boolean, fromOtherApp: Boolean, keepsEdits: Boolean): Int = when {
        !enabled || !fromOtherApp -> 0
        keepsEdits -> Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT
        else -> Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
            Intent.FLAG_ACTIVITY_CLEAR_TASK
    }

    /**
     * Flags for the explorer. For another app it is OpenManager's main task, without CLEAR_TOP:
     * that would close what is open over the files there, such as an editor with unsaved text.
     */
    fun explorerFlags(enabled: Boolean, fromOtherApp: Boolean): Int =
        if (enabled && fromOtherApp) {
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        } else {
            Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }

    /** Sets the flags of an [intent] that shows a folder or a file in the explorer. */
    fun prepareExplorerIntent(intent: Intent, fromOtherApp: Boolean): Intent {
        val flags = explorerFlags(isEnabled, fromOtherApp)
        intent.flags = flags
        if (flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0) makeUnique(intent)
        return intent
    }

    /**
     * Android only brings a task to the front, without delivering the intent, when it equals the
     * one that started the task (extras, where the path is, do not count).
     */
    fun makeUnique(intent: Intent) {
        intent.addCategory(CATEGORY_PREFIX + SystemClock.elapsedRealtimeNanos())
    }

    /**
     * Whether the explorer, started with [action] and [flags], sits in the task of another app and
     * must move to its own. Only for viewing a folder: a picker returns a result and stays.
     */
    fun mustLeaveCallerTask(
        enabled: Boolean,
        action: String?,
        flags: Int,
        fromOtherApp: Boolean,
        isTaskRoot: Boolean
    ): Boolean = enabled && fromOtherApp && !isTaskRoot && action == Intent.ACTION_VIEW &&
        // Already asked for its own task by who opened it (launchers, shortcuts).
        flags and Intent.FLAG_ACTIVITY_NEW_TASK == 0
}
