/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.memory

import android.content.Context
import com.topjohnwu.superuser.Shell
import me.zhanghai.android.files.appmanager.watch.AppWatch
import me.zhanghai.android.files.util.escapeShellArg
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/**
 * Looks at the memory of a running app with om-mem (native/om-mem), as root. It only reads: neither
 * the engine nor this has a way to change anything. Every call is blocking and either answers or
 * throws a [MemoryException] that says what went wrong.
 */
object AppMemory {
    private const val LIBRARY_NAME = "libommem.so"
    const val MAX_REGIONS = 20_000
    const val MAX_READ = 64 * 1024
    const val MAX_TEXT = 4096
    const val MAX_PATTERN = 256
    const val MAX_HITS = 1000
    const val MAX_OFFSETS = 16
    const val MAX_DUMP = 512L * 1024 * 1024
    private const val MAX_OFFSET = 1L shl 40
    private const val MAX_ANSWER = 32 * 1024 * 1024
    private const val SPARE_SPACE = 16L * 1024 * 1024
    // The most a kernel of 64 bits can be told to use.
    private const val MAX_PID = 4_194_304

    enum class Problem {
        NEEDS_ROOT, NOT_RUNNING, BAD_ADDRESS, NO_MODULE, UNREADABLE, BAD_PATTERN, BAD_VALUE, BAD_TEXT,
        BAD_SIZE, BAD_OFFSETS, NARROW, NOT_LIBRARY, TOO_BIG, NO_SPACE, ENGINE
    }

    class MemoryException(val problem: Problem, val detail: String = "") : Exception("$problem $detail")

    class Process(val pid: Int, val uid: Int, val name: String)

    class Region(val start: ULong, val end: ULong, val perms: String, val offset: ULong, val path: String) {
        val size: ULong get() = end - start
    }

    /** [size]: what is mapped of it, less than from [base] to [end] if there are holes between its parts. */
    class Module(
        val name: String, val path: String, val base: ULong, val end: ULong, val isExecutable: Boolean,
        val size: ULong = end - base
    )

    class Maps(val count: Int, val total: ULong, val writable: ULong, val regions: List<Region>) {
        /** Every process of 64 bits has something above the first 4 GB: its stack, at least. */
        val is64Bit: Boolean get() = regions.any { it.end > UInt.MAX_VALUE.toULong() }

        fun regionAt(address: ULong): Region? = regions.firstOrNull { address >= it.start && address < it.end }
    }

    class Bytes(val address: ULong, val bytes: ByteArray)

    class Value(val address: ULong, val text: String, val bytes: ByteArray)

    class Text(val address: ULong, val length: Int, val text: String)

    class Hit(val address: ULong, val module: String?, val offset: ULong)

    class Step(val readAt: ULong, val pointer: ULong?)

    /** [address] is null if a link of the chain was broken: the last of [steps]. */
    class Chain(val address: ULong?, val steps: List<Step>)

    class Dump(val base: ULong, val module: String, val size: Long)

    enum class Type(val id: String, val size: Int) {
        I8("i8", 1), U8("u8", 1), I16("i16", 2), U16("u16", 2), I32("i32", 4), U32("u32", 4),
        I64("i64", 8), U64("u64", 8), F32("f32", 4), F64("f64", 8), POINTER("ptr", 8)
    }

    enum class Search { BYTES, UTF8, UTF16, I16, I32, I64, F32, F64 }

    // region Asking the engine

    private fun library(context: Context): File? =
        context.applicationInfo.nativeLibraryDir?.let { File(it, LIBRARY_NAME) }?.takeIf { it.isFile }

    fun isSupported(context: Context): Boolean = library(context) != null

    /** The processes of an app, the main one first. [isShared]: other apps have the same user. */
    fun processes(packageName: String, uid: Int, isShared: Boolean): List<Process> {
        // Never root's: they are not of an app.
        if (uid <= 0) fail(Problem.NOT_RUNNING)
        if (!AppWatch.hasRoot()) fail(Problem.NEEDS_ROOT)
        return parseProcesses(Shell.cmd(processesCommand(uid)).exec().out, packageName, uid, isShared)
    }

    fun maps(context: Context, process: Process): Maps =
        parseMaps(ask(context, process, "maps", "--limit", "$MAX_REGIONS"))

    fun modules(context: Context, process: Process): List<Module> = parseModules(ask(context, process, "modules"))

