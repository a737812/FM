/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONArray
import org.json.JSONObject
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** What a program connected to the phone can be allowed to use, each on its own. */
enum class McpGroup { FILES, APPS, CODE, DATA, TERMINAL, SYSTEM, NETWORK, KERNEL, MEMORY }

enum class McpAccess { NONE, READ, CHANGE }

/** Something wrong with what was asked, in words for the one that asked: it can try again. */
class McpToolException(message: String) : Exception(message)

class McpResult private constructor(private val content: JSONArray, private val structured: JSONObject?, val isError: Boolean) {
    fun toJson(): JSONObject = JSONObject().put("content", content).apply {
        structured?.let { put("structuredContent", it) }
        if (isError) put("isError", true)
    }

    companion object {
        /** What fits in the memory of the one that reads it. */
        const val MAX_TEXT = 60_000

        private fun textBlock(text: String) = JSONObject().put("type", "text").put("text", text)

        fun text(text: String) = McpResult(JSONArray().put(textBlock(text)), null, false)

        /** Also as text, for the clients that only read that. */
        fun json(value: JSONObject) = McpResult(JSONArray().put(textBlock(value.toString())), value, false)

        @OptIn(ExperimentalEncodingApi::class)
        fun image(bytes: ByteArray, mimeType: String) = McpResult(
            JSONArray().put(
                JSONObject().put("type", "image").put("data", Base64.encode(bytes)).put("mimeType", mimeType)
            ), null, false
        )

        fun error(text: String) = McpResult(JSONArray().put(textBlock(text)), null, true)
    }
}

/** One call: its arguments, already checked against the schema, and how to say how far it is. */
class McpCall(val client: McpClient, val arguments: JSONObject, private val onProgress: (Double, Double?, String?) -> Unit) {
    fun string(name: String): String = arguments.getString(name)
    fun stringOrNull(name: String): String? = if (arguments.isNull(name)) null else arguments.getString(name)
    fun int(name: String, default: Int): Int = if (arguments.isNull(name)) default else arguments.getInt(name)
    fun long(name: String, default: Long): Long = if (arguments.isNull(name)) default else arguments.getLong(name)
    fun boolean(name: String, default: Boolean = false): Boolean = if (arguments.isNull(name)) default else arguments.getBoolean(name)

    fun strings(name: String): List<String> =
        arguments.optJSONArray(name)?.let { list -> (0 until list.length()).map { list.getString(it) } }.orEmpty()

    /** Of a [McpSchema.LIST]: each one apart, however they were given. */
    fun list(name: String): List<String> {
        val value = if (arguments.isNull(name)) return emptyList() else arguments.get(name)
        val all = if (value is JSONArray) (0 until value.length()).map { value.get(it).toString() } else listOf(value.toString())
        return all.flatMap { it.split(',') }.map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun progress(done: Double, total: Double? = null, message: String? = null) = onProgress(done, total, message)
}

/**
 * Something OpenManager can do for the one connected. [access] is what it needs of its [group];
 * an [isDestructive] one is asked on the phone each time, unless the person said otherwise.
 */
class McpTool(
    val name: String,
    val group: McpGroup,
    val access: McpAccess,
    val title: String,
    val description: String,
    val schema: McpSchema,
    val isDestructive: Boolean = false,
    /** Of no use without root or Shizuku. */
    val needsRoot: Boolean = false,
    /** What it is about to do, to ask the person and for the list of what was done. */
    val summary: (JSONObject) -> String = { "" },
    val run: (McpCall) -> McpResult
) {
    /** Of one that only looks, but keeps what it saw in a new file: the client is told. */
    var leavesFile = false

    fun toJson(): JSONObject = JSONObject()
        .put("name", name)
        .put("title", title)
        .put("description", description)
        .put("inputSchema", schema.toJson())
        .put(
            "annotations",
            JSONObject().put("title", title).put("readOnlyHint", access == McpAccess.READ && !leavesFile)
                .put("destructiveHint", isDestructive).put("openWorldHint", group == McpGroup.NETWORK)
        )
}

/** The arguments of a tool: only what is needed of JSON Schema, and checked with the same data. */
class McpSchema(vararg val properties: Property) {
    class Property(
        val name: String,
        val type: String,
        val description: String,
        val isRequired: Boolean = false,
        val values: List<String>? = null
    )

    fun toJson(): JSONObject {
        val all = JSONObject()
        for (p in properties) {
            // Told as the plainest thing, which all the clients understand.
            val isList = p.type == "array" || p.type == LIST
            all.put(p.name, JSONObject().put("type", if (isList) "array" else p.type).put("description", p.description).apply {
                p.values?.let { put("enum", JSONArray(it)) }
                if (isList) put("items", JSONObject().put("type", "string"))
            })
        }
        return JSONObject().put("type", "object").put("properties", all)
            .put("required", JSONArray(properties.filter { it.isRequired }.map { it.name }))
            .put("additionalProperties", false)
    }

    /** What is wrong with [arguments], or null. */
    fun check(arguments: JSONObject): String? {
        for (name in arguments.keys()) {
            if (properties.none { it.name == name }) {
                return "Unknown argument \"$name\". It takes: ${properties.joinToString(", ") { it.name }}"
            }
        }
        for (p in properties) {
            if (arguments.isNull(p.name)) {
                if (p.isRequired) return "Missing argument \"${p.name}\": ${p.description}"
                continue
            }
            val value = arguments.get(p.name)
            val isGood = when (p.type) {
                "string" -> value is String
                "boolean" -> value is Boolean
                "integer" -> value is Int || value is Long || value is Number && value.toDouble() % 1.0 == 0.0
                "number" -> value is Number
                "array" -> value is JSONArray && (0 until value.length()).all { value.get(it) is String }
                LIST -> if (value is JSONArray) (0 until value.length()).all { isPlain(value.get(it)) } else isPlain(value)
                else -> value is JSONObject
            }
            if (!isGood) return "\"${p.name}\" must be ${if (p.type == "array" || p.type == LIST) "a list of strings" else "of type ${p.type}"}"
            if (p.values != null && value !in p.values) return "\"${p.name}\" must be one of: ${p.values.joinToString(", ")}"
        }
        return null
    }

    private fun isPlain(value: Any) = value is String || value is Number

    companion object {
        /** A list that is also taken as one text with commas or as one number: see [McpCall.list]. */
        const val LIST = "list"
    }
}
