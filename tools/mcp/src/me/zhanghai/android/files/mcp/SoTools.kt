/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import me.zhanghai.android.files.viewer.elf.R2Bridge
import me.zhanghai.android.files.viewer.elf.R2Exception
import me.zhanghai.android.files.viewer.elf.R2Session
import me.zhanghai.android.files.viewer.elf.SoInfo
import me.zhanghai.android.files.viewer.elf.SoXref
import org.json.JSONArray
import org.json.JSONObject

/**
 * Inside a native library, without running it: its functions, texts, assembly and C. All of it comes
 * from the optional plugin r2-decompiler (radare2 and Ghidra), through [R2Bridge], and only reads.
 */
class SoTools internal constructor(private val isReady: () -> Boolean, private val open: (McpCall) -> R2Session) {
    constructor(context: Context, paths: McpPaths) : this(
        { R2Bridge.isReady(context) },
        { call -> R2Bridge.open(context, paths.get(call.client, call.string("path"), McpPaths.Use.READ)) }
    )

    private val path = McpSchema.Property("path", "string", "A native library (.so) or program. ${McpPaths.TEXT}", true)
    private val target = McpSchema.Property("target", "string", "An address as 0x1a2b, or the name of a function as so_functions gives it", true)
    private val filter = McpSchema.Property("filter", "string", "Only the ones that have this text")
    private val limit = McpSchema.Property("limit", "integer", "$LIMIT by default, $MAX_LIMIT at most")

    val tools = listOf(
        McpTool(
            "so_info", McpGroup.CODE, McpAccess.READ, "Structure of a native library", "Architecture, entry point, sections, imports and exports of an ELF file. Needs the plugin r2-decompiler.",
            McpSchema(path), summary = { it.optString("path") }
        ) { call -> ask(call) { info(it.info()) } },
        McpTool(
            "so_functions", McpGroup.CODE, McpAccess.READ, "Functions of a native library", "The functions of a native library with their address and size. The first time it can take some minutes with a big one. Needs the plugin r2-decompiler.",
            McpSchema(path, filter, limit), summary = { about(it, "filter") }
        ) { call ->
            ask(call) { session ->
                val found = session.functions(filterOf(call), limitOf(call))
                val list = fit(found.functions, ROOM) { JSONObject().put("name", it.name).put("addr", it.address).put("size", it.size) }
                McpResult.json(JSONObject().put("total", found.total).put("functions", list).put("isCut", list.length() < found.total))
            }
        },
        McpTool(
            "so_strings", McpGroup.CODE, McpAccess.READ, "Texts of a native library", "The texts of a native library with their address: so_xrefs of it says which functions use it. Needs the plugin r2-decompiler.",
            McpSchema(path, filter, limit), summary = { about(it, "filter") }
        ) { call ->
            ask(call) { session ->
                val found = session.strings(filterOf(call), limitOf(call))
                val list = fit(found.strings, ROOM) {
                    JSONObject().put("vaddr", it.address).put("paddr", it.offset).put("section", it.section).put("string", it.text.take(MAX_STRING))
                }
                McpResult.json(JSONObject().put("total", found.total).put("strings", list).put("isCut", list.length() < found.total))
            }
        },
        McpTool(
            "so_disasm", McpGroup.CODE, McpAccess.READ, "Assembly of a function", "Disassembles a function of a native library, exact. Needs the plugin r2-decompiler.",
            McpSchema(path, target, McpSchema.Property("lines", "integer", "$LINES by default, $MAX_LINES at most")), summary = { about(it, "target") }
        ) { call ->
            ask(call) { session ->
                val found = session.disasm(call.string("target"), call.int("lines", LINES).coerceIn(1, MAX_LINES))
                code(found.name, found.address, found.asm, "Ask for fewer lines, or from an address further on")
            }
        },
        McpTool(
            "so_decompile", McpGroup.CODE, McpAccess.READ, "C of a function", "Decompiles a function of a native library to C with Ghidra: easier to understand than so_disasm, but not exact. Needs the plugin r2-decompiler.",
            McpSchema(path, target), summary = { about(it, "target") }
        ) { call ->
            ask(call) { session ->
                val found = session.decompile(call.string("target"))
                code(found.name, found.address, found.c, "The rest can be read with so_disasm")
            }
        },
        McpTool(
            "so_xrefs", McpGroup.CODE, McpAccess.READ, "Who uses what in a native library", "The references to an address or function (who uses it) and from it (what it uses). Needs the plugin r2-decompiler.",
            McpSchema(path, target), summary = { about(it, "target") }
        ) { call ->
            ask(call) { session ->
                val found = session.xrefs(call.string("target"))
                val to = fit(found.to, ROOM / 2) { xref("from", it) }
                val from = fit(found.from, ROOM / 2) { xref("to", it) }
                McpResult.json(
                    JSONObject().put("addr", found.address).put("toTotal", found.to.size).put("to", to).put("fromTotal", found.from.size).put("from", from)
                        .put("isCut", to.length() < found.to.size || from.length() < found.from.size)
                )
            }
        }
    )

