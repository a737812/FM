/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.filelist

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.io.InputStream

/**
 * Reports #1248-#1252: a 21 MB script in /data/adb "was empty (0 bytes)" and "safe (0 warnings)",
 * because a file the app has no access to has length() 0 and its failed read was taken as no text.
 */
class RootScriptRunTest {
    /** For java.io.File, a file in a folder of root is like one that is not there. */
    private val unreadable = File("/om-root-only/adb/script.sh")

    private val main: File = File("src/main").takeIf { it.isDirectory } ?: File("app/src/main")

    private fun source(name: String) = File(main, "java/me/zhanghai/android/files/$name").readText()

    private fun denied(): Nothing = throw IOException("EACCES")

    @Test
    fun aScriptOfRootHasTheSizeItsProviderSays() {
        assertEquals(0L, unreadable.length())
        assertEquals(22014464L, ScriptFileAccess.knownSize({ 22014464L }, unreadable) { null })
    }

    @Test
    fun withoutTheProviderTheRootShellIsAsked() {
        assertEquals(22014464L, ScriptFileAccess.knownSize({ denied() }, unreadable) { 22014464L })
    }

    @Test
    fun aFileNobodyCanReadIsNotEmpty() {
        val size = ScriptFileAccess.knownSize({ denied() }, unreadable) { denied() }
        assertNull(size)
        assertFalse(ScriptFileAccess.isKnownEmpty(size) { denied() })
        // Neither is one said to have 0 bytes that cannot be opened, or that has something in it.
        assertFalse(ScriptFileAccess.isKnownEmpty(0L) { denied() })
        assertFalse(ScriptFileAccess.isKnownEmpty(0L) { '#'.code })
    }

    @Test
    fun aFileWithNothingInItIsEmpty() {
        val file = File.createTempFile("om-empty", ".sh")
        try {
            val size = ScriptFileAccess.knownSize({ denied() }, file) { null }
            assertEquals(0L, size)
            assertTrue(ScriptFileAccess.isKnownEmpty(size) { file.inputStream().use { it.read() } })
        } finally {
            file.delete()
        }
    }

    @Test
    fun aScriptThatCouldNotBeReadIsNotSafe() {
        val analysis = ScriptRunnerHelper.analyzeScript(null, "/data/adb/script.sh")
        assertNull("An unread script must not be reported as having 0 warnings", analysis.report)
        val read = ScriptRunnerHelper.analyzeScript(
            ScriptFileAccess.Head("#!/system/bin/sh\r\necho hi\r\n".toByteArray(), false), "/data/adb/script.sh"
        )
        assertEquals(0, read.report!!.totalFindings)
        assertEquals("#!/system/bin/sh", read.shebang)
        assertTrue(read.hasCrlf)
        assertFalse(read.truncated)
    }

    /** The script of the report: 72,008 lines, 21 MB. It is made while it is read. */
    private class HugeScript(private val lines: Int) : InputStream() {
        private var line = 0
        private var current = ByteArray(0)
        private var position = 0
        var served = 0L
            private set

        private fun fill(): Boolean {
            if (position < current.size) return true
            if (line == lines) return false
            current = when (line) {
                0 -> "#!/system/bin/sh\n"
                1 -> "rm -rf /system/app/Foo\n"
                else -> "echo \"" + "menu $line ".repeat(28) + "\" # \$(id)\n"
            }.toByteArray()
            line++
            position = 0
            return true
        }

        override fun read(): Int {
            if (!fill()) return -1
            served++
            return current[position++].toInt() and 0xFF
        }

        /** Few bytes at a time, as the root service gives them. */
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!fill()) return -1
            val count = minOf(len, current.size - position)
            current.copyInto(b, off, position, position + count)
            position += count
            served += count
            return count
        }
    }

    @Test(timeout = 60_000)
    fun aHugeScriptIsCheckedByItsFirstMegabyte() {
        val script = HugeScript(72_008)
        val head = ScriptFileAccess.readHead(script, ScriptFileAccess.MAX_HEAD_BYTES)
        assertTrue(head.truncated)
        assertEquals(ScriptFileAccess.MAX_HEAD_BYTES, head.bytes.size)
        assertEquals("Nothing else is read", ScriptFileAccess.MAX_HEAD_BYTES + 1L, script.served)

        val analysis = ScriptRunnerHelper.analyzeScript(head, "/data/adb/DominancePainel_25.6_EN.sh")
        assertTrue(analysis.truncated)
        assertNotNull(analysis.report)
        assertEquals(1, analysis.report!!.deletions.size)
    }

    @Test
    fun aHeadThatFitsIsNotTruncated() {
        val head = ScriptFileAccess.readHead("abcd".byteInputStream(), 4)
        assertEquals("abcd", String(head.bytes))
        assertFalse(head.truncated)
        assertTrue(ScriptFileAccess.readHead("abcde".byteInputStream(), 4).truncated)
    }

    @Test
    fun runningAScriptNeverTrustsJavaIoFile() {
        val runner = source("filelist/ScriptRunnerHelper.kt")
        assertFalse("File.length() is 0 for a file of root", runner.contains(".length()"))
        val launch = runner.substringAfter("private fun executeScriptOrBinary(").substringBefore("\n    }\n")
        assertTrue("The file is read off the main thread", launch.contains("withContext(Dispatchers.IO) { checkBeforeRunning("))
        val check = runner.substringAfter("private fun checkBeforeRunning(").substringBefore("\n    }\n")
        assertTrue(check.contains("ScriptFileAccess.isEmpty(path)"))
        assertTrue("DFRoot still refuses before a root run", check.contains("dfrootRefusesBeforeRunning(path)"))
        assertTrue("The warnings are still shown before a root run", runner.contains("report.totalFindings > 0 && willRunAsRoot(activity)"))
        assertFalse(source("terminal/tracer/ScriptAuditDialogFragment.kt").contains("file.readText()"))
    }

    @Test
    fun runAsRootIsInTheDialogOfTheScript() {
        assertTrue(File(main, "res/layout/dialog_mt_file_properties.xml").readText().contains("@+id/checkPropRoot"))
        assertFalse(File(main, "res/layout/script_preferences_dialog.xml").readText().contains("checkRoot"))
        val runner = source("filelist/ScriptRunnerHelper.kt")
        assertTrue(runner.contains("R.id.checkPropRoot"))
        assertTrue(runner.contains("putBoolean(KEY_EXEC_ROOT, isChecked)"))
        assertTrue(source("fileproperties/FilePropertiesDialogFragment.kt").contains("fromProperties = true"))
    }

    @Test
    fun permissionsAreInTheFileMenu() {
        val layout = File(main, "res/layout/dialog_mt_file_menu.xml").readText()
        val cell = layout.substringAfter("@+id/btnPermissions", "").substringBefore("</LinearLayout>")
        assertTrue(cell.contains("@string/om_tool_permissions"))
        val menu = source("filelist/MtFileMenuHelper.kt")
        assertTrue(menu.substringAfter("btnPermissions.setOnClickListener").substringBefore("btnCompare").contains("showPermissionsDialog(file)"))
    }
}
