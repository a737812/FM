/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class McpServerTest {
    private val stopped = CountDownLatch(1)
    private val path = McpSchema.Property("path", "string", "The file", true)
    private var ran = 0

    private fun tool(name: String, access: McpAccess, isDestructive: Boolean = false, needsRoot: Boolean = false, run: (McpCall) -> McpResult) =
        McpTool(name, McpGroup.FILES, access, name, name, McpSchema(path), isDestructive, needsRoot, { it.optString("path") }, run)

    private val tools = listOf(
        tool("read", McpAccess.READ) { McpResult.text("content of ${it.string("path")}") },
        tool("write", McpAccess.CHANGE) { throw McpToolException("It is full") },
        tool("delete", McpAccess.CHANGE, isDestructive = true) { ran++; McpResult.text("deleted") },
        tool("root", McpAccess.READ, needsRoot = true) { McpResult.text("root") },
        tool("slow", McpAccess.READ) {
            try {
                it.progress(1.0, 2.0, "half")
                Thread.sleep(if (it.string("path") == "forever") 60_000 else 3_500)
                McpResult.text("done")
            } catch (e: InterruptedException) {
                stopped.countDown()
                throw e
            }
        }
    )
    private val reader = client("reader", McpAccess.READ)
    private val writer = client("writer", McpAccess.CHANGE)
    private var says = false
    private val outcomes = ArrayList<String>()
    private val protocol = McpProtocol("1", "Help", tools, McpDoc.ALL, { _, _, _ -> says }) { client, tool, summary, outcome ->
        outcomes += "${client.name} ${tool.name} $summary $outcome"
    }
    private val server = McpServer(protocol, { listOf(reader, writer) }, InetAddress.getByName("127.0.0.1"), 0).apply { start() }

    private fun client(name: String, access: McpAccess) =
        McpClient(name, name, McpClient.hash("key-$name"), mapOf(McpGroup.FILES to access), false)

    @After
    fun close() = server.close()

    private class Answer(val status: Int, val head: String, val body: String) {
        val json get() = JSONObject(body)
        val result get() = json.getJSONObject("result")
        val code get() = json.getJSONObject("error").getInt("code")
        val text get() = result.getJSONArray("content").getJSONObject(0).getString("text")
    }

    private fun raw(request: String): Answer = Socket("127.0.0.1", server.port).use { socket ->
        socket.soTimeout = 15_000
        socket.getOutputStream().write(request.toByteArray())
        val all = String(socket.getInputStream().readBytes())
        Answer(all.substring(9, 12).toInt(), all.substringBefore("\r\n\r\n"), all.substringAfter("\r\n\r\n"))
    }

    private fun post(body: String, headers: List<String> = emptyList(), key: String? = "key-reader", host: String = "127.0.0.1:1"): Answer = raw(
        "POST /mcp HTTP/1.1\r\nHost: $host\r\nConnection: close\r\nAccept: application/json, text/event-stream\r\n" +
            (if (key != null) "Authorization: Bearer $key\r\n" else "") + headers.joinToString("") { "$it\r\n" } +
            "Content-Length: ${body.toByteArray().size}\r\n\r\n$body"
    )

    private fun modern(
        method: String, params: String = "", key: String = "key-reader", name: String? = null, version: String = "2026-07-28",
        headers: List<String> = listOfNotNull("MCP-Protocol-Version: $version", "Mcp-Method: $method", name?.let { "Mcp-Name: $it" })
    ) = post(
        """{"jsonrpc":"2.0","id":"a","method":"$method","params":{"_meta":{"io.modelcontextprotocol/protocolVersion":"$version","progressToken":7}$params}}""",
        headers, key
    )

    private fun call(name: String, path: String = "/x", key: String = "key-reader") =
        modern("tools/call", ""","name":"$name","arguments":{"path":"$path"}""", key, name)

    private fun names(answer: Answer) = answer.result.getJSONArray("tools").let { list -> (0 until list.length()).map { list.getJSONObject(it).getString("name") } }

    @Test
    fun `the revision without sessions`() {
        val discovered = modern("server/discover")
        assertEquals(200, discovered.status)
        assertEquals("a", discovered.json.getString("id"))
        assertEquals("complete", discovered.result.getString("resultType"))
        assertEquals("2026-07-28", discovered.result.getJSONArray("supportedVersions").getString(0))
        assertEquals(listOf("read", "slow"), names(modern("tools/list")))
        assertEquals("content of /x", call("read").text)
        assertEquals(404, modern("nothing").status)
        assertEquals(McpProtocol.METHOD_NOT_FOUND, modern("initialize").code)
    }

    @Test
    fun `the headers must say the same as the body`() {
        for (headers in listOf(
            listOf("Mcp-Method: tools/list"),
            listOf("MCP-Protocol-Version: 2026-07-28"),
            listOf("MCP-Protocol-Version: 2026-07-28", "Mcp-Method: tools/call"),
            listOf("MCP-Protocol-Version: 2025-11-25", "Mcp-Method: tools/list")
        )) {
            val answer = modern("tools/list", headers = headers)
            assertEquals(400, answer.status)
            assertEquals(McpProtocol.HEADER_MISMATCH, answer.code)
        }
        val params = ""","name":"read","arguments":{"path":"/x"}"""
        assertEquals(McpProtocol.HEADER_MISMATCH, modern("tools/call", params, name = "write").code)
        assertEquals("content of /x", modern("tools/call", params, name = "=?base64?cmVhZA==?=").text)
        val other = modern("tools/list", version = "1900-01-01")
        assertEquals(400, other.status)
        assertEquals(McpProtocol.UNSUPPORTED_VERSION, other.code)
    }

    @Test
    fun `the revisions that begin with initialize`() {
        val started = post("""{"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-06-18"}}""")
        assertEquals("2025-06-18", started.result.getString("protocolVersion"))
        assertFalse(started.result.has("resultType"))
        assertEquals(202, post("""{"jsonrpc":"2.0","method":"notifications/initialized"}""").status)
        assertEquals(1, post("""{"jsonrpc":"2.0","id":1,"method":"ping"}""", listOf("MCP-Protocol-Version: 2025-06-18")).json.getInt("id"))
        assertEquals("content of /y", post("""{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"read","arguments":{"path":"/y"}}}""").text)
        assertEquals(McpProtocol.PARSE_ERROR, post("{").code)
        assertEquals(McpProtocol.INVALID_REQUEST, post("[]").code)
    }

    @Test
    fun `only with a key, and only what it allows`() {
        val list = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
        assertEquals(401, post(list, key = null).status)
        assertEquals(401, post(list, key = "key-other").status)
        assertEquals(listOf("read", "write", "delete", "slow"), names(post(list, key = "key-writer")))
        assertEquals(McpProtocol.INVALID_PARAMS, call("write").code)
        assertEquals(McpProtocol.INVALID_PARAMS, call("root", key = "key-writer").code)
        assertTrue(call("write", key = "key-writer").result.getBoolean("isError"))
        assertEquals("It is full", call("write", key = "key-writer").text)
    }

    @Test
    fun `a web page cannot use it`() {
        val list = """{"jsonrpc":"2.0","id":1,"method":"tools/list"}"""
        assertEquals(403, post(list, listOf("Origin: https://example.com")).status)
        assertEquals(403, post(list, host = "evil.example.com:8080").status)
        assertEquals(200, post(list, listOf("Origin: http://localhost:6274")).status)
        assertEquals(200, post(list, host = "[::1]:80").status)
        assertEquals(405, raw("GET /mcp HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n").status)
        assertEquals(404, raw("POST / HTTP/1.1\r\nHost: localhost\r\nConnection: close\r\n\r\n").status)
    }

    @Test
    fun `what cannot be undone is asked first`() {
        assertTrue(call("delete", key = "key-writer").result.getBoolean("isError"))
        assertEquals(0, ran)
        says = true
        assertEquals("deleted", call("delete", key = "key-writer").text)
        assertEquals(1, ran)
        assertEquals(listOf("writer delete /x REFUSED", "writer delete /x DONE"), outcomes)
    }

    @Test
    fun `the documentation is read from the phone`() {
        val uris = listOf(McpDoc.GUIDE, McpDoc.SKILL)
        for (list in listOf(modern("resources/list"), post("""{"jsonrpc":"2.0","id":1,"method":"resources/list"}"""))) {
            val all = list.result.getJSONArray("resources")
            assertEquals(uris, (0 until all.length()).map { all.getJSONObject(it).getString("uri") })
        }
        assertTrue(modern("server/discover").result.getJSONObject("capabilities").has("resources"))
        assertEquals(0, modern("resources/templates/list").result.getJSONArray("resourceTemplates").length())
        for (uri in uris) {
            val param = ""","uri":"$uri""""
            val content = modern("resources/read", param, name = uri).result.getJSONArray("contents").getJSONObject(0)
            assertEquals(uri, content.getString("uri"))
            assertEquals("text/markdown", content.getString("mimeType"))
            assertTrue(content.getString("text").length > 1000)
            assertEquals(content.getString("text"), readOld(uri).result.getJSONArray("contents").getJSONObject(0).getString("text"))
            // Both header and body, as with the tools.
            assertEquals(McpProtocol.HEADER_MISMATCH, modern("resources/read", param, name = "other").code)
            assertEquals(McpProtocol.HEADER_MISMATCH, modern("resources/read", param).code)
            assertTrue(uri in McpService.INSTRUCTIONS)
        }
        for (other in listOf("openmanager://docs/other", "file:///sdcard/a.txt", "")) {
            assertEquals(McpProtocol.INVALID_PARAMS, modern("resources/read", ""","uri":"$other"""", name = other).code)
            assertEquals(McpProtocol.RESOURCE_NOT_FOUND, readOld(other).code)
        }
        assertEquals(McpProtocol.INVALID_PARAMS, post("""{"jsonrpc":"2.0","id":1,"method":"resources/read"}""").code)
        assertEquals(401, post("""{"jsonrpc":"2.0","id":1,"method":"resources/list"}""", key = null).status)
    }

    private fun readOld(uri: String) = post("""{"jsonrpc":"2.0","id":1,"method":"resources/read","params":{"uri":"$uri"}}""")

    @Test
    fun `arguments are checked`() {
        val schema = McpSchema(
            path, McpSchema.Property("count", "integer", "Count"), McpSchema.Property("mode", "string", "Mode", values = listOf("a", "b")),
            McpSchema.Property("all", "array", "All")
        )
        fun check(json: String) = schema.check(JSONObject(json))
        assertNull(check("""{"path":"x","count":3,"mode":"a","all":["x"]}"""))
        assertNull(check("""{"path":"x","count":null}"""))
        for (bad in listOf("{}", """{"path":1}""", """{"path":"x","count":1.5}""", """{"path":"x","mode":"c"}""", """{"path":"x","all":[1]}""", """{"path":"x","other":1}""")) {
            assertNotNull(bad, check(bad))
        }
    }

    @Test
    fun `a long call says that it goes on, and stops if the client leaves`() {
        val answer = call("slow")
        assertTrue(answer.head.contains("text/event-stream"))
        val events = answer.body.lines().filter { it.startsWith("data: ") }.map { JSONObject(it.substring(6)) }
        assertEquals("half", events.first().getJSONObject("params").getString("message"))
        assertEquals("a", events.last().getString("id"))

        val body = """{"jsonrpc":"2.0","id":1,"method":"tools/call","params":{"name":"slow","arguments":{"path":"forever"}}}"""
        Socket("127.0.0.1", server.port).use {
            it.getOutputStream().write(
                ("POST /mcp HTTP/1.1\r\nHost: localhost\r\nAuthorization: Bearer key-reader\r\nAccept: text/event-stream\r\n" +
                    "Content-Length: ${body.length}\r\n\r\n$body").toByteArray()
            )
            Thread.sleep(500)
        }
        assertTrue(stopped.await(25, TimeUnit.SECONDS))
    }

    @Test
    fun `requests that are not well made`() {
        val auth = "Host: localhost\r\nAuthorization: Bearer key-reader\r\nConnection: close\r\n"
        val ping = """{"jsonrpc":"2.0","id":1,"method":"ping"}"""
        val half = ping.length / 2
        val chunked = "${half.toString(16)}\r\n${ping.take(half)}\r\n${(ping.length - half).toString(16)};x=y\r\n${ping.drop(half)}\r\n0\r\n\r\n"
        assertEquals(1, raw("POST /mcp HTTP/1.1\r\n${auth}Transfer-Encoding: chunked\r\n\r\n$chunked").json.getInt("id"))
        assertEquals(400, raw("POST /mcp HTTP/1.1\r\n${auth}Transfer-Encoding: chunked\r\nContent-Length: 3\r\n\r\n$chunked").status)
        assertEquals(400, raw("POST /mcp HTTP/1.1\r\n${auth}Host: other\r\n\r\n").status)
        assertEquals(400, raw("POST /mcp HTTP/1.1\r\n${auth}Content-Length: -1\r\n\r\n").status)
        assertEquals(413, raw("POST /mcp HTTP/1.1\r\n${auth}Content-Length: 999999999\r\n\r\n").status)
        // Nobody without a key makes the phone keep 16 MB.
        assertEquals(401, raw("POST /mcp HTTP/1.1\r\nHost: localhost\r\nContent-Length: 15000000\r\n\r\n").status)
        assertEquals(431, raw("POST /mcp HTTP/1.1\r\n${auth}X: ${"x".repeat(40_000)}\r\n\r\n").status)
        assertEquals(400, raw("hello\r\n\r\n").status)
    }

    @Test
    fun `keys are not kept and are never the same`() {
        val key = McpClient.newKey()
        assertEquals(67, key.length)
        assertFalse(key == McpClient.newKey())
        assertNull(McpClient.find(listOf(reader), "Bearer "))
        assertNull(McpClient.find(listOf(reader), "Bearer ${reader.keyHash}"))
        assertEquals(reader, McpClient.find(listOf(reader), "bearer key-reader"))
    }
}
