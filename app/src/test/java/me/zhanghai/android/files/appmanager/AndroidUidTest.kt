/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager

import me.zhanghai.android.files.appmanager.running.RunningAppModel
import me.zhanghai.android.files.appmanager.running.RunningAppsLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AndroidUidTest {
    private val names = mapOf(
        0 to "root", 1000 to "system", 1001 to "radio", 1002 to "bluetooth", 2000 to "shell", 9999 to "nobody", 2906 to "2906",
        10000 to "u0_a0", 10147 to "u0_a147", 10385 to "u0_a385", 19999 to "u0_a9999", 20147 to "u0_a147_sdksandbox", 50147 to "u0_a147_shared",
        90000 to "u0_i0", 98999 to "u0_i8999", 99000 to "u0_ai0", 99001 to "u0_ai1", 99999 to "u0_ai999",
        1000000 to "u10_root", 1001000 to "u10_system", 1002906 to "u10_2906", 1010147 to "u10_a147", 1110147 to "u11_a147", 1099001 to "u10_ai1", 99910147 to "u999_a147"
    )

    @Test
    fun `it is written as Android does, and read back`() {
        for ((uid, name) in names) {
            assertEquals(name, formatAndroidUid(uid))
            assertEquals(name, uid, parseAndroidUid(name))
            assertEquals(uid, parseAndroidUid(uid.toString()))
        }
        assertEquals("-1", formatAndroidUid(-1))
        assertEquals(10, androidUserId(1010147))
        assertEquals(10147, androidAppId(1010147))
    }

    @Test
    fun `ps counts all the isolated ones together`() {
        assertEquals(99001, parseAndroidUid("u0_i9001"))
        assertEquals(1099001, parseAndroidUid("u10_i9001"))
    }

    @Test
    fun `what is not a user is not taken for one`() {
        for (bad in listOf("", "vendor_qrtr", "u0_", "u0_a", "u0_a10147", "u0_b1", "a147", "u0_i5_shared", "u0_ai1000", "-1", "u99999999999_a1", "u30000_a1", "u0_a99999999999", "u0_100000")) {
            assertNull(bad, parseAndroidUid(bad))
        }
    }

    @Test
    fun `the processes say it the same wherever they were read`() {
        val ps = LinkedHashMap<Int, RunningAppModel>()
        RunningAppsLoader.parsePsOutput(
            listOf(
                "PID PPID USER RSS STAT NAME", "1 0 root 2144 S init", "20 1 radio 100 S rild", "30 1 u0_a147 100 S com.one", "31 1 u10_a147 100 S com.one",
                "32 1 u0_i9001 100 S com.one:sandbox", "40 1 vendor_qrtr 100 S qrtr-ns"
            ), emptyMap(), emptyMap(), ps
        )
        assertEquals(
            listOf("0 root", "1001 radio", "10147 u0_a147", "1010147 u10_a147", "99001 u0_ai1", "-1 vendor_qrtr"),
            ps.values.map { "${it.uid} ${it.user}" }
        )
        val dumpsys = LinkedHashMap<Int, RunningAppModel>()
        RunningAppsLoader.parseDumpsysOutput(
            listOf(
                "  *APP* UID 10147 ProcessRecord{a1b2c3d 14500:com.one/u0a147}", "  *APP* UID 1010147 ProcessRecord{a1b2c3e 14501:com.one/u10a147}",
                "  *PERS* UID 1001000 ProcessRecord{a1b2c3f 14502:com.two/u10s1000}"
            ), emptyMap(), dumpsys
        )
        assertEquals(listOf("u0_a147 false", "u10_a147 false", "u10_system true"), dumpsys.values.map { "${it.user} ${it.isSystem}" })
    }
}
