/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** What the tools of the memory accept, and that nothing of it is more than a word for the shell of root. */
class MemoryRulesTest {
    private val client = McpClient("a", "a", "", mapOf(McpGroup.MEMORY to McpAccess.READ), true)

    private fun call(vararg arguments: Pair<String, Any>) =
        McpCall(client, JSONObject().apply { for ((name, value) in arguments) put(name, value) }) { _, _, _ -> }

    private fun refused(what: () -> Any): String {
        val value = try {
            what()
        } catch (e: McpToolException) {
            return e.message!!
        }
        fail("It was accepted: $value")
        return ""
    }

    private fun pid(value: Any) = MemoryRules.number(call("pid" to value), "pid", 0, 1L..MemoryRules.MAX_PID)

    @Test
    fun `a process is a positive number`() {
        assertEquals("1234", pid(1234))
        // The last one would be the process 1 if its other half was lost.
        for (bad in listOf<Any>(0, -1, 4_194_305, 4_294_967_297L)) assertTrue("pid" in refused { pid(bad) })
        refused { MemoryRules.number(call(), "pid", 0, 1L..MemoryRules.MAX_PID) }
    }

    @Test
    fun `sizes and limits are not changed in silence`() {
        assertEquals("64", MemoryRules.number(call(), "size", 64, 1L..16_384))
        assertEquals("16384", MemoryRules.number(call("size" to 16_384), "size", 64, 1L..16_384))
        for (bad in listOf(0, -5, 16_385)) refused { MemoryRules.number(call("size" to bad), "size", 64, 1L..16_384) }
    }

    @Test
    fun `addresses are hexadecimal or from a library`() {
        for (good in listOf("0x7f10002000", "0XB400007A12345678", "libil2cpp.so+0x1234", "libc.so!0x10", "/data/app/~~a_-Z==/com.x-1==/lib/arm64/libx.so+0x0")) {
            assertEquals(good, MemoryRules.address(call("address" to good), "address"))
        }
        for (bad in listOf(
            "", "7f10", "123456", "0x", "0xZZ", "0x11112222333344445", " 0x10", "0x10\n", "-0x10", "libx.so", "libx.so+10", "libx.so+", "+0x10",
            "0x10; reboot", "$(id)+0x1", "`id`+0x1", "a'b+0x1", "a b+0x1", "a\nb+0x1", "--out+0x1;"
        )) refused { MemoryRules.address(call("address" to bad), "address") }
        assertTrue("memory_modules" in refused { MemoryRules.address(call("address" to "libc++_shared.so+0x10"), "address") })
    }

    @Test
    fun `offsets of a chain`() {
        assertEquals("0x10,-0x8,0x0", MemoryRules.offsets(listOf("0x10", "-0x8", "0x0")))
        refused { MemoryRules.offsets(emptyList()) }
        refused { MemoryRules.offsets(List(MemoryRules.MAX_OFFSETS + 1) { "0x1" }) }
        for (bad in listOf("", "10", "0x10,0x20", "--0x1", "0x1 ", "0x1;id")) refused { MemoryRules.offsets(listOf("0x1", bad)) }
    }

    @Test
    fun `patterns of bytes`() {
        for (same in listOf("48 8B ?? C0", "488b??c0", " 48 8b ? c0\n", "488b?c0")) assertEquals("48 8B ?? C0", MemoryRules.pattern(same))
        for (bad in listOf("", "  ", "??", "? ?? ?", "4", "48 8", "4 8", "4? 8B", "ZZ", "48; id", "0x48", "٤٨")) refused { MemoryRules.pattern(bad) }
        assertEquals(MemoryRules.MAX_PATTERN, MemoryRules.pattern("ab".repeat(MemoryRules.MAX_PATTERN)).split(' ').size)
        refused { MemoryRules.pattern("ab".repeat(MemoryRules.MAX_PATTERN + 1)) }
        refused { MemoryRules.pattern("?".repeat(100_000) + "x") }
    }

    @Test
    fun `a library is only saved in the shared storage`() {
        val folder = Files.createTempDirectory("om_memory").toFile().canonicalFile
        try {
            val storage = File(folder, "storage").apply { mkdir() }
            File(folder, "private").mkdir()
            Files.createSymbolicLink(File(storage, "link").toPath(), File(folder, "private").toPath())
            assertEquals(File(storage, "a b'c.so"), MemoryRules.output("$storage/a b'c.so", storage))
            for (bad in listOf(
                "a.so", "", "$storage", "$storage/", "$storage/../private/a.so", "$storage/./a.so", "$storage/a\n.so", "$storage/a\u0000.so",
                "$storage/link/a.so", "${storage}2/a.so", "$folder/private/a.so", "/data/system/packages.xml"
            )) refused { MemoryRules.output(bad, storage) }
        } finally {
            folder.deleteRecursively()
        }
    }

    /** With a program that writes its arguments in the place of the engine. */
    private fun shell(pid: String, ownUid: Int, ownPackage: String, vararg arguments: String): List<String> {
        val folder = Files.createTempDirectory("om_memory").toFile()
        try {
            val program = File(folder, "it's lib.so").apply {
                writeText("#!/bin/sh\necho \"\$\$\"\nprintf '<%s>\\n' \"\$@\"\n")
                setExecutable(true)
            }
            val process = ProcessBuilder("sh", "-c", MemoryRules.script(program.path, pid, ownUid, ownPackage, arguments.toList())).redirectErrorStream(true).start()
            return process.inputStream.bufferedReader().readLines().also { process.waitFor() }
        } finally {
            folder.deleteRecursively()
        }
    }

