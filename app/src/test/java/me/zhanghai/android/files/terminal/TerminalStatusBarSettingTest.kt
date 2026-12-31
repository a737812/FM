/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/** User request: the terminal's strip with the session and the path can be hidden. */
class TerminalStatusBarSettingTest {

    private val main = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")

    /** A new context over the same [stored] values, as when the app is opened again. */
    private class FakeContext(private val stored: MutableMap<String, Any?>) : ContextWrapper(null) {
        override fun getPackageName(): String = "test"

        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences =
            Proxy.newProxyInstance(
                SharedPreferences::class.java.classLoader, arrayOf(SharedPreferences::class.java)
            ) { _, method, args ->
                when (method.name) {
                    "getBoolean" -> stored[args[0]] ?: args[1]
                    "edit" -> editor()
                    else -> throw UnsupportedOperationException(method.name)
                }
            } as SharedPreferences

        private fun editor(): SharedPreferences.Editor {
            val pending = mutableMapOf<String, Any?>()
            return Proxy.newProxyInstance(
                SharedPreferences.Editor::class.java.classLoader, arrayOf(SharedPreferences.Editor::class.java)
            ) { proxy, method, args ->
                when (method.name) {
                    "putBoolean" -> {
                        pending[args[0] as String] = args[1]
                        proxy
                    }
                    "apply" -> {
                        stored.putAll(pending)
                        null
                    }
                    else -> throw UnsupportedOperationException(method.name)
                }
            } as SharedPreferences.Editor
        }
    }

    @Test
    fun theBarShowsByDefaultAndTheChoiceIsKept() {
        val stored = mutableMapOf<String, Any?>()
        fun context(): Context = FakeContext(stored)
        assertTrue("shown by default", TerminalSettings.isStatusBar(context()))
        TerminalSettings.setStatusBar(context(), false)
        assertFalse(TerminalSettings.isStatusBar(context()))
        assertTrue("other settings are untouched", TerminalSettings.isKeepBlackTheme(context()))
        TerminalSettings.setStatusBar(context(), true)
        assertTrue(TerminalSettings.isStatusBar(context()))
    }

    @Test
    fun theSwitchHidesTheWholeStrip() {
        val sources = File(main, "java/me/zhanghai/android/files/terminal")
        val apply = File(sources, "TerminalActivity.kt").readText()
            .substringAfter("private fun applyPreferences() {").substringBefore("\n    }")
        // isVisible = false is GONE: the terminal takes the height it leaves.
        assertTrue(apply.contains("layoutTerminalHud?.isVisible = TerminalSettings.isStatusBar(this)"))
        val dialog = File(sources, "TerminalPreferencesDialog.kt").readText()
        assertTrue(dialog.contains("TerminalSettings.setStatusBar(ctx, isChecked)"))
        val layout = File(main, "res/layout/terminal_preferences_dialog.xml").readText()
        assertTrue(layout.contains("@+id/switchStatusBar\""))
        assertTrue(layout.contains("@string/terminal_pref_status_bar"))
    }
}
