/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import me.zhanghai.android.files.viewer.elf.R2Session
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpSoToolsTest {
    private val names = listOf("so_info", "so_functions", "so_strings", "so_disasm", "so_decompile", "so_xrefs")
    private var isInstalled = true
    private var answer = "{}"
    private var closed = 0
    private val asked = ArrayList<List<String>>()

    private val tools = SoTools({ isInstalled }) { call ->
        if (call.string("path").startsWith("/data/data/")) throw McpToolException("The private folder of OpenManager is not available")
        R2Session(call.string("path"), { arguments, _ -> asked += arguments; answer }) { closed++ }
    }.tools
    private val protocol = McpProtocol("1", "", tools, emptyList(), { _, _, _ -> true }) { _, _, _, _ -> }

    private fun client(group: McpGroup, access: McpAccess) = McpClient("a", "Claude", "hash", mapOf(group to access), canUseRoot = false)
    private val reader = client(McpGroup.CODE, McpAccess.READ)

    private fun ask(method: String, params: JSONObject = JSONObject(), client: McpClient = reader): JSONObject = protocol.handle(
        JSONObject().put("jsonrpc", "2.0").put("id", 1).put("method", method).put("params", params).toString(), { null }, client
    ) {}.body!!

    private fun offered(client: McpClient): List<JSONObject> =
        ask("tools/list", client = client).getJSONObject("result").getJSONArray("tools").let { list -> (0 until list.length()).map { list.getJSONObject(it) } }

    private fun call(name: String, vararg arguments: Pair<String, Any>, client: McpClient = reader): JSONObject =
        ask("tools/call", JSONObject().put("name", name).put("arguments", JSONObject(mapOf("path" to "/sdcard/libx.so", *arguments))), client)

    private fun JSONObject.text(): String = getJSONObject("result").getJSONArray("content").getJSONObject(0).getString("text")
    private fun JSONObject.isError(): Boolean = getJSONObject("result").optBoolean("isError")
    private fun JSONObject.data(): JSONObject = getJSONObject("result").getJSONObject("structuredContent")

    @Test
    fun `six tools of the code that only read`() {
        assertEquals(names, tools.map { it.name })
        for (tool in tools) assertTrue(tool.name, tool.group == McpGroup.CODE && tool.access == McpAccess.READ && !tool.needsRoot && !tool.isDestructive)
        val offered = offered(reader)
        assertEquals(names, offered.map { it.getString("name") })
        for (tool in offered) {
            val annotations = tool.getJSONObject("annotations")
            assertTrue(annotations.getBoolean("readOnlyHint"))
            assertFalse(annotations.getBoolean("destructiveHint"))
        }
        assertEquals(names, offered(reader.strict()).map { it.getString("name") })
    }

    @Test
    fun `only with the permission of the code`() {
        for (client in listOf(client(McpGroup.CODE, McpAccess.NONE), client(McpGroup.FILES, McpAccess.CHANGE))) {
            assertEquals(emptyList<String>(), offered(client).map { it.getString("name") })
            for (name in names) assertEquals(McpProtocol.INVALID_PARAMS, call(name, "target" to "main", client = client).getJSONObject("error").getInt("code"))
        }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `their arguments`() {
        fun list(array: JSONArray) = (0 until array.length()).map { array.getString(it) }
        val schemas = offered(reader).associate { it.getString("name") to it.getJSONObject("inputSchema") }
        val expected = mapOf(
            "so_info" to setOf("path"), "so_functions" to setOf("path", "filter", "limit"), "so_strings" to setOf("path", "filter", "limit"),
            "so_disasm" to setOf("path", "target", "lines"), "so_decompile" to setOf("path", "target"), "so_xrefs" to setOf("path", "target")
        )
        for ((name, arguments) in expected) {
            val schema = schemas.getValue(name)
            assertEquals(name, arguments, schema.getJSONObject("properties").keys().asSequence().toSet())
            assertEquals(name, arguments.filter { it == "path" || it == "target" }, list(schema.getJSONArray("required")))
            assertFalse(schema.getBoolean("additionalProperties"))
        }
        assertTrue(call("so_disasm").text().startsWith("Missing argument \"target\""))
        assertTrue(call("so_info", "command" to "id").text().startsWith("Unknown argument"))
        assertTrue(call("so_functions", "limit" to "all").text().contains("must be of type integer"))
    }

    @Test
    fun `without the plugin it says what to install`() {
        isInstalled = false
        for (tool in tools) {
            val answer = if ("target" in tool.schema.properties.map { it.name }) call(tool.name, "target" to "main") else call(tool.name)
            assertTrue(tool.name, answer.isError())
            assertTrue(answer.text(), "install 'r2-decompiler' from the OpenManager Plugins Store" in answer.text())
        }
        assertTrue(asked.isEmpty())
    }

    @Test
    fun `what is asked and what comes back`() {
        answer = """{"ok":true,"total":7,"functions":[{"name":"main","addr":"0x1200","size":248}]}"""
        val functions = call("so_functions", "filter" to "ma", "limit" to 1).data()
        assertEquals("7 true main 0x1200", functions.run { "${getInt("total")} ${getBoolean("isCut")} ${getJSONArray("functions").getJSONObject(0).run { "${getString("name")} ${getString("addr")}" }}" })
        call("so_functions", "limit" to 1_000_000)
        answer = """{"ok":true,"addr":"0x1200","name":"main","c":"void main(void) {}"}"""
        assertEquals("main 0x1200\n\nvoid main(void) {}", call("so_decompile", "target" to "main").text())
        answer = """{"ok":true,"addr":"0x1200","to":[{"from":"0x1500","func":"caller","type":"CALL"}],"from":[]}"""
        assertEquals("caller", call("so_xrefs", "target" to "0x1200").data().getJSONArray("to").getJSONObject(0).getString("func"))
        answer = """{"ok":true,"file":"x","arch":"arm","bits":64,"format":"elf64","endian":"little","entry":"0x10","sections":[],"imports":[],"exports":[]}"""
        assertEquals("arm 64 false", call("so_info").data().run { "${getString("arch")} ${getInt("bits")} ${getBoolean("isCut")}" })
        val file = "/sdcard/libx.so"
        assertEquals(
            listOf(
                listOf("functions", file, "--filter", "ma", "--limit", "1"), listOf("functions", file, "--limit", "2000"),
                listOf("decompile", file, "main"), listOf("xrefs", file, "0x1200"), listOf("info", file)
            ), asked
        )
        // Each one leaves nothing behind.
        assertEquals(asked.size, closed)
    }

    @Test
    fun `what goes wrong is told in words`() {
        answer = """{"ok":false,"error":"Not an ELF file"}"""
        call("so_info").let { assertTrue(it.isError()); assertEquals("Not an ELF file", it.text()) }
        answer = "Segmentation fault"
        assertTrue(call("so_strings").run { isError() && "cannot be read" in text() })
        assertEquals(asked.size, closed)
        val before = asked.size
        assertTrue(call("so_decompile", "target" to "main; !id").run { isError() && "The target must be" in text() })
        assertTrue(call("so_functions", "filter" to "--limit").run { isError() && "The filter must be" in text() })
        assertTrue(call("so_info", "path" to "/data/data/com.y.om/x.so").run { isError() && "private folder" in text() })
        assertEquals(before, asked.size)
    }

    @Test
    fun `an answer always fits`() {
        val long = "x".repeat(300)
        fun many(write: (Int) -> JSONObject) = JSONArray((0 until 2_000).map(write))
        answer = JSONObject().put("ok", true).put("addr", "0x1").put("name", "main").put("asm", "nop\n".repeat(50_000)).toString()
        call("so_disasm", "target" to "main", "lines" to 2000).text().let {
            assertEquals(McpResult.MAX_TEXT, it.length)
            assertTrue(it.endsWith("Ask for fewer lines, or from an address further on]"))
        }
        answer = JSONObject().put("ok", true).put("addr", "0x1").put("name", "main").put("c", "x".repeat(100_000)).toString()
        assertTrue(call("so_decompile", "target" to "main").text().run { length == McpResult.MAX_TEXT && "so_disasm" in this })

        val function = many { JSONObject().put("name", long).put("addr", "0x$it").put("size", 1) }
        answer = JSONObject().put("ok", true).put("total", 2_000).put("functions", function).toString()
        checkCut("so_functions", "functions")
        answer = JSONObject().put("ok", true).put("total", 2_000).put("strings", many { JSONObject().put("vaddr", "0x$it").put("paddr", "0x$it").put("section", ".rodata").put("string", "\"/".repeat(5_000)) }).toString()
        checkCut("so_strings", "strings")
        answer = JSONObject().put("ok", true).put("addr", "0x1").put("to", many { JSONObject().put("from", "0x$it").put("func", long).put("type", "CALL") })
            .put("from", many { JSONObject().put("to", "0x$it").put("func", long).put("type", "CALL") }).toString()
        checkCut("so_xrefs", "to", "from")
        answer = JSONObject().put("ok", true).put("file", "x").put("arch", "arm").put("bits", 64).put("format", "elf64").put("endian", "little").put("entry", "0x1")
            .put("sections", many { JSONObject().put("name", long).put("vaddr", "0x$it").put("size", 1).put("perm", "r-x") })
            .put("imports", many { JSONObject().put("name", long).put("plt", "0x$it") }).put("exports", many { JSONObject().put("name", long).put("vaddr", "0x$it").put("size", 1) }).toString()
        checkCut("so_info", "sections", "imports", "exports")
    }

    private fun checkCut(name: String, vararg lists: String) {
        val answer = call(name, *(if (name == "so_xrefs") arrayOf("target" to "main") else emptyArray<Pair<String, Any>>()))
        assertTrue(name, answer.text().length <= McpResult.MAX_TEXT)
        assertTrue(name, answer.data().getBoolean("isCut"))
        for (list in lists) assertTrue("$name $list", answer.data().getJSONArray(list).length() in 1..1_999)
    }
}