    fun read(context: Context, process: Process, address: ULong, size: Int): Bytes {
        if (size !in 1..MAX_READ) fail(Problem.BAD_SIZE)
        return parseBytes(ask(context, process, "read", "--addr", hex(address), "--size", "$size"))
    }

    fun value(context: Context, process: Process, address: ULong, type: Type): Value =
        parseValue(ask(context, process, "value", "--addr", hex(address), "--type", type.id))

    fun string(context: Context, process: Process, address: ULong): Text =
        parseText(ask(context, process, "string", "--addr", hex(address), "--max", "$MAX_TEXT"))

    /** [isEverywhere]: also what is only read and the files, not just the data the app keeps. */
    fun scan(context: Context, process: Process, kind: Search, text: String, isEverywhere: Boolean): List<Hit> {
        val pattern = pattern(kind, text)
        return parseHits(
            ask(
                context, process, "scan", "--pattern", pattern, "--writable", if (isEverywhere) "0" else "1",
                "--files", if (isEverywhere) "1" else "0", "--limit", "$MAX_HITS"
            )
        )
    }

    fun chain(context: Context, process: Process, base: ULong, offsets: List<Long>): Chain {
        if (offsets.isEmpty() || offsets.size > MAX_OFFSETS) fail(Problem.BAD_OFFSETS)
        // The engine follows pointers of 8 bytes.
        if (!maps(context, process).is64Bit) fail(Problem.NARROW)
        return parseChain(
            ask(context, process, "chain", "--base", hex(base), "--offsets", offsets.joinToString(",") { signedHex(it) })
        )
    }

    /** What the person wrote as an address, against what the process has loaded right now. */
    fun address(context: Context, process: Process, text: String): ULong =
        parseNumber(text) ?: resolveAddress(text, modules(context, process))

    /**
     * Copies the library that begins at [base] to [file], a private file of ours: root never writes
     * where the person chose, that is done later with the app's own permissions.
     */
    fun dump(context: Context, process: Process, base: ULong, file: File): Dump {
        val library = libraries(maps(context, process).regions).firstOrNull { it.base == base }
            ?: fail(Problem.NOT_LIBRARY)
        if (library.size > MAX_DUMP.toULong()) fail(Problem.TOO_BIG)
        file.delete()
        // Made by us first, so it is ours and not root's.
        file.createNewFile()
        if (file.usableSpace < library.size.toLong() + SPARE_SPACE) {
            file.delete()
            fail(Problem.NO_SPACE)
        }
        var isDone = false
        try {
            val dump = parseDump(ask(context, process, "dump", "--base", hex(base), "--out", file.path))
            // The size comes from the headers in the memory of the app, which may say anything.
            if (dump.size > MAX_DUMP) fail(Problem.TOO_BIG)
            if (dump.size <= 0 || file.length() != dump.size) fail(Problem.ENGINE, "${file.length()} / ${dump.size}")
            isDone = true
            return dump
        } finally {
            if (!isDone) file.delete()
        }
    }

    fun dumpFile(context: Context): File = File(context.noBackupFilesDir, "om_app_memory.bin")

    private fun ask(context: Context, process: Process, vararg args: String): JSONObject {
        val library = library(context) ?: fail(Problem.ENGINE)
        if (!AppWatch.hasRoot()) fail(Problem.NEEDS_ROOT)
        val result = Shell.cmd(command(library.path, process.uid, process.pid, args.asList())).exec()
        return parseAnswer(result.out, result.err)
    }

    // endregion

    // region Commands

    private fun userLine(uid: Int) = "^Uid:[[:space:]]*$uid[[:space:]]".escapeShellArg()

    /** One line for each: its number, a space and its command line, with the zeros it has. */
    internal fun processesCommand(uid: Int): String {
        require(uid > 0)
        return "for f in \$(grep -l ${userLine(uid)} /proc/[0-9]*/status 2>/dev/null); do " +
            "p=\${f%/status}; echo \"\${p#/proc/} \$(cat \"\$p/cmdline\" 2>/dev/null | tr '\\000' ' ')\"; done"
    }

    /** [args]: the command of the engine and its options. Nothing in them reaches the shell as code. */
    internal fun command(library: String, uid: Int, pid: Int, args: List<String>): String {
        if (pid !in 2..MAX_PID || uid <= 0) fail(Problem.NOT_RUNNING)
        val words = listOf(library, args.first(), "--pid", "$pid") + args.drop(1)
        // Another program, of another app, may have its number by now.
        return "if grep -q ${userLine(uid)} /proc/$pid/status 2>/dev/null; then " +
            "${words.joinToString(" ") { it.escapeShellArg() }}; else echo '{\"gone\":true}'; fi"
    }

