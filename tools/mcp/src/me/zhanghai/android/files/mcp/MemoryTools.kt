/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import android.os.Environment
import android.os.Process
import me.zhanghai.android.files.appmanager.watch.AppWatch
import me.zhanghai.android.files.compat.waitForCompat
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.math.BigInteger
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** The memory of a process, seen with om-mem (native/om-mem) as root. Nothing here can change it. */
class MemoryTools(private val context: Context, private val paths: McpPaths) {
    private val pid = McpSchema.Property("pid", "integer", "The process: its number, from process_list", true)
    private val address = McpSchema.Property("address", "string", MemoryRules.ADDRESS_TEXT, true)
    private val query = McpSchema.Property("query", "string", "Only those with this text in their path")
    private val skip = McpSchema.Property("skip", "integer", "How many to leave out from the start, to go on after the ones already seen")

    /** All of them only look and need root. */
    private fun tool(name: String, title: String, description: String, schema: McpSchema, run: (McpCall) -> JSONObject) =
        McpTool(name, McpGroup.MEMORY, McpAccess.READ, title, description, schema, needsRoot = true, summary = { MemoryRules.summary(it) }) { call -> McpResult.json(run(call)) }

    val tools = listOf(
        tool(
            "memory_maps", "Map of the memory", "The regions of the memory of a process: from where to where, their permissions and the file they come from, with a summary of all.",
            McpSchema(pid, query, skip, McpSchema.Property("limit", "integer", "200 by default, at most 400"))
        ) { call -> MemoryRules.page(engine(call, "maps", QUICK, "limit" to "$MAX_REGIONS"), "regions", call, 200, 400) },
        tool(
            "memory_modules", "Libraries in memory", "The files that a process has in its memory (libraries, APKs…), each with its base: where it begins.",
            McpSchema(pid, query, skip, McpSchema.Property("limit", "integer", "100 by default, at most 250"))
        ) { call -> MemoryRules.page(engine(call, "modules", QUICK), "modules", call, 100, 250) },
        tool(
            "memory_read", "Read memory", "Bytes of the memory of a process, in hexadecimal. It gives less than what was asked where the memory ends.",
            McpSchema(pid, address, McpSchema.Property("size", "integer", "Bytes: 64 by default, at most 16384"))
        ) { call -> engine(call, "read", QUICK, "addr" to MemoryRules.address(call, "address"), "size" to MemoryRules.number(call, "size", 64, 1L..16_384)) },
        tool(
            "memory_value", "Read a value", "One number in the memory of a process. ptr is an address; i64 and u64 come as text, so that no digit is lost.",
            McpSchema(pid, address, McpSchema.Property("type", "string", "How it is kept", true, MemoryRules.TYPES))
        ) { call -> engine(call, "value", QUICK, "addr" to MemoryRules.address(call, "address"), "type" to call.string("type")) },
        tool(
            "memory_string", "Read a text", "A text in UTF-8 in the memory of a process, until its first zero.",
            McpSchema(pid, address, McpSchema.Property("max", "integer", "Bytes: 256 by default, at most 8192"))
        ) { call -> engine(call, "string", QUICK, "addr" to MemoryRules.address(call, "address"), "max" to MemoryRules.number(call, "max", 256, 1L..8192)) },
        tool(
            "memory_scan", "Search in memory",
            "Looks for bytes in the memory of a process and says where they are. By default only in the data that the app can change; for code and constants of the libraries, set files to true and writable to false. " +
                "If it finds as many as limit, there can be more.",
            McpSchema(
                pid, McpSchema.Property("pattern", "string", "Bytes in hexadecimal, with ?? for any: 48 8B ?? C0. At most ${MemoryRules.MAX_PATTERN}", true),
                McpSchema.Property("writable", "boolean", "Only where it can be written, true by default"), McpSchema.Property("files", "boolean", "Also in what comes from files, false by default"),
                McpSchema.Property("limit", "integer", "100 by default, at most 500"), McpSchema.Property("timeout", "integer", "Seconds, 60 by default and at most 600")
            )
        ) { call ->
            engine(
                call, "scan", MemoryRules.number(call, "timeout", 60, 1L..600).toLong(), "pattern" to MemoryRules.pattern(call.string("pattern")),
                "writable" to if (call.boolean("writable", true)) "1" else "0", "files" to if (call.boolean("files")) "1" else "0",
                "limit" to MemoryRules.number(call, "limit", 100, 1L..500)
            )
        },
        tool(
            "memory_chain", "Follow pointers",
            "Follows a chain of pointers: at base plus the first offset it reads a pointer, adds the next offset, and so on; the last one is only added. It returns the address where it ends, and each step.",
            McpSchema(
                pid, McpSchema.Property("base", "string", MemoryRules.ADDRESS_TEXT, true),
                McpSchema.Property("offsets", "array", "In hexadecimal, in order: 0x10, -0x8. At most ${MemoryRules.MAX_OFFSETS}", true)
            )
        ) { call -> engine(call, "chain", QUICK, "base" to MemoryRules.address(call, "base"), "offsets" to MemoryRules.offsets(call.strings("offsets"))) },
        tool(
            "memory_dump", "Save a library from memory",
            "Saves a library as it is in the memory of a process, already unpacked or decrypted, as an ELF that the tools can read. It makes a new file in the shared storage: it needs permission to change files.",
            McpSchema(
                pid, McpSchema.Property("base", "string", "Where the library begins: its base from memory_modules, or libx.so+0x0", true),
                McpSchema.Property("to", "string", "The new file, that cannot exist yet: /sdcard/Download/libx.so", true),
                McpSchema.Property("timeout", "integer", "Seconds, 120 by default and at most 600")
            )
        ) { call -> dump(call) }.apply { leavesFile = true }
    )

