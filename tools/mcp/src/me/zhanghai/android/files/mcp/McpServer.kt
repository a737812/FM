/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Collections
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * The door of [McpProtocol]: HTTP/1.1 with one address, [PATH]. Nothing is answered without a key,
 * and a web page open in a browser of the same network cannot use it.
 */
class McpServer(
    private val protocol: McpProtocol,
    private val clients: () -> List<McpClient>,
    address: InetAddress,
    port: Int
) : Closeable {
    private val socket = ServerSocket().apply {
        reuseAddress = true
        bind(InetSocketAddress(address, port), 16)
    }
    val port: Int get() = socket.localPort

    private val open = Collections.synchronizedSet(HashSet<Socket>())
    private val connections = ThreadPoolExecutor(0, MAX_CONNECTIONS, 30, TimeUnit.SECONDS, SynchronousQueue())
    private val calls = Executors.newCachedThreadPool()

    fun start() {
        Thread({
            while (!socket.isClosed) {
                val connection = try {
                    socket.accept()
                } catch (e: IOException) {
                    if (socket.isClosed) return@Thread
                    Thread.sleep(100)
                    continue
                }
                open += connection
                try {
                    connections.execute { serve(connection) }
                } catch (e: RejectedExecutionException) {
                    discard(connection)
                }
            }
        }, "om-mcp").start()
    }

    override fun close() {
        runCatching { socket.close() }
        synchronized(open) { open.toList() }.forEach { discard(it) }
        connections.shutdownNow()
        calls.shutdownNow()
    }

    private fun discard(connection: Socket) {
        open -= connection
        runCatching { connection.close() }
    }

    private class HttpException(val status: Int, message: String) : Exception(message)

    private class Request(val method: String, val path: String, private val headers: Map<String, String>, val body: ByteArray) {
        fun header(name: String): String? = headers[name.lowercase()]
    }

    private fun serve(connection: Socket) {
        try {
            connection.tcpNoDelay = true
            connection.soTimeout = IDLE_MS
            val input = BufferedInputStream(connection.getInputStream())
            val output = connection.getOutputStream()
            while (true) {
                val request = try {
                    read(input, output) ?: break
                } catch (e: HttpException) {
                    write(output, e.status, null, false)
                    break
                }
                val keeps = !request.header("Connection").equals("close", true)
                if (!answer(request, output, keeps) || !keeps) break
            }
        } catch (e: SocketTimeoutException) {
            // Nobody asked for anything more.
        } catch (e: IOException) {
            // It left.
        } catch (e: InterruptedException) {
            // The server is being closed.
        } catch (e: OutOfMemoryError) {
            // Too many at once: this one is let go.
        } finally {
            discard(connection)
        }
    }

    /** Returns whether the connection can go on being used. */
    private fun answer(request: Request, output: OutputStream, keeps: Boolean): Boolean {
        val refusal = when {
            // A name could be made to point here by a web page: only the address itself.
            !isAddress(request.header("Host")) || request.header("Origin")?.let { isLocalOrigin(it) } == false -> 403
            request.path.substringBefore('?') != PATH -> 404
            request.method != "POST" -> 405
            else -> null
        }
        if (refusal != null) {
            write(output, refusal, null, keeps, if (refusal == 405) "Allow: POST\r\n" else "")
            return true
        }
        val client = McpClient.find(clients(), request.header("Authorization"))
        if (client == null) {
            write(output, 401, null, keeps, "WWW-Authenticate: Bearer\r\n")
            return true
        }
        val stream = EventStream(output)
        val future = calls.submit<McpProtocol.Reply> {
            protocol.handle(String(request.body, Charsets.UTF_8), request::header, client) { stream.offer(it) }
        }
        try {
            val canStream = request.header("Accept").orEmpty().contains("text/event-stream")
            var wait = if (canStream) FIRST_WAIT_MS else Long.MAX_VALUE
            while (true) {
                val reply = try {
                    future.get(wait, TimeUnit.MILLISECONDS)
                } catch (e: TimeoutException) {
                    // It takes long: the client is told that it goes on, and if it left, it stops.
                    stream.begin()
                    wait = KEEP_ALIVE_MS
                    continue
                } catch (e: ExecutionException) {
                    write(output, 500, null, false)
                    return false
                }
                if (stream.hasBegun) {
                    reply.body?.let { stream.send(it) }
                    return false
                }
                write(output, reply.status, reply.body, keeps)
                return true
            }
        } finally {
            future.cancel(true)
        }
    }

    /** A long answer: signs of life and progress, and the answer itself at the end. */
    private class EventStream(private val output: OutputStream) {
        var hasBegun = false
            private set
        private var waiting: JSONObject? = null

        @Synchronized
        fun begin() {
            if (!hasBegun) {
                hasBegun = true
                output.write(
                    ("HTTP/1.1 200 OK\r\nContent-Type: text/event-stream\r\nCache-Control: no-cache\r\n" +
                        "X-Accel-Buffering: no\r\nConnection: close\r\n\r\n").toByteArray()
                )
            }
            val progress = waiting
            waiting = null
            if (progress != null) send(progress) else {
                output.write(":\r\n".toByteArray())
                output.flush()
            }
        }

        /** Only the last one matters, sent with the next sign of life. */
        @Synchronized
        fun offer(progress: JSONObject) {
            waiting = progress
        }

        @Synchronized
        fun send(message: JSONObject) {
            output.write("event: message\r\ndata: $message\r\n\r\n".toByteArray())
            output.flush()
        }
    }

    private fun write(output: OutputStream, status: Int, body: JSONObject?, keeps: Boolean, headers: String = "") {
        val bytes = body?.toString()?.toByteArray() ?: ByteArray(0)
        val head = "HTTP/1.1 $status ${REASONS[status] ?: "Error"}\r\n" +
            (if (body != null) "Content-Type: application/json\r\n" else "") + headers +
            "Content-Length: ${bytes.size}\r\nConnection: ${if (keeps) "keep-alive" else "close"}\r\n\r\n"
        output.write(head.toByteArray() + bytes)
        output.flush()
    }

    /** Null when the client closed the connection between two requests. */
    private fun read(input: InputStream, output: OutputStream): Request? {
        var left = MAX_HEAD
        fun line(): String? {
            val line = StringBuilder()
            while (true) {
                val c = input.read()
                if (c < 0) return if (line.isEmpty()) null else throw HttpException(400, "Cut")
                if (--left < 0) throw HttpException(431, "Too many headers")
                if (c == '\n'.code) return line.removeSuffix("\r").toString()
                line.append(c.toChar())
            }
        }
        val first = (line() ?: return null).split(' ')
        if (first.size != 3 || !first[2].startsWith("HTTP/1.")) throw HttpException(400, "Not HTTP/1.1")
        val headers = HashMap<String, String>()
        while (true) {
            val line = line() ?: throw HttpException(400, "Cut")
            if (line.isEmpty()) break
            val colon = line.indexOf(':')
            if (colon <= 0) throw HttpException(400, "Not a header")
            val name = line.substring(0, colon).lowercase()
            // Two of the same say different things to different programs.
            if (headers.put(name, line.substring(colon + 1).trim()) != null && name in SINGLE) throw HttpException(400, "Repeated header")
        }
        if (headers["expect"].equals("100-continue", true)) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            output.flush()
        }
        // Who has no key does not make the phone keep much.
        val isKnown = McpClient.find(clients(), headers["authorization"]) != null
        val max = if (isKnown) MAX_BODY else MAX_UNKNOWN
        val status = if (isKnown) 413 else 401
        val body = if (headers["transfer-encoding"] != null) {
            if (!headers["transfer-encoding"].equals("chunked", true) || "content-length" in headers) throw HttpException(400, "Length")
            val all = java.io.ByteArrayOutputStream()
            while (true) {
                left = MAX_HEAD
                val size = line()?.substringBefore(';')?.trim()?.toIntOrNull(16)?.takeIf { it >= 0 } ?: throw HttpException(400, "Chunk")
                if (size > max - all.size()) throw HttpException(status, "Too big")
                if (size == 0) {
                    while (!line().isNullOrEmpty()) Unit
                    break
                }
                all.write(exactly(input, size))
                line()
            }
            all.toByteArray()
        } else {
            val size = headers["content-length"]?.let { it.toLongOrNull()?.takeIf { n -> n >= 0 } ?: throw HttpException(400, "Length") } ?: 0
            if (size > max) throw HttpException(status, "Too big")
            exactly(input, size.toInt())
        }
        return Request(first[0], first[1], headers, body)
    }

    /** Grows as it comes: who only says a big size does not take the memory. */
    private fun exactly(input: InputStream, size: Int): ByteArray {
        var bytes = ByteArray(minOf(size, 1 shl 16))
        var count = 0
        while (count < size) {
            if (count == bytes.size) bytes = bytes.copyOf(minOf(size.toLong(), bytes.size * 2L).toInt())
            val n = input.read(bytes, count, bytes.size - count)
            if (n < 0) throw HttpException(400, "Cut")
            count += n
        }
        return bytes
    }

    companion object {
        const val PATH = "/mcp"
        private const val MAX_CONNECTIONS = 16
        private const val MAX_HEAD = 32 * 1024
        private const val MAX_BODY = 16 * 1024 * 1024
        private const val MAX_UNKNOWN = 64 * 1024
        private const val IDLE_MS = 60_000
        private const val FIRST_WAIT_MS = 3_000L
        private const val KEEP_ALIVE_MS = 5_000L
        private val SINGLE = setOf("host", "origin", "authorization", "content-length", "transfer-encoding", "mcp-method", "mcp-name", "mcp-protocol-version")
        private val REASONS = mapOf(
            200 to "OK", 202 to "Accepted", 400 to "Bad Request", 401 to "Unauthorized", 403 to "Forbidden", 404 to "Not Found",
            405 to "Method Not Allowed", 413 to "Content Too Large", 431 to "Request Header Fields Too Large", 500 to "Internal Server Error"
        )

        private fun host(value: String): String =
            if (value.startsWith("[")) value.substringBefore(']') + "]" else value.substringBefore(':')

        internal fun isAddress(host: String?): Boolean {
            val name = host(host ?: return false).lowercase()
            return name == "localhost" || name.startsWith("[") && name.endsWith("]") ||
                name.split('.').let { parts -> parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 } }
        }

        internal fun isLocalOrigin(origin: String): Boolean =
            origin.substringAfter("://", "").let { host(it).lowercase() } in setOf("localhost", "127.0.0.1", "[::1]")
    }
}