    // endregion

    // region What the person writes

    /** Like the engine: hexadecimal with 0x or with letters, otherwise decimal. */
    internal fun parseNumber(text: String): ULong? {
        val number = text.trim()
        val digits = number.removePrefix("0x").removePrefix("0X")
        if (digits.isEmpty() || !digits.all { it.isHexDigit() }) return null
        val isHex = digits.length != number.length || !digits.all { it in '0'..'9' }
        return digits.toULongOrNull(if (isHex) 16 else 10)
    }

    /** A number, the name of something loaded, or that name with +offset or !offset. */
    internal fun resolveAddress(text: String, modules: List<Module>): ULong {
        parseNumber(text)?.let { return it }
        val spec = text.trim()
        if (spec.isEmpty()) fail(Problem.BAD_ADDRESS)
        // First as it is: there are names with a plus, like libc++_shared.so.
        modules.firstOrNull { it.name == spec || it.path == spec }?.let { return it.base }
        val at = spec.lastIndexOf('!').takeIf { it > 0 } ?: spec.lastIndexOf('+')
        if (at <= 0) {
            if (spec.contains(".")) fail(Problem.NO_MODULE, spec)
            fail(Problem.BAD_ADDRESS)
        }
        val name = spec.substring(0, at).trim()
        val offset = parseNumber(spec.substring(at + 1))?.takeIf { it <= MAX_OFFSET.toULong() } ?: fail(Problem.BAD_ADDRESS)
        val module = modules.firstOrNull { it.name == name || it.path == name } ?: fail(Problem.NO_MODULE, name)
        return module.base + offset
    }

    internal fun parseSize(text: String): Int =
        parseNumber(text)?.takeIf { it in 1UL..MAX_READ.toULong() }?.toInt() ?: fail(Problem.BAD_SIZE)

    internal fun parseOffsets(text: String): List<Long> {
        val offsets = text.split(',').map { part ->
            val offset = part.trim()
            val size = parseNumber(offset.removePrefix("-"))?.takeIf { it <= MAX_OFFSET.toULong() }?.toLong()
                ?: fail(Problem.BAD_OFFSETS)
            if (offset.startsWith("-")) -size else size
        }
        if (offsets.size > MAX_OFFSETS) fail(Problem.BAD_OFFSETS)
        return offsets
    }

    /** What to look for, as the bytes it has in memory: "48 8b ?? c0". */
    internal fun pattern(kind: Search, text: String): String = when (kind) {
        Search.BYTES -> parsePattern(text)
        Search.UTF8 -> textPattern(text, Charsets.UTF_8)
        Search.UTF16 -> textPattern(text, Charsets.UTF_16LE)
        Search.I16 -> littleEndian(parseInteger(text, 16), 2)
        Search.I32 -> littleEndian(parseInteger(text, 32), 4)
        Search.I64 -> littleEndian(parseInteger(text, 64), 8)
        Search.F32 -> {
            val value = text.trim().replace(',', '.').toFloatOrNull()?.takeIf { it.isFinite() } ?: fail(Problem.BAD_VALUE)
            littleEndian(value.toRawBits().toLong(), 4)
        }
        Search.F64 -> {
            val value = text.trim().replace(',', '.').toDoubleOrNull()?.takeIf { it.isFinite() } ?: fail(Problem.BAD_VALUE)
            littleEndian(value.toRawBits(), 8)
        }
    }

    private fun parsePattern(text: String): String {
        val compact = text.filterNot { it.isWhitespace() }
        val bytes = mutableListOf<String>()
        var i = 0
        while (i < compact.length) {
            if (bytes.size == MAX_PATTERN) fail(Problem.BAD_PATTERN)
            val next = compact.getOrNull(i + 1)
            if (compact[i] == '?') {
                bytes += "??"
                i += if (next == '?') 2 else 1
            } else {
                if (!compact[i].isHexDigit() || next == null || !next.isHexDigit()) fail(Problem.BAD_PATTERN)
                bytes += compact.substring(i, i + 2).lowercase()
                i += 2
            }
        }
        // Only wildcards would be found everywhere.
        if (bytes.all { it == "??" }) fail(Problem.BAD_PATTERN)
        return bytes.joinToString(" ")
    }