    private fun engine(call: McpCall, command: String, seconds: Long, vararg options: Pair<String, String>): JSONObject {
        val pid = MemoryRules.number(call, "pid", 0, 1L..MemoryRules.MAX_PID)
        val library = context.applicationInfo.nativeLibraryDir?.let { File(it, MemoryEngine.LIBRARY_NAME) }?.takeIf { it.isFile }
            ?: throw McpToolException("This version of OpenManager does not have the engine that reads the memory")
        if (!AppWatch.hasRoot()) throw McpToolException("It needs root")
        return MemoryEngine(library, Process.myUid(), context.packageName).run(call, command, pid, seconds, *options)
    }

    private fun dump(call: McpCall): JSONObject {
        if ((call.client.access[McpGroup.FILES] ?: McpAccess.NONE) < McpAccess.CHANGE) {
            throw McpToolException("This program is not allowed to change files. The person can change it in OpenManager.")
        }
        val base = MemoryRules.address(call, "base")
        val seconds = MemoryRules.number(call, "timeout", 120, 1L..600).toLong()
        val to = paths.file(call.client, MemoryRules.output(call.string("to"), Environment.getExternalStorageDirectory()).path, McpPaths.Use.WRITE)
        if (to.exists()) throw McpToolException("$to already exists: choose another name")
        if (to.parentFile?.isDirectory != true) throw McpToolException("There is no folder ${to.parent}")
        // Root only writes in a file of ours, never where the client says: what it says is written without root.
        val saved = File.createTempFile("mcp_memory_", ".so", context.cacheDir)
        try {
            val answer = engine(call, "dump", seconds, "base" to base, "out" to saved.path)
            if (saved.length() == 0L) throw McpToolException("The library could not be saved")
            publish(saved, to)
            return answer.put("out", to.path)
        } finally {
            saved.delete()
        }
    }

    private fun publish(from: File, to: File) {
        var isDone = false
        try {
            // Not over another one, even if it has just appeared.
            if (!to.createNewFile()) throw McpToolException("$to already exists: choose another name")
        } catch (e: IOException) {
            throw McpToolException("$to cannot be written: ${e.message}")
        }
        try {
            from.inputStream().use { input ->
                to.outputStream().use { output ->
                    val buffer = ByteArray(1 shl 16)
                    while (true) {
                        if (Thread.interrupted()) throw InterruptedException()
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                    }
                }
            }
            isDone = true
        } catch (e: IOException) {
            throw McpToolException("$to cannot be written: ${e.message}")
        } finally {
            if (!isDone) to.delete()
        }
    }

    companion object {
        private const val QUICK = 30L
        /** More than what Android lets a process have is not needed: what is shown is chosen here. */
        private const val MAX_REGIONS = 70_000
    }
}

