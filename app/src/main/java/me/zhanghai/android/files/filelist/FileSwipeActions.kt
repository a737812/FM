/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import androidx.annotation.DrawableRes
import me.zhanghai.android.files.R
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import kotlin.math.abs
import kotlin.math.min

/**
 * What swiping a file or folder sideways does (issue #40). [key] is what the settings store; the
 * order is the one of `om_swipe_action_values` and `om_swipe_action_entries`.
 */
enum class FileSwipeAction(val key: String, @DrawableRes val iconRes: Int) {
    NONE("none", R.drawable.close_icon_white_24dp),
    SELECT("select", R.drawable.check_icon_control_normal_24dp),
    DELETE("delete", R.drawable.delete_icon_white_24dp),
    COPY_TO_OTHER_PANEL("copy_to_other_panel", R.drawable.copy_icon_white_24dp),
    MOVE_TO_OTHER_PANEL("move_to_other_panel", R.drawable.move_icon_white_24dp),
    SHARE("share", R.drawable.ic_mt_share),
    BOOKMARK("bookmark", R.drawable.bookmark_icon_white_24dp),
    MENU("menu", R.drawable.more_vertical_icon_white_24dp),
    PROPERTIES("properties", R.drawable.information_icon_white_24dp);

    companion object {
        fun fromKey(key: String?, default: FileSwipeAction): FileSwipeAction =
            entries.firstOrNull { it.key == key } ?: default
    }
}

/** The action of each direction, as seen on the screen (also in right-to-left languages). */
data class FileSwipeActions(
    val leftToRight: FileSwipeAction,
    val rightToLeft: FileSwipeAction
) {
    fun forDx(dx: Float): FileSwipeAction = when {
        dx > 0 -> leftToRight
        dx < 0 -> rightToLeft
        else -> FileSwipeAction.NONE
    }

    /** Whether a row takes a swipe of [dx]; otherwise it is for the panels ([PanelSwipe]). */
    fun takes(dx: Float): Boolean = forDx(dx) != FileSwipeAction.NONE

    /**
     * A swipe that starts on the icon selects files as always, unless this direction was given
     * another action.
     */
    fun iconSelects(dx: Float): Boolean =
        forDx(dx).let { it == FileSwipeAction.NONE || it == FileSwipeAction.SELECT }

    /**
     * What applies to the rows now. With one panel at a time the icon selects and the rest of the
     * row goes to the other panel, so [FileSwipeAction.SELECT] leaves the swipe to the panels.
     * While picking files for another app, swiping can only select. [drawerDx] is the direction
     * that opens the side menu from anywhere in the list (#46), or 0: the rows leave it free.
     */
    fun effective(singlePanel: Boolean, picking: Boolean, drawerDx: Float = 0f): FileSwipeActions {
        fun resolve(action: FileSwipeAction): FileSwipeAction = when {
            action == FileSwipeAction.SELECT -> if (singlePanel) FileSwipeAction.NONE else action
            picking -> FileSwipeAction.NONE
            else -> action
        }
        return FileSwipeActions(
            if (drawerDx > 0) FileSwipeAction.NONE else resolve(leftToRight),
            if (drawerDx < 0) FileSwipeAction.NONE else resolve(rightToLeft)
        )
    }

    companion object {
        /** As before the setting existed: right selects, left does nothing. */
        val DEFAULT = FileSwipeActions(FileSwipeAction.SELECT, FileSwipeAction.NONE)

        /** From the stored values; a missing or unknown one is the default of its direction. */
        fun fromKeys(leftToRight: String?, rightToLeft: String?) = FileSwipeActions(
            FileSwipeAction.fromKey(leftToRight, DEFAULT.leftToRight),
            FileSwipeAction.fromKey(rightToLeft, DEFAULT.rightToLeft)
        )

        fun fromSettings(): FileSwipeActions = fromKeys(
            Settings.FILE_SWIPE_LEFT_TO_RIGHT.valueCompat,
            Settings.FILE_SWIPE_RIGHT_TO_LEFT.valueCompat
        )
    }
}

/** How far a row must be dragged to act ([trigger]) and how far it moves at most ([max]), in px. */
data class FileSwipeTravel(val trigger: Float, val max: Float) {

    fun offset(dx: Float): Float = dx.coerceIn(-max, max)

    companion object {
        fun of(action: FileSwipeAction, rowWidth: Int, density: Float, isGalleryTile: Boolean): FileSwipeTravel =
            if (action == FileSwipeAction.SELECT) {
                // Gallery tiles fill the screen and a slanted scroll can start a swipe on one:
                // there it takes a longer, deliberate swipe to select.
                FileSwipeTravel((if (isGalleryTile) 56f else 22f) * density, 32f * density)
            } else {
                // Longer than selecting, but always within reach in a narrow panel.
                val trigger = min((if (isGalleryTile) 88f else 64f) * density, rowWidth * 0.4f)
                FileSwipeTravel(trigger, trigger + 16f * density)
            }
    }
}

/**
 * One swipe on a row. Selecting happens as soon as the finger passes the trigger; the other actions
 * get armed there and run when the finger is lifted, so dragging the row back cancels them.
 */
class FileSwipeTracker(private val actions: FileSwipeActions) {

    enum class Event { NONE, SELECT, ARMED, DISARMED }

    /** What lifting the finger now would do. */
    var armed: FileSwipeAction = FileSwipeAction.NONE
        private set

    private var hasSelected = false

    fun onDrag(dx: Float, trigger: Float): Event {
        val action = if (abs(dx) >= trigger) actions.forDx(dx) else FileSwipeAction.NONE
        if (action == FileSwipeAction.SELECT) {
            armed = FileSwipeAction.NONE
            if (hasSelected) return Event.NONE
            hasSelected = true
            return Event.SELECT
        }
        if (action == armed) return Event.NONE
        armed = action
        return if (action == FileSwipeAction.NONE) Event.DISARMED else Event.ARMED
    }

    /** The action to run, or [FileSwipeAction.NONE]; [lifted] is false when Android took the touch away. */
    fun onEnd(lifted: Boolean): FileSwipeAction {
        val action = if (lifted) armed else FileSwipeAction.NONE
        armed = FileSwipeAction.NONE
        return action
    }
}