    private fun textPattern(text: String, charset: java.nio.charset.Charset): String {
        val bytes = text.toByteArray(charset)
        if (bytes.isEmpty() || bytes.size > MAX_PATTERN) fail(Problem.BAD_TEXT)
        return hexOf(bytes)
    }

    /** With sign or without it: from -2^(bits-1) to 2^bits-1. */
    private fun parseInteger(text: String, bits: Int): Long {
        val number = text.trim()
        val isNegative = number.startsWith("-")
        val digits = number.removePrefix("-")
        // Here letters without 0x are a mistake, not a hexadecimal number.
        val isHex = digits.startsWith("0x") || digits.startsWith("0X")
        if (!isHex && !digits.all { it in '0'..'9' }) fail(Problem.BAD_VALUE)
        val size = parseNumber(digits) ?: fail(Problem.BAD_VALUE)
        val limit = if (isNegative) 1UL shl (bits - 1) else ULong.MAX_VALUE shr (64 - bits)
        if (size > limit) fail(Problem.BAD_VALUE)
        return if (isNegative) -size.toLong() else size.toLong()
    }

    private fun littleEndian(value: Long, size: Int): String =
        hexOf(ByteArray(size) { (value ushr (8 * it)).toByte() })

    private fun Char.isHexDigit() = this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    // endregion

    // region What the engine answers

    internal fun parseProcesses(lines: List<String>, packageName: String, uid: Int, isShared: Boolean): List<Process> =
        lines.mapNotNull { line ->
            val pid = line.substringBefore(' ').toIntOrNull()?.takeIf { it in 2..MAX_PID } ?: return@mapNotNull null
            val name = line.substringAfter(' ', "").trim().substringBefore(' ')
            // One that has ended and nobody has collected has no name.
            if (name.isEmpty()) return@mapNotNull null
            Process(pid, uid, name)
        }
            .filter { !isShared || it.name == packageName || it.name.startsWith("$packageName:") }
            .sortedWith(
                compareBy<Process>({ if (it.name == packageName) 0 else if (it.name.startsWith("$packageName:")) 1 else 2 }, { it.pid })
            )

    internal fun parseAnswer(out: List<String>, err: List<String>): JSONObject {
        val line = out.firstOrNull { it.startsWith("{") }
        if (line == null || line.length > MAX_ANSWER) {
            fail(Problem.ENGINE, (if (line == null) out + err else err).joinToString("\n").take(500))
        }
        val answer = try {
            JSONObject(exactNumbers(line))
        } catch (e: JSONException) {
            fail(Problem.ENGINE, e.message.orEmpty().take(500))
        }
        if (answer.optBoolean("gone")) fail(Problem.NOT_RUNNING)
        if (answer.has("error")) {
            val error = answer.optString("error")
            fail(
                when {
                    error.startsWith("nothing could be read") || error.startsWith("the value could not be read") ->
                        Problem.UNREADABLE
                    error.startsWith("there is no ELF") -> Problem.NOT_LIBRARY
                    else -> Problem.ENGINE
                }, error.take(500)
            )
        }
        return answer
    }

    /**
     * The same JSON with its numbers as texts. An address may need the 64 bits (Android marks the
     * pointers of the heap in the highest ones), and org.json would round it to a Double.
     */
    internal fun exactNumbers(json: String): String {
        val out = StringBuilder(json.length + json.length / 4)
        var isInText = false
        var i = 0
        while (i < json.length) {
            val c = json[i]
            if (!isInText && (c == '-' || c in '0'..'9')) {
                val start = i
                while (i < json.length && (json[i] in '0'..'9' || json[i] in "+-.eE")) i++
                out.append('"').append(json, start, i).append('"')
                continue
            }
            out.append(c)
            if (c == '"') isInText = !isInText
            if (isInText && c == '\\' && i + 1 < json.length) out.append(json[++i])
            i++
        }
        return out.toString()
    }

    internal fun parseMaps(answer: JSONObject): Maps = checked {
        val summary = answer.getJSONObject("summary")
        Maps(
            summary.number("regions").toInt(), summary.number("total"), summary.number("writable"),
            answer.getJSONArray("regions").objects(MAX_REGIONS).map {
                val start = it.number("start")
                val end = it.number("end")
                if (end <= start) throw JSONException("region $start-$end")
                Region(start, end, it.getString("perms"), it.number("offset"), it.getString("path"))
            }
        )
    }