/** Runs om-mem once. Not in the root shell of the app, which is only one and would wait for a long search. */
internal class MemoryEngine(private val library: File, private val ownUid: Int, private val ownPackage: String) {
    fun run(call: McpCall, command: String, pid: String, seconds: Long, vararg options: Pair<String, String>): JSONObject {
        val arguments = listOf(command, "--pid", pid) + options.flatMap { (name, value) -> listOf("--$name", value) }
        val process = ProcessBuilder("su", "-c", MemoryRules.script(library.path, pid, ownUid, ownPackage, arguments)).redirectErrorStream(true).start()
        // The number of the engine, and then what it says.
        val output = StringBuilder()
        var isTooLong = false
        val reader = thread(name = "om-mcp-memory") {
            runCatching {
                process.inputStream.bufferedReader().use { input ->
                    val buffer = CharArray(1 shl 14)
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        synchronized(output) { if (output.length + count <= MAX_OUTPUT) output.append(buffer, 0, count) else isTooLong = true }
                    }
                }
            }
        }
        var isEnded = false
        try {
            process.outputStream.close()
            val from = System.nanoTime()
            while (!isEnded) {
                val passed = (System.nanoTime() - from) / 1e9
                if (passed >= seconds) throw McpToolException("It was stopped after $seconds seconds")
                call.progress(passed, seconds.toDouble())
                isEnded = process.waitForCompat(500, TimeUnit.MILLISECONDS)
            }
        } finally {
            if (!isEnded) {
                synchronized(output) { output.lineSequence().first().trim().toIntOrNull() }?.let { kill(it) }
                process.destroy()
            }
        }
        reader.join(5000)
        val text = synchronized(output) {
            if (isTooLong) throw McpToolException("The answer is too long")
            output.toString()
        }
        return MemoryRules.answer(text)
    }

    /** It is of root, and goes on when only the one that asked for it ends. Its number may already be of another one. */
    private fun kill(engine: Int) {
        val script = "grep -q ${library.name} /proc/$engine/cmdline 2>/dev/null && kill -9 $engine"
        runCatching { ProcessBuilder("su", "-c", script).start().waitForCompat(3, TimeUnit.SECONDS) }
    }

    companion object {
        const val LIBRARY_NAME = "libommem.so"
        private const val MAX_OUTPUT = 16 shl 20
    }
}

/** What can be asked, and how it is written for the engine and for the client. Apart from Android, to be tested. */
internal object MemoryRules {
    const val MAX_PID = 4_194_304L
    const val MAX_PATTERN = 256
    const val MAX_OFFSETS = 32
    const val ADDRESS_TEXT = "In hexadecimal, 0x7f10002000, or from the start of a library: libx.so+0x1234. With its whole path instead of its name, it is surely that one"
    val TYPES = listOf("i8", "u8", "i16", "u16", "i32", "u32", "i64", "u64", "f32", "f64", "ptr")

    private val ADDRESS = Regex("0[xX][0-9a-fA-F]{1,16}")
    // The engine takes the first + or ! as the end of the name.
    private val IN_MODULE = Regex("[A-Za-z0-9._@=~/-]{1,512}[+!]0[xX][0-9a-fA-F]{1,12}")
    private val OFFSET = Regex("-?0[xX][0-9a-fA-F]{1,12}")

    fun number(call: McpCall, name: String, default: Long, range: LongRange): String {
        val value = call.long(name, default)
        if (value < range.first || value > range.last) throw McpToolException("\"$name\" must be from ${range.first} to ${range.last}")
        return value.toString()
    }

    fun address(call: McpCall, name: String): String {
        val text = call.string(name)
        if (ADDRESS.matches(text) || IN_MODULE.matches(text)) return text
        throw McpToolException(
            "\"$name\" must be 0x7f10002000 or libx.so+0x1234" + if (text.count { it == '+' } > 1) ". For a library with + in its name, add its base from memory_modules yourself" else ""
        )
    }

    fun offsets(list: List<String>): String {
        if (list.isEmpty() || list.size > MAX_OFFSETS) throw McpToolException("\"offsets\" must have from 1 to $MAX_OFFSETS")
        list.firstOrNull { !OFFSET.matches(it) }?.let { throw McpToolException("\"${it.take(40)}\" is not an offset: 0x10 or -0x8") }
        return list.joinToString(",")
    }

