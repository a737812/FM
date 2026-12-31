/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TerminalExitDiagnosisTest {

    private val ansi = Regex("""\u001b\[[0-9;?]*[A-Za-z]""")

    @Test
    fun detectsRootOnlyPathPermissionDenied() {
        val result = TerminalExitDiagnosis.diagnose(
            exitCode = 1,
            rawTranscript = "cp: bad '/data/adb/paradise-loader.sh': Permission denied\n",
            scriptPath = "/data/adb/paradise-loader.sh",
            isRoot = false
        )
        assertEquals(TerminalExitDiagnosis.Kind.NEEDS_ROOT, result?.kind)
        assertEquals("/data/adb/paradise-loader.sh", result?.detailPath)
    }

    @Test
    fun detectsMissingExecutePermissions755Or777() {
        val result = TerminalExitDiagnosis.diagnose(
            exitCode = 126,
            rawTranscript = "sh: /data/local/tmp/tool: can't execute: Permission denied\n",
            scriptPath = "/data/local/tmp/tool",
            isRoot = true
        )
        assertEquals(TerminalExitDiagnosis.Kind.MISSING_EXEC_PERM, result?.kind)
    }

    @Test
    fun detectsNoExecStorageAndOtherCommonErrors() {
        assertEquals(
            TerminalExitDiagnosis.Kind.NOEXEC_STORAGE,
            TerminalExitDiagnosis.diagnose(
                126,
                "sh: /storage/emulated/0/Download/run.bin: Permission denied",
                "/storage/emulated/0/Download/run.bin",
                isRoot = false
            )?.kind
        )
        assertEquals(
            TerminalExitDiagnosis.Kind.CRLF_OR_SHEBANG,
            TerminalExitDiagnosis.diagnose(127, "sh: /system/bin/sh^M: bad interpreter", null, false)?.kind
        )
        assertEquals(
            TerminalExitDiagnosis.Kind.BAD_ARCH,
            TerminalExitDiagnosis.diagnose(126, "/data/local/tmp/x: Exec format error", null, true)?.kind
        )
        assertEquals(
            TerminalExitDiagnosis.Kind.READ_ONLY_FS,
            TerminalExitDiagnosis.diagnose(1, "touch: /system/x: Read-only file system", null, true)?.kind
        )
        assertEquals(
            TerminalExitDiagnosis.Kind.NOT_FOUND,
            TerminalExitDiagnosis.diagnose(127, "sh: python3: inaccessible or not found", null, false)?.kind
        )
        assertEquals(
            TerminalExitDiagnosis.Kind.KILLED_SIGKILL,
            TerminalExitDiagnosis.diagnose(-9, "", null, false)?.kind
        )
        assertEquals(
            TerminalExitDiagnosis.Kind.CRASHED_SIGSEGV,
            TerminalExitDiagnosis.diagnose(139, "", null, true)?.kind
        )
        assertNull(TerminalExitDiagnosis.diagnose(0, "Permission denied", "/data/adb/x", false))
    }

    @Test
    fun cliKitCardAlignsBordersForLatinCyrillicAndCjk() {
        val cases = listOf(
            Triple("Permission", "Missing execute permissions (chmod 755 / 777)", "Open Permissions -> set 755 or 777"),
            Triple("Доступ", "Для этого пути требуются права root", "Включите «Запустить с правами root» и повторите"),
            Triple("权限", "缺少执行权限（chmod 755 / 777）", "打开“权限”设为 755 或 777，或开启 Root")
        )
        for ((title, cause, fix) in cases) {
            val rendered = TerminalStatus.card(title, cause, fix, TerminalStatus.Mark.WARN, width = 44)
            val plainLines = ansi.replace(rendered, "").trimEnd('\r', '\n').split("\r\n")
            assertTrue("Expected at least 4 lines in card", plainLines.size >= 4)
            assertTrue(plainLines.first().startsWith("╭─ "))
            assertTrue(plainLines.first().endsWith("╮"))
            assertTrue(plainLines.last().startsWith("╰"))
            assertTrue(plainLines.last().endsWith("╯"))
            val expectedWidth = TerminalStatus.displayWidth(plainLines.first())
            assertEquals(44, expectedWidth)
            for (line in plainLines) {
                assertEquals("Misaligned border on: $line", expectedWidth, TerminalStatus.displayWidth(line))
            }
            assertFalse(rendered.contains("\n\n"))
        }
    }
}