    internal fun parseModules(answer: JSONObject): List<Module> = checked {
        answer.getJSONArray("modules").objects(MAX_REGIONS).map {
            val base = it.number("base")
            val end = it.number("end")
            if (end <= base) throw JSONException("module $base-$end")
            Module(it.getString("name"), it.getString("path"), base, end, it.getBoolean("executable"), it.number("size"))
        }
    }

    internal fun parseBytes(answer: JSONObject): Bytes = checked {
        Bytes(answer.number("address"), bytesOf(answer.getString("hex"), MAX_READ))
    }

    internal fun parseValue(answer: JSONObject): Value = checked {
        Value(answer.number("address"), answer.getString("value"), bytesOf(answer.getString("hex"), 8))
    }

    internal fun parseText(answer: JSONObject): Text = checked {
        Text(answer.number("address"), answer.number("length").toInt(), answer.getString("text").take(MAX_TEXT))
    }

    internal fun parseHits(answer: JSONObject): List<Hit> = checked {
        answer.getJSONArray("hits").objects(MAX_HITS).map {
            val module = if (it.has("module")) it.getString("module") else null
            Hit(it.number("address"), module, if (module != null) it.number("offset") else 0UL)
        }
    }

    internal fun parseChain(answer: JSONObject): Chain = checked {
        Chain(
            if (answer.getBoolean("resolved")) answer.number("address") else null,
            answer.getJSONArray("steps").objects(MAX_OFFSETS).map {
                Step(it.number("read_at"), if (it.isNull("pointer")) null else it.number("pointer"))
            }
        )
    }

    internal fun parseDump(answer: JSONObject): Dump = checked {
        val size = answer.number("size")
        Dump(answer.number("base"), answer.getString("module"), if (size > Long.MAX_VALUE.toULong()) Long.MAX_VALUE else size.toLong())
    }

    private inline fun <T> checked(parse: () -> T): T = try {
        parse()
    } catch (e: JSONException) {
        fail(Problem.ENGINE, e.message.orEmpty().take(500))
    }

    private fun JSONObject.number(name: String): ULong =
        getString(name).toULongOrNull() ?: throw JSONException("$name is not a number")

    private fun JSONArray.objects(limit: Int): List<JSONObject> = List(minOf(length(), limit)) { getJSONObject(it) }

    private fun bytesOf(hex: String, limit: Int): ByteArray {
        if (hex.length % 2 != 0 || hex.length / 2 > limit || !hex.all { it.isHexDigit() }) throw JSONException("hex")
        return ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    // endregion

    /**
     * What can be extracted: each file with code, from where it begins. Not the same as the modules:
     * several libraries may be inside one APK, each loaded from its place in it, so a file counts
     * again when it is mapped apart. Between the parts of a library there may be memory without a
     * file, but never a hole.
     */
    internal fun libraries(regions: List<Region>): List<Module> {
        val out = mutableListOf<Module>()
        var first: Region? = null
        var last: Region? = null
        var previousEnd = 0UL
        var hasCode = false
        fun close() {
            val start = first ?: return
            if (hasCode) out += Module(start.path.substringAfterLast('/'), start.path, start.start, last!!.end, true)
        }
        for (region in regions) {
            if (region.path.startsWith("/")) {
                val before = last
                val isSame = before != null && region.path == before.path && region.offset >= before.offset &&
                    region.start == previousEnd
                if (!isSame) {
                    close()
                    first = region
                    hasCode = false
                }
                last = region
                if ('x' in region.perms) hasCode = true
            }
            previousEnd = region.end
        }
        close()
        return out
    }

    fun hex(value: ULong): String = "0x" + value.toString(16)

    private fun signedHex(value: Long): String = if (value < 0) "-" + hex((-value).toULong()) else hex(value.toULong())

    fun hexOf(bytes: ByteArray): String = bytes.joinToString(" ") { "%02x".format(java.util.Locale.ROOT, it) }

    /** The bytes a person can read, and a dot for the others. */
    fun asciiOf(bytes: ByteArray): String =
        String(CharArray(bytes.size) { i -> bytes[i].toInt().toChar().takeIf { it in ' '..'~' } ?: '.' })

    private fun fail(problem: Problem, detail: String = ""): Nothing = throw MemoryException(problem, detail)
}
