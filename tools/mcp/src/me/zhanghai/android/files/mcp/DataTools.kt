/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import java8.nio.channels.SeekableByteChannel
import java8.nio.file.Path
import java8.nio.file.StandardOpenOption
import me.zhanghai.android.files.filelist.ElfInspector
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.viewer.hex.ChannelHexSource
import me.zhanghai.android.files.viewer.hex.HexBuffer
import me.zhanghai.android.files.viewer.sqlite.SqliteTableHelper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/** Bytes, native libraries and databases. */
class DataTools(private val context: Context, private val paths: McpPaths) {
    private val path = McpSchema.Property("path", "string", McpPaths.TEXT, true)

    private fun parse(text: String): ByteArray {
        val digits = text.filterNot { it.isWhitespace() || it == ':' || it == ',' }.removePrefix("0x")
        if (digits.isEmpty() || digits.length % 2 != 0 || digits.any { Character.digit(it, 16) < 0 }) throw McpToolException("Write the bytes in hexadecimal: 1F 8B 08")
        return ByteArray(digits.length / 2) { digits.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }

    private fun format(bytes: ByteArray): String = bytes.joinToString(" ") { "%02X".format(it) }

    /** Files of any size: only the pages that are asked are read. */
    private fun <T> buffer(path: Path, use: (HexBuffer) -> T): T {
        val channel: SeekableByteChannel = path.newByteChannel()
        return ChannelHexSource(channel.size(), { position, buffer ->
            channel.position(position)
            channel.read(buffer)
        }, { channel.close() }).use { use(HexBuffer(it)) }
    }

    private fun rows(offset: Long, bytes: ByteArray): String = buildString {
        for (i in bytes.indices step 16) {
            val row = bytes.copyOfRange(i, minOf(i + 16, bytes.size))
            append("%08X  %-47s  ".format(offset + i, format(row)))
            for (b in row) append(if (b in 32..126) b.toInt().toChar() else '.')
            append('\n')
        }
    }

    private fun offset(call: McpCall): Long {
        val text = call.string("offset")
        return (if (text.startsWith("0x", true)) text.substring(2).toLongOrNull(16) else text.toLongOrNull())?.takeIf { it >= 0 } ?: throw McpToolException("\"$text\" is not an offset: 4096 or 0x1000")
    }

    private val offset = McpSchema.Property("offset", "string", "First byte: 4096 or 0x1000", true)

    val tools = listOf(
        McpTool(
            "hex_read", McpGroup.DATA, McpAccess.READ, "Read bytes", "Bytes of a file of any size, in hexadecimal and as text.",
            McpSchema(path, offset, McpSchema.Property("length", "integer", "256 by default, at most 8192")), summary = { "${it.optString("path")} ${it.optString("offset")}" }
        ) { call ->
            buffer(paths.get(call.client, call.string("path"), McpPaths.Use.READ)) { hex ->
                val from = offset(call)
                if (from >= hex.size) throw McpToolException("The file has ${hex.size} bytes")
                val bytes = hex.getBytes(from, minOf(call.int("length", 256).coerceIn(1, 8192).toLong(), hex.size - from).toInt())
                McpResult.text(rows(from, bytes) + "[size ${hex.size}]")
            }
        },
        McpTool(
            "hex_search", McpGroup.DATA, McpAccess.READ, "Search bytes", "Where some bytes or a text are in a file.",
            McpSchema(
                path, McpSchema.Property("bytes", "string", "In hexadecimal"), McpSchema.Property("text", "string", "Or a text"),
                McpSchema.Property("utf16", "boolean", "The text is UTF-16"), McpSchema.Property("limit", "integer", "100 by default")
            ), summary = { "${it.optString("path")} ${it.optString("bytes")}${it.optString("text")}" }
        ) { call ->
            val text = call.stringOrNull("text")
            val pattern = call.stringOrNull("bytes")?.let { parse(it) } ?: text?.toByteArray(if (call.boolean("utf16")) Charsets.UTF_16LE else Charsets.UTF_8)
            if (pattern == null || pattern.isEmpty()) throw McpToolException("Give the bytes or a text")
            val limit = call.int("limit", 100).coerceIn(1, 1000)
            buffer(paths.get(call.client, call.string("path"), McpPaths.Use.READ)) { hex ->
                val found = JSONArray()
                var at = 0L
                while (found.length() < limit && at < hex.size) {
                    at = hex.search(pattern, at, true, text != null) { !Thread.currentThread().isInterrupted }
                    if (Thread.interrupted()) throw InterruptedException()
                    if (at < 0) break
                    found.put("0x%X".format(at))
                    at++
                }
                McpResult.json(JSONObject().put("found", found).put("isCut", found.length() >= limit))
            }
        },
        McpTool(
            "hex_write", McpGroup.DATA, McpAccess.CHANGE, "Change bytes",
            "Writes bytes over the ones of a file, that stays with the same size. The ones it has now must be given, so nothing else is changed by mistake.",
            McpSchema(path, offset, McpSchema.Property("old", "string", "The bytes it has now", true), McpSchema.Property("new", "string", "As many new ones", true)),
            summary = { "${it.optString("path")} ${it.optString("offset")}: ${it.optString("old")} → ${it.optString("new")}" }
        ) { call ->
            val path = paths.get(call.client, call.string("path"), McpPaths.Use.WRITE)
            val old = parse(call.string("old"))
            val new = parse(call.string("new"))
            if (old.size != new.size) throw McpToolException("They must be as many: ${old.size} and ${new.size}")
            val from = offset(call)
            path.newByteChannel(StandardOpenOption.READ, StandardOpenOption.WRITE).use { channel ->
                val now = ByteBuffer.allocate(old.size)
                channel.position(from)
                while (now.hasRemaining() && channel.read(now) >= 0) Unit
                if (now.hasRemaining() || !now.array().contentEquals(old)) throw McpToolException("There it has: ${format(now.array().copyOf(now.position()))}")
                channel.position(from)
                val bytes = ByteBuffer.wrap(new)
                while (bytes.hasRemaining()) channel.write(bytes)
            }
            McpResult.text("${new.size} bytes changed")
        },
        McpTool(
            "elf_info", McpGroup.DATA, McpAccess.READ, "Native library or program", "Architecture, protections, libraries it needs, and the sensitive calls in it.",
            McpSchema(path), summary = { it.optString("path") }
        ) { call ->
            val r = ElfInspector.inspect(paths.get(call.client, call.string("path"), McpPaths.Use.READ))
            McpResult.json(
                JSONObject().put("architecture", r.machineArch).put("is64Bit", r.is64Bit).put("isPie", r.isPie).put("isStripped", r.isStripped).put("hasRwxSegment", r.hasRwxSegment)
                    .put("isPacked", r.isPacked).put("interpreter", r.interpreter).put("needs", JSONArray(r.neededLibraries)).put("deletes", JSONArray(r.deletions)).put("root", JSONArray(r.rootCalls))
                    .put("network", JSONArray(r.networkCalls)).put("runs", JSONArray(r.executionCalls)).put("ptrace", JSONArray(r.ptraceCalls)).put("system", JSONArray(r.systemCalls))
                    .put("directSyscalls", r.directSyscallsCount)
            )
        },
        McpTool(
            "sqlite_query", McpGroup.DATA, McpAccess.READ, "Ask a database", "Runs a SELECT (or PRAGMA) in a SQLite database. Its tables are in sqlite_master.",
            McpSchema(path, McpSchema.Property("sql", "string", "One statement", true), McpSchema.Property("limit", "integer", "Rows, 200 by default")),
            summary = { "${it.optString("path")}: ${it.optString("sql")}" }
        ) { call ->
            val path = paths.get(call.client, call.string("path"), McpPaths.Use.READ)
            val sql = checked(call.string("sql"))
            withCopy(path) { file ->
                database(file, SQLiteDatabase.OPEN_READONLY).use { database -> rows(database, sql, call.int("limit", 200).coerceIn(1, 5000)) }
            }
        },
        McpTool(
            "sqlite_write", McpGroup.DATA, McpAccess.CHANGE, "Change a database", "Runs one or several statements in a SQLite database: all of them or, if one fails, none.",
            McpSchema(path, McpSchema.Property("sql", "string", "The statements, with ; between them", true)), summary = { "${it.optString("path")}: ${it.optString("sql")}" }
        ) { call ->
            val file = paths.file(call.client, call.string("path"), McpPaths.Use.WRITE)
            if (!file.canWrite()) throw McpToolException("It has to be a file that OpenManager can write without root: copy it, change it and put it back")
            val statements = SqliteTableHelper.splitSqlStatements(call.string("sql")).map { checked(it) }
            database(file, SQLiteDatabase.OPEN_READWRITE).use { database ->
                database.beginTransaction()
                try {
                    for (sql in statements) sqlite { database.execSQL(sql) }
                    val changed = sqlite { database.compileStatement("SELECT total_changes()").use { it.simpleQueryForLong() } }
                    database.setTransactionSuccessful()
                    McpResult.text("$changed rows changed")
                } finally {
                    database.endTransaction()
                }
            }
        }
    )

    /** SQL can also open other files, that would not go through [McpPaths]. */
    private fun checked(sql: String): String {
        val bare = sql.replace(QUOTED, " ")
        if (OTHER_FILES.containsMatchIn(bare)) throw McpToolException("ATTACH and VACUUM INTO are not available")
        return sql
    }

    private fun <T> sqlite(run: () -> T): T = try {
        run()
    } catch (e: SQLiteException) {
        throw McpToolException(e.message ?: e.toString())
    }

    private fun database(file: File, flags: Int): SQLiteDatabase =
        // A damaged one is left as it is: Android's own answer to that is to delete it.
        sqlite { SQLiteDatabase.openDatabase(file.path, null, flags or SQLiteDatabase.NO_LOCALIZED_COLLATORS) { } }

    /** With its last changes, that are beside it. */
    private fun <T> withCopy(path: Path, use: (File) -> T): T {
        val folder = File(context.cacheDir, "mcp_db_${System.nanoTime()}").apply { mkdirs() }
        try {
            val file = File(folder, "database")
            path.newInputStream().use { input -> file.outputStream().use { input.copyTo(it) } }
            if (path.isLinuxPath) {
                runCatching { path.resolveSibling("${path.fileName}-wal").newInputStream().use { input -> File(folder, "database-wal").outputStream().use { input.copyTo(it) } } }
            }
            return use(file)
        } finally {
            folder.deleteRecursively()
        }
    }

    private fun rows(database: SQLiteDatabase, sql: String, limit: Int): McpResult = sqlite {
        database.rawQuery(sql, null).use { cursor ->
            val rows = JSONArray()
            var size = 0
            var isCut = false
            while (cursor.moveToNext()) {
                if (rows.length() >= limit || size > McpResult.MAX_TEXT) {
                    isCut = true
                    break
                }
                if (Thread.interrupted()) throw InterruptedException()
                val row = JSONArray()
                for (i in 0 until cursor.columnCount) {
                    val value: Any = when (cursor.getType(i)) {
                        Cursor.FIELD_TYPE_NULL -> JSONObject.NULL
                        Cursor.FIELD_TYPE_INTEGER -> cursor.getLong(i)
                        Cursor.FIELD_TYPE_FLOAT -> cursor.getDouble(i).let { if (it.isNaN() || it.isInfinite()) it.toString() else it }
                        Cursor.FIELD_TYPE_BLOB -> cursor.getBlob(i).let { "x'" + format(it.copyOf(minOf(it.size, 64))).replace(" ", "") + "' (${it.size} bytes)" }
                        else -> cursor.getString(i).take(4000)
                    }
                    size += value.toString().length
                    row.put(value)
                }
                rows.put(row)
            }
            McpResult.json(JSONObject().put("columns", JSONArray(cursor.columnNames.toList())).put("rows", rows).put("isCut", isCut))
        }
    }

    companion object {
        private val QUOTED = Regex("'(?:[^']|'')*'|\"(?:[^\"]|\"\")*\"|`[^`]*`|\\[[^]]*]|--[^\\n]*|/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
        private val OTHER_FILES = Regex("\\battach\\b|\\bvacuum\\b[^;]*\\binto\\b|\\bload_extension\\b", RegexOption.IGNORE_CASE)
    }
}