    /** "48 8B ?? C0" from the same with other spaces, or without them. */
    fun pattern(text: String): String {
        val bytes = ArrayList<String>()
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c.isWhitespace()) {
                i++
            } else if (c == '?') {
                bytes += "??"
                i += if (text.getOrNull(i + 1) == '?') 2 else 1
            } else {
                val next = text.getOrNull(i + 1)
                if (!isHex(c) || next == null || !isHex(next)) throw McpToolException("The pattern is wrong at \"${text.substring(i).take(8)}\": two digits for each byte, or ?? for any: 48 8B ?? C0")
                bytes += "$c$next".uppercase()
                i += 2
            }
            if (bytes.size > MAX_PATTERN) throw McpToolException("The pattern can have at most $MAX_PATTERN bytes")
        }
        if (bytes.all { it == "??" }) throw McpToolException("The pattern needs some byte that is not ??")
        return bytes.joinToString(" ")
    }

    private fun isHex(c: Char) = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'

    /** Where to save: a name of a file inside of [storage], without ways to go out of it. */
    fun output(text: String, storage: File): File {
        if (!text.startsWith("/")) throw McpToolException("The path must be absolute: $text")
        if (text.any { Character.isISOControl(it) } || text.endsWith("/") || text.split('/').any { it == ".." || it == "." }) throw McpToolException("That is not the path of a file")
        val file = File(text).canonicalFile
        if (!file.path.startsWith(storage.canonicalPath + "/")) throw McpToolException("It must be in the shared storage: /sdcard/Download/libx.so")
        return file
    }

    private fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"

    /**
     * For sh, as root: first its own number, to be able to stop it, and then the engine in its
     * place. Our own processes (the keys, the passwords of the servers, the vault) are left out
     * here, where root sees whose they are.
     */
    fun script(library: String, pid: String, ownUid: Int, ownPackage: String, arguments: List<String>): String = """
        echo $$
        u=$(grep '^Uid:' /proc/$pid/status 2>/dev/null) && n=$(tr '\0' ' ' < /proc/$pid/cmdline) || { echo '{"error":"There is no process $pid"}'; exit 1; }
        o=
        case "${'$'}u " in *[!0-9]$ownUid[!0-9]*) o=1 ;; esac
        case "${'$'}n" in *${quote(ownPackage)}*) o=1 ;; esac
        [ -z "${'$'}o" ] || { echo '{"error":"The memory of OpenManager is not available"}'; exit 1; }
        exec ${(listOf(library) + arguments).joinToString(" ") { quote(it) }}
    """.trimIndent()

    // Inside of a text of the engine its quotes are \", so only its own names are found.
    private val PLACES = Regex("\"(address|start|end|base|read_at|pointer|offset)\":(\\d+)")
    private val LONG_VALUE = Regex("\"type\":\"(i64|u64|ptr)\",\"value\":(-?\\d+)")

    /**
     * The answer of the engine, with its same names. The addresses are written as they are asked,
     * in hexadecimal; as numbers, JSON loses the last digits of the ones over 2^53, that Android has.
     */
    fun answer(output: String): JSONObject {
        val line = output.lineSequence().firstOrNull { it.startsWith("{") }
            ?: throw McpToolException("The engine did not answer: ${output.substringAfter('\n').trim().take(300)}")
        val exact = LONG_VALUE.replace(PLACES.replace(line) { "\"${it.groupValues[1]}\":\"${hex(it.groupValues[2])}\"" }) {
            val (type, value) = it.destructured
            "\"type\":\"$type\",\"value\":\"${if (type == "ptr") hex(value) else value}\""
        }
        val json = JSONObject(exact)
        if (json.has("error")) throw McpToolException(json.getString("error"))
        return json
    }

    private fun hex(decimal: String) = "0x" + BigInteger(decimal).toString(16)

    /** Of a long list, the part that is asked. */
    fun page(answer: JSONObject, name: String, call: McpCall, default: Long, max: Long): JSONObject {
        val query = call.stringOrNull("query").orEmpty()
        val skip = number(call, "skip", 0, 0L..1_000_000).toInt()
        val limit = number(call, "limit", default, 1L..max).toInt()
        val all = answer.getJSONArray(name)
        val list = JSONArray()
        var matched = 0
        for (i in 0 until all.length()) {
            val item = all.getJSONObject(i)
            if (!item.getString("path").contains(query, true)) continue
            if (matched >= skip && list.length() < limit) list.put(item)
            matched++
        }
        return answer.put("matched", matched).put("shown", list.length()).put(name, list)
    }

    fun summary(arguments: JSONObject): String =
        "PID ${arguments.optString("pid")} " + listOf("address", "base", "type", "pattern", "query", "to").map { arguments.optString(it) }.filter { it.isNotEmpty() }.joinToString(" ")
}
