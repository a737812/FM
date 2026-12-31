/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.settingsdb

/** What can be changed in Android's settings tables, and how; apart from the phone so that it can be tested. */
object SettingsAccess {

    /** [COMMAND]: Android's `settings` with root or Shizuku. [APP]: OpenManager itself, by a permission it was given. */
    enum class Via { COMMAND, APP, NONE }

    enum class Notice { READ_ONLY, PARTIAL, NONE }

    /**
     * Root and Shizuku go first: they reach every setting. WRITE_SECURE_SETTINGS opens the three
     * tables; "Modify system settings" ([canWriteSystemSettings]) only the system one.
     */
    fun via(
        namespace: String, hasCommand: Boolean, hasWriteSecureSettings: Boolean, canWriteSystemSettings: Boolean
    ): Via = when {
        namespace !in SettingsList.NAMESPACES -> Via.NONE
        hasCommand -> Via.COMMAND
        hasWriteSecureSettings || (namespace == "system" && canWriteSystemSettings) -> Via.APP
        else -> Via.NONE
    }

    /**
     * What to say about the settings on screen: [shown] are their tables and [writable] the ones
     * that can be changed. [isPartial]: Android leaves some of these settings out.
     */
    fun notice(shown: Set<String>, writable: Set<String>, isPartial: Boolean): Notice = when {
        !writable.containsAll(shown) -> Notice.READ_ONLY
        isPartial -> Notice.PARTIAL
        else -> Notice.NONE
    }
}
