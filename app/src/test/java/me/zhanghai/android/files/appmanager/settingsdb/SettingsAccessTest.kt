/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.settingsdb

import me.zhanghai.android.files.appmanager.settingsdb.SettingsAccess.Notice
import me.zhanghai.android.files.appmanager.settingsdb.SettingsAccess.Via
import org.junit.Assert.assertEquals
import org.junit.Test

/** Telegram #1190: the settings can be changed with WRITE_SECURE_SETTINGS, without root or Shizuku. */
class SettingsAccessTest {
    private val all = SettingsList.NAMESPACES.toSet()

    private fun via(command: Boolean, secure: Boolean, system: Boolean): List<Via> =
        SettingsList.NAMESPACES.map { SettingsAccess.via(it, command, secure, system) }

    @Test
    fun rootOrShizukuGoFirst() {
        for (secure in listOf(false, true)) for (system in listOf(false, true)) {
            assertEquals(listOf(Via.COMMAND, Via.COMMAND, Via.COMMAND), via(true, secure, system))
        }
    }

    @Test
    fun aGrantedPermissionIsEnough() {
        assertEquals(listOf(Via.APP, Via.APP, Via.APP), via(command = false, secure = true, system = false))
        assertEquals(listOf(Via.APP, Via.NONE, Via.NONE), via(command = false, secure = false, system = true))
        assertEquals(listOf(Via.NONE, Via.NONE, Via.NONE), via(command = false, secure = false, system = false))
    }

    @Test
    fun onlyTheTablesOfAndroid() {
        assertEquals(Via.NONE, SettingsAccess.via("changed", true, true, true))
    }

    @Test
    fun readOnlyIsSaidOnlyOfWhatCannotBeChanged() {
        assertEquals(Notice.READ_ONLY, SettingsAccess.notice(setOf("secure"), emptySet(), true))
        assertEquals(Notice.READ_ONLY, SettingsAccess.notice(setOf("secure"), setOf("system"), true))
        assertEquals(Notice.PARTIAL, SettingsAccess.notice(setOf("system"), setOf("system"), true))
        assertEquals(Notice.NONE, SettingsAccess.notice(setOf("secure"), all, false))
        // The changed ones, from several tables.
        assertEquals(Notice.READ_ONLY, SettingsAccess.notice(setOf("system", "global"), setOf("system"), false))
        assertEquals(Notice.NONE, SettingsAccess.notice(setOf("system", "global"), all, false))
    }
}
