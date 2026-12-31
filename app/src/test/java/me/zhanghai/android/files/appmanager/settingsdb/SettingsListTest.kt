/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.settingsdb

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsListTest {
    @Test
    fun readsNamesAndValues() {
        val values = SettingsList.parse("volume_ring=5\nempty=\nurl=a=b&c=d\nadb_enabled=1\n")
        assertEquals(mapOf("volume_ring" to "5", "empty" to "", "url" to "a=b&c=d", "adb_enabled" to "1"), values)
        assertTrue(SettingsList.parse("").isEmpty())
    }

    @Test
    fun aValueWithSeveralLinesStaysWhole() {
        val values = SettingsList.parse("json={\n  \"a\": 1\n}\nnext=2")
        assertEquals("{\n  \"a\": 1\n}", values["json"])
        assertEquals("2", values["next"])
    }

    @Test
    fun theExactValueWinsAndNothingIsAdded() {
        val values = SettingsList.parse("a=1\nb=2", mapOf("a" to "1\n", "z" to "9"))
        assertEquals(mapOf("a" to "1\n", "b" to "2"), values)
    }

    @Test
    fun theShellGetsTheTextAsItIs() {
        assertEquals("settings put system 'k' 'it'\\''s \$(id) `id` ; rm'", SettingsList.putCommand("system", "k", "it's \$(id) `id` ; rm"))
        assertEquals("settings delete global 'k'", SettingsList.deleteCommand("global", "k"))
        assertThrows(IllegalArgumentException::class.java) { SettingsList.putCommand("system; id", "k", "v") }
    }

    @Test
    fun namesThatTheCommandWouldTakeApart() {
        for (name in listOf("", "--user", "a b", "a=b", "a\nb")) assertFalse(name, SettingsList.isValidName(name))
        for (name in listOf("adb_enabled", "a.b-c:d/e", "año")) assertTrue(name, SettingsList.isValidName(name))
    }

    @Test
    fun searchesByNameAndValue() {
        assertTrue(SettingsList.matches("screen_off_timeout", "30000", "OFF screen"))
        assertTrue(SettingsList.matches("screen_off_timeout", "30000", "timeout 300"))
        assertFalse(SettingsList.matches("screen_off_timeout", null, "300"))
    }
}
