/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class McpTextsTest {
    @Test
    fun `every text is in every language`() {
        for (text in Texts.entries) assertEquals(text.name, Texts.LANGUAGES.size, text.count)
        for (group in McpGroup.entries) assertTrue(Texts.of(group).get() != Texts.detailOf(group).get())
        for (access in McpAccess.entries) Texts.of(access)
        // Next to an update of the plugin, a button to read the list again cannot say the same.
        for (text in Texts.entries) assertTrue(text.name, text.isIn("es") != "Actualizar" && text.isIn("pt") != "Atualizar")
    }

    @Test
    fun `nothing of what is asked is hidden`() {
        assertEquals("rm /sdcard/a\nñ 日本", McpService.readable("rm /sdcard/a\nñ 日本"))
        // A character that writes backwards what follows, and one that goes back over the line.
        assertEquals("a\\u202etxt.exe\\u000d", McpService.readable("a\u202Etxt.exe\r"))
        val long = McpService.readable("a".repeat(5000) + "; rm -rf /sdcard")
        assertTrue(long.length < 1700 && long.endsWith("rm -rf /sdcard") && "+3416" in long)
    }
}
