/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.view.KeyEvent
import com.termux.terminal.KeyHandler

/**
 * What the keys of the on-screen deck send to the terminal.
 *
 * Cursor and editing keys have no fixed sequence: it depends on the terminal type and on the mode
 * the program asked for (DECCKM, `ESC [ ? 1 h`). They go through [KeyHandler], like the keys of a
 * hardware keyboard. The deck used to send `ESC [ 1 ~` and `ESC [ 4 ~` for Home and End, which are
 * the keys of a VT220 and of the Linux console: `xterm-256color`, the terminal type we announce,
 * has `ESC [ H` / `ESC [ F` (`ESC O H` / `ESC O F` in application mode). A shell without a binding
 * for the other ones ignored Home and typed the `~` of End.
 */
object TerminalKeyEncoder {
    const val UP = "KEY_UP"
    const val DOWN = "KEY_DOWN"
    const val LEFT = "KEY_LEFT"
    const val RIGHT = "KEY_RIGHT"
    const val HOME = "KEY_HOME"
    const val END = "KEY_END"
    const val PAGE_UP = "KEY_PAGE_UP"
    const val PAGE_DOWN = "KEY_PAGE_DOWN"
    const val INSERT = "KEY_INSERT"
    const val DELETE = "KEY_DELETE"

    private val KEY_CODES = mapOf(
        UP to KeyEvent.KEYCODE_DPAD_UP,
        DOWN to KeyEvent.KEYCODE_DPAD_DOWN,
        LEFT to KeyEvent.KEYCODE_DPAD_LEFT,
        RIGHT to KeyEvent.KEYCODE_DPAD_RIGHT,
        HOME to KeyEvent.KEYCODE_MOVE_HOME,
        END to KeyEvent.KEYCODE_MOVE_END,
        PAGE_UP to KeyEvent.KEYCODE_PAGE_UP,
        PAGE_DOWN to KeyEvent.KEYCODE_PAGE_DOWN,
        INSERT to KeyEvent.KEYCODE_INSERT,
        DELETE to KeyEvent.KEYCODE_FORWARD_DEL
    )

    /**
     * The bytes of [action], one of the keys above or literal text, with the deck's modifiers and
     * in the modes the terminal is in now.
     */
    fun encode(
        action: String,
        ctrl: Boolean,
        alt: Boolean,
        cursorKeysApplication: Boolean,
        keypadApplication: Boolean
    ): String {
        val keyCode = KEY_CODES[action] ?: return TerminalUiHelper.applyModifiersToKey(action, ctrl, alt)
        var modifiers = 0
        if (ctrl) modifiers = modifiers or KeyHandler.KEYMOD_CTRL
        if (alt) modifiers = modifiers or KeyHandler.KEYMOD_ALT
        return KeyHandler.getCode(keyCode, modifiers, cursorKeysApplication, keypadApplication).orEmpty()
    }
}