    private val self = File("/proc/self").canonicalFile.name
    private val uid = File("/proc/self/status").readLines().first { it.startsWith("Uid:") }.split('\t')[1].toInt()

    @Test
    fun `each argument gets whole to the engine`() {
        val hostile = arrayOf("a b", "'; id; '", "$(id)", "`id`", "a\nb", "\\", "\"", "*", "", "--x")
        val lines = shell(self, 999_999, "not.this.one", *hostile)
        // What is stopped is the engine itself: it has the number that was said before.
        assertEquals(lines[0], lines[1])
        assertEquals(hostile.joinToString("\n") { "<$it>" }, lines.drop(2).joinToString("\n"))
    }

    @Test
    fun `our own memory is not read`() {
        val ours = "The memory of OpenManager is not available"
        assertEquals(ours, refused { MemoryRules.answer(shell(self, uid, "not.this.one", "read").joinToString("\n")) })
        // As the one of root that works for us: another user, with our name.
        assertEquals(ours, refused { MemoryRules.answer(shell(self, 999_999, "java", "read").joinToString("\n")) })
        assertEquals("There is no process 4194304", refused { MemoryRules.answer(shell("4194304", 999_999, "x", "read").joinToString("\n")) })
    }

    @Test
    fun `answers keep all their digits`() {
        val value = MemoryRules.answer("12\nWARNING: linker: x\n{\"address\":12970367451118456832,\"type\":\"u64\",\"value\":18446744073709551615,\"hex\":\"ff\"}\n")
        assertEquals("0xb400007a12345000", value.getString("address"))
        assertEquals("18446744073709551615", value.get("value"))
        assertEquals("0xffff", MemoryRules.answer("{\"address\":16,\"type\":\"ptr\",\"value\":65535}").get("value"))
        assertEquals("-9007199254740993", MemoryRules.answer("{\"address\":16,\"type\":\"i64\",\"value\":-9007199254740993}").get("value"))
        assertEquals(-5, MemoryRules.answer("{\"address\":16,\"type\":\"i32\",\"value\":-5}").getInt("value"))
        // Sizes are not addresses: they stay as numbers.
        val dump = MemoryRules.answer("{\"base\":4096,\"module\":\"libc.so\",\"size\":8192,\"skipped_bytes\":4096,\"out\":\"/x\"}")
        assertEquals("0x1000 8192 4096", "${dump.get("base")} ${dump.getLong("size")} ${dump.getLong("skipped_bytes")}")
        val chain = MemoryRules.answer("{\"resolved\":false,\"steps\":[{\"read_at\":4096,\"pointer\":null}]}")
        assertTrue(chain.getJSONArray("steps").getJSONObject(0).run { getString("read_at") == "0x1000" && isNull("pointer") })
        // A text of the process that looks like a part of the answer stays as it is.
        val text = "\"address\":1,\"type\":\"ptr\",\"value\":2"
        assertEquals(text, MemoryRules.answer("{\"address\":16,\"length\":3,\"text\":${JSONObject.quote(text)}}").getString("text"))
        assertEquals("no root", refused { MemoryRules.answer("7\n{\"error\":\"no root\"}\n") })
        assertTrue("not found" in refused { MemoryRules.answer("7\nsh: not found\n") })
    }

    @Test
    fun `long lists come in parts`() {
        fun list(vararg arguments: Pair<String, Any>): JSONObject {
            val all = JSONArray()
            for (i in 0 until 10) all.put(JSONObject().put("path", if (i % 2 == 0) "/system/lib64/lib$i.so" else "[anon:$i]"))
            return MemoryRules.page(JSONObject().put("count", 10).put("modules", all), "modules", call(*arguments), 3, 5)
        }
        assertEquals(3, list().getInt("shown"))
        val part = list("query" to "LIB64", "skip" to 3, "limit" to 5)
        assertEquals("5 2 10", "${part.getInt("matched")} ${part.getInt("shown")} ${part.getInt("count")}")
        assertEquals("/system/lib64/lib6.so", part.getJSONArray("modules").getJSONObject(0).getString("path"))
        refused { list("limit" to 6) }
        refused { list("skip" to -1) }
    }

    @Test
    fun `without permission for it, it does not exist`() {
        val tool = McpTool("memory_read", McpGroup.MEMORY, McpAccess.READ, "", "", McpSchema(), needsRoot = true) { McpResult.text("") }
        assertTrue(client.allows(tool))
        assertFalse(McpClient("a", "a", "", mapOf(McpGroup.MEMORY to McpAccess.READ), false).allows(tool))
        assertFalse(McpClient("a", "a", "", McpGroup.entries.filter { it != McpGroup.MEMORY }.associateWith { McpAccess.CHANGE }, true).allows(tool))
        fun isReadOnly() = tool.toJson().getJSONObject("annotations").getBoolean("readOnlyHint")
        assertTrue(isReadOnly())
        tool.leavesFile = true
        assertFalse(isReadOnly())
    }
}
