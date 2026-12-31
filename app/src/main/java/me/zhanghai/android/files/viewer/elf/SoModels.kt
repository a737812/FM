/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.elf

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** What r2om says of a native library. Addresses are kept as it writes them: `0x1a2b`. */
data class SoInfo(
    val file: String,
    val arch: String,
    val bits: Int,
    val format: String,
    val endian: String,
    val entry: String,
    val sections: List<SoSection>,
    val imports: List<SoImport>,
    val exports: List<SoExport>
)

data class SoSection(val name: String, val address: String, val size: Long, val permissions: String)

/** [plt] is empty when nothing calls it through the table. */
data class SoImport(val name: String, val plt: String)

data class SoExport(val name: String, val address: String, val size: Long)

data class SoFunction(val name: String, val address: String, val size: Long)

/** [total]: how many there are, also the ones that the limit left out. */
data class SoFunctions(val total: Int, val functions: List<SoFunction>) {
    /** The function that has [address] inside or, if none does, the one called [name]. */
    fun find(address: String, name: String): SoFunction? {
        val at = addressOf(address)
        val inside = if (at == null) null else functions.firstOrNull {
            val start = addressOf(it.address)
            start != null && (at == start || at > start && at - start < it.size.coerceAtLeast(0).toULong())
        }
        return inside ?: functions.firstOrNull { name.isNotEmpty() && it.name == name }
    }

    private fun addressOf(text: String): ULong? = text.removePrefix("0x").toULongOrNull(16)
}

data class SoString(val address: String, val offset: String, val section: String, val text: String)

data class SoStrings(val total: Int, val strings: List<SoString>)

data class SoDisasm(val address: String, val name: String, val asm: String)

data class SoDecompile(val address: String, val name: String, val c: String)

/** The other end of a reference, and the [function] it is in, if any. */
data class SoXref(val address: String, val function: String, val type: String)

/** [to]: who uses it. [from]: what it uses. */
data class SoXrefs(val address: String, val to: List<SoXref>, val from: List<SoXref>)

/** [message] is in English, for the MCP server: the screen has its own words for each [reason]. */
class R2Exception(val reason: Reason, message: String) : IOException(message) {
    enum class Reason {
        /** The plugin is not installed, or it is turned off. */
        MISSING,
        BAD_ARGUMENT,
        TIMEOUT,
        TOO_BIG,
        BAD_ANSWER,

        /** r2om says why. */
        FAILED
    }
}

/** Reads the JSON of r2om: the same contract as in the plugin (OpenManager-Plugins, r2-decompiler). */
object R2Parser {
    fun info(text: String): SoInfo {
        val json = read(text)
        return SoInfo(
            json.text("file"), json.text("arch"), json.optInt("bits"), json.text("format"), json.text("endian"), json.address("entry"),
            json.list("sections") { SoSection(it.text("name"), it.address("vaddr"), it.optLong("size"), it.text("perm")) },
            json.list("imports") { SoImport(it.text("name"), it.address("plt")) },
            json.list("exports") { SoExport(it.text("name"), it.address("vaddr"), it.optLong("size")) }
        )
    }

    fun functions(text: String): SoFunctions {
        val json = read(text)
        val functions = json.list("functions") { SoFunction(it.text("name"), it.address("addr"), it.optLong("size")) }
            // Without it there is nothing to open.
            .filter { it.address.isNotEmpty() }
        return SoFunctions(json.optInt("total").coerceAtLeast(functions.size), functions)
    }

    fun strings(text: String): SoStrings {
        val json = read(text)
        val strings = json.list("strings") { SoString(it.address("vaddr"), it.address("paddr"), it.text("section"), it.text("string")) }
        return SoStrings(json.optInt("total").coerceAtLeast(strings.size), strings)
    }

    fun disasm(text: String): SoDisasm = read(text).run { SoDisasm(address("addr"), text("name"), needed("asm")) }

    fun decompile(text: String): SoDecompile = read(text).run { SoDecompile(address("addr"), text("name"), needed("c")) }

    fun xrefs(text: String): SoXrefs {
        val json = read(text)
        return SoXrefs(
            json.address("addr"),
            json.list("to") { SoXref(it.address("from"), it.text("func"), it.text("type")) },
            json.list("from") { SoXref(it.address("to"), it.text("func"), it.text("type")) }
        )
    }

    private fun read(text: String): JSONObject {
        val json = try {
            JSONObject(text)
        } catch (e: JSONException) {
            throw bad("it is not JSON")
        }
        if (json.opt("ok") == true) return json
        if (json.opt("ok") != false) throw bad("it does not say whether it worked")
        throw R2Exception(R2Exception.Reason.FAILED, json.text("error").ifBlank { "r2om failed without saying why" })
    }

    private fun bad(why: String) = R2Exception(R2Exception.Reason.BAD_ANSWER, "The answer of r2om cannot be read: $why")

    /** Android's own `optString` turns a null into "null". */
    private fun JSONObject.text(name: String): String = if (isNull(name)) "" else get(name).toString()

    private fun JSONObject.needed(name: String): String = if (isNull(name)) throw bad("$name is missing") else text(name)

    private fun JSONObject.address(name: String): String = when (val value = opt(name)) {
        is Number -> "0x" + java.lang.Long.toHexString(value.toLong())
        is String -> value.takeIf { R2Bridge.isAddress(it) }.orEmpty()
        else -> ""
    }

    private fun <T> JSONObject.list(name: String, read: (JSONObject) -> T): List<T> {
        val array: JSONArray = optJSONArray(name) ?: throw bad("$name is missing")
        return (0 until array.length()).mapNotNull { i -> array.optJSONObject(i)?.let(read) }
    }
}