    private fun about(arguments: JSONObject, name: String): String = "${arguments.optString("path")} ${arguments.optString(name)}".trim()

    private fun filterOf(call: McpCall): String? = call.stringOrNull("filter")?.let { if (it.isEmpty()) null else it }

    private fun limitOf(call: McpCall): Int = call.int("limit", LIMIT).coerceIn(1, MAX_LIMIT)

    private fun ask(call: McpCall, use: (R2Session) -> McpResult): McpResult {
        if (!isReady()) throw McpToolException(MISSING)
        call.progress(0.0, null, "Analyzing")
        return try {
            open(call).use(use)
        } catch (e: R2Exception) {
            throw McpToolException(if (e.reason == R2Exception.Reason.MISSING) MISSING else e.message.orEmpty())
        }
    }

    private fun info(info: SoInfo): McpResult {
        val sections = fit(info.sections, ROOM / 4) { JSONObject().put("name", it.name).put("vaddr", it.address).put("size", it.size).put("perm", it.permissions) }
        val imports = fit(info.imports, ROOM * 3 / 8) { JSONObject().put("name", it.name).put("plt", it.plt) }
        val exports = fit(info.exports, ROOM * 3 / 8) { JSONObject().put("name", it.name).put("vaddr", it.address).put("size", it.size) }
        return McpResult.json(
            JSONObject().put("arch", info.arch).put("bits", info.bits).put("format", info.format).put("endian", info.endian).put("entry", info.entry)
                .put("sectionsTotal", info.sections.size).put("sections", sections).put("importsTotal", info.imports.size).put("imports", imports)
                .put("exportsTotal", info.exports.size).put("exports", exports)
                .put("isCut", sections.length() < info.sections.size || imports.length() < info.imports.size || exports.length() < info.exports.size)
        )
    }

    private fun xref(end: String, xref: SoXref) = JSONObject().put(end, xref.address).put("func", xref.function).put("type", xref.type)

    /** As many of [items] as fit in [room] characters. */
    private fun <T> fit(items: List<T>, room: Int, write: (T) -> JSONObject): JSONArray {
        val out = JSONArray()
        var used = 0
        for (item in items) {
            val json = write(item)
            used += json.toString().length + 1
            if (used > room) break
            out.put(json)
        }
        return out
    }

    private fun code(name: String, address: String, text: String, more: String): McpResult {
        val all = "$name $address".trim() + "\n\n" + text
        if (all.length <= McpResult.MAX_TEXT) return McpResult.text(all)
        val note = "\n[Cut: it has ${all.length} characters. $more]"
        return McpResult.text(all.take(McpResult.MAX_TEXT - note.length) + note)
    }

    companion object {
        internal const val MISSING = "The plugin 'r2-decompiler' (radare2 + Ghidra) is not installed or is turned off: ask the person to install 'r2-decompiler' from the OpenManager Plugins Store. elf_info works without it"
        /** For the lists, without what goes around them. */
        private const val ROOM = McpResult.MAX_TEXT - 2_000
        private const val LIMIT = 200
        private const val MAX_LIMIT = 2_000
        private const val LINES = 200
        private const val MAX_LINES = 2_000
        private const val MAX_STRING = 2_000
    }
}
