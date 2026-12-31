/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * The Model Context Protocol, apart from how the messages travel. It speaks the revision without
 * sessions (2026-07-28) and the ones before it that begin with "initialize": neither needs that
 * anything is remembered between two requests.
 */
class McpProtocol(
    private val version: String,
    private val instructions: String,
    private val tools: List<McpTool>,
    /** What the client can read to know how to use all this, without going out to the Internet. */
    private val docs: List<McpDoc>,
    /** Asks the person on the phone; false if they say no or do not answer. */
    private val approve: (McpClient, McpTool, String) -> Boolean,
    private val onDone: (McpClient, McpTool, String, Outcome) -> Unit
) {
    enum class Outcome { DONE, FAILED, REFUSED }

    /** [body] is null for what has no answer. */
    class Reply(val status: Int, val body: JSONObject?)

    private class RpcException(val code: Int, message: String, val status: Int = 200, val data: JSONObject? = null) : Exception(message)

    fun handle(
        body: String,
        header: (String) -> String?,
        client: McpClient,
        onProgress: (JSONObject) -> Unit = {}
    ): Reply {
        var id: Any? = null
        return try {
            val message = try {
                JSONTokener(body).nextValue()
            } catch (e: JSONException) {
                throw RpcException(PARSE_ERROR, "It is not JSON", 400)
            } as? JSONObject ?: throw RpcException(INVALID_REQUEST, "One JSON-RPC message for each request", 400)
            id = message.opt("id").takeIf { it is String || it is Number }
            val method = message.opt("method") as? String
                ?: throw RpcException(INVALID_REQUEST, "It has no method", 400)
            if (message.optString("jsonrpc") != "2.0") throw RpcException(INVALID_REQUEST, "It is not JSON-RPC 2.0", 400)
            // A notification: nothing that is told needs to be done.
            if (id == null) return Reply(202, null)
            val params = message.optJSONObject("params") ?: JSONObject()
            val isModern = checkVersion(method, params, header)
            val result = when (method) {
                "server/discover" -> cached(discover(), "public")
                "initialize" -> if (isModern) throw unknown(method) else initialize(params)
                "ping" -> if (isModern) throw unknown(method) else JSONObject()
                "tools/list" -> cached(
                    JSONObject().put("tools", JSONArray(tools.filter { client.allows(it) }.map { it.toJson() })), "private"
                )
                "tools/call" -> call(params, client, onProgress)
                // The same for everyone: there is nothing of the phone in them.
                "resources/list" -> cached(JSONObject().put("resources", JSONArray(docs.map { it.toJson() })), "public")
                "resources/templates/list" -> cached(JSONObject().put("resourceTemplates", JSONArray()), "public")
                "resources/read" -> cached(read(params, isModern), "public")
                else -> throw unknown(method, isModern)
            }
            if (isModern) result.put("resultType", "complete").put("_meta", JSONObject().put(META_SERVER, serverInfo()))
            Reply(200, JSONObject().put("jsonrpc", "2.0").put("id", id).put("result", result))
        } catch (e: RpcException) {
            val error = JSONObject().put("code", e.code).put("message", e.message)
            e.data?.let { error.put("data", it) }
            Reply(e.status, JSONObject().put("jsonrpc", "2.0").put("id", id ?: JSONObject.NULL).put("error", error))
        }
    }

    /** Whether it speaks the revision without sessions; what does not match is refused. */
    private fun checkVersion(method: String, params: JSONObject, header: (String) -> String?): Boolean {
        val said = header("MCP-Protocol-Version")
        val meta = params.optJSONObject("_meta")?.opt(META_VERSION) as? String
        val asked = meta ?: said
        if (method == "initialize" && meta == null) return false
        // Before 2025-06-18 it was not said.
        if (asked == null) return false
        if (asked !in SUPPORTED && asked !in LEGACY) {
            throw RpcException(
                UNSUPPORTED_VERSION, "Unsupported protocol version", 400,
                JSONObject().put("supported", JSONArray(SUPPORTED)).put("requested", asked)
            )
        }
        if (asked != MODERN && said != MODERN) return false
        fun mustMatch(name: String, value: String, isEncoded: Boolean = false) {
            val given = header(name) ?: throw RpcException(HEADER_MISMATCH, "Header mismatch: $name is missing", 400)
            if ((if (isEncoded) decode(given) else given) != value) {
                throw RpcException(HEADER_MISMATCH, "Header mismatch: $name does not match the body", 400)
            }
        }
        mustMatch("MCP-Protocol-Version", meta ?: throw RpcException(HEADER_MISMATCH, "Header mismatch: the body has no protocol version", 400))
        mustMatch("Mcp-Method", method)
        if (method == "tools/call") mustMatch("Mcp-Name", params.optString("name"), true)
        if (method == "resources/read") mustMatch("Mcp-Name", params.optString("uri"), true)
        return true
    }

    @OptIn(ExperimentalEncodingApi::class)
    private fun decode(value: String): String? =
        if (!value.startsWith("=?base64?") || !value.endsWith("?=")) value else runCatching {
            String(Base64.decode(value.substring(9, value.length - 2)))
        }.getOrNull()

    private fun unknown(method: String, isModern: Boolean = true) =
        RpcException(METHOD_NOT_FOUND, "Unknown method \"$method\"", if (isModern) 404 else 200)

    private fun serverInfo() = JSONObject().put("name", "OpenManager").put("version", version)

    private fun capabilities() = JSONObject().put("tools", JSONObject()).put("resources", JSONObject())

    private fun discover() = JSONObject().put("supportedVersions", JSONArray(SUPPORTED))
        .put("capabilities", capabilities()).put("instructions", instructions)

    private fun initialize(params: JSONObject): JSONObject = JSONObject()
        .put("protocolVersion", params.optString("protocolVersion").takeIf { it in LEGACY } ?: LEGACY.first())
        .put("capabilities", capabilities()).put("serverInfo", serverInfo()).put("instructions", instructions)

    /** The tools change with the permissions, which the person can touch at any time. */
    private fun cached(result: JSONObject, scope: String) = result.put("ttlMs", 60_000).put("cacheScope", scope)

    private fun read(params: JSONObject, isModern: Boolean): JSONObject {
        val uri = params.opt("uri") as? String ?: throw RpcException(INVALID_PARAMS, "The request has no uri")
        val doc = docs.firstOrNull { it.uri == uri } ?: throw RpcException(
            if (isModern) INVALID_PARAMS else RESOURCE_NOT_FOUND, "Resource not found: resources/list has the ones there are", data = JSONObject().put("uri", uri)
        )
        return JSONObject().put("contents", JSONArray().put(doc.toContent()))
    }

    private fun call(params: JSONObject, client: McpClient, onProgress: (JSONObject) -> Unit): JSONObject {
        val name = params.opt("name") as? String ?: throw RpcException(INVALID_PARAMS, "The call has no name")
        // One that is not allowed is not told apart from one that does not exist.
        val tool = tools.firstOrNull { it.name == name && client.allows(it) }
            ?: throw RpcException(INVALID_PARAMS, "Unknown tool: $name")
        val arguments = if (params.isNull("arguments")) JSONObject() else params.optJSONObject("arguments")
            ?: throw RpcException(INVALID_PARAMS, "The arguments must be an object")
        tool.schema.check(arguments)?.let { return McpResult.error(it).toJson() }
        val summary = tool.summary(arguments)
        if (tool.isDestructive && client.asksDestructive && !approve(client, tool, summary)) {
            onDone(client, tool, summary, Outcome.REFUSED)
            return McpResult.error("The person did not allow it on the phone. Do not try it again unless they ask for it.").toJson()
        }
        val token = params.optJSONObject("_meta")?.opt("progressToken")
        val call = McpCall(client, arguments) { done, total, message ->
            if (token != null) {
                val progress = JSONObject().put("progressToken", token).put("progress", done)
                total?.let { progress.put("total", it) }
                message?.let { progress.put("message", it) }
                onProgress(JSONObject().put("jsonrpc", "2.0").put("method", "notifications/progress").put("params", progress))
            }
        }
        val result = try {
            tool.run(call)
        } catch (e: InterruptedException) {
            // The client left: nobody waits for the answer.
            onDone(client, tool, summary, Outcome.FAILED)
            throw e
        } catch (e: Exception) {
            McpResult.error(if (e is McpToolException) e.message.orEmpty() else "${e.javaClass.simpleName}: ${e.message}")
        } catch (e: OutOfMemoryError) {
            McpResult.error("It does not fit in the memory of the app: ask for a smaller part")
        } catch (e: Error) {
            // Of one tool: the rest of the app has nothing to do with it.
            McpResult.error(e.toString())
        }
        onDone(client, tool, summary, if (result.isError) Outcome.FAILED else Outcome.DONE)
        return result.toJson()
    }

    companion object {
        const val MODERN = "2026-07-28"
        private val LEGACY = listOf("2025-11-25", "2025-06-18", "2025-03-26")
        private val SUPPORTED = listOf(MODERN) + LEGACY
        private const val META_VERSION = "io.modelcontextprotocol/protocolVersion"
        private const val META_SERVER = "io.modelcontextprotocol/serverInfo"

        const val PARSE_ERROR = -32700
        const val INVALID_REQUEST = -32600
        const val METHOD_NOT_FOUND = -32601
        const val INVALID_PARAMS = -32602
        /** Before 2026-07-28, which uses [INVALID_PARAMS]. */
        const val RESOURCE_NOT_FOUND = -32002
        const val HEADER_MISMATCH = -32020
        const val UNSUPPORTED_VERSION = -32022
    }
}
