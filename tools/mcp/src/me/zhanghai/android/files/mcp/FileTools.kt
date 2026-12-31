/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import java8.nio.file.LinkOption
import java8.nio.file.Path
import java8.nio.file.StandardCopyOption
import java8.nio.file.StandardOpenOption
import java8.nio.file.attribute.BasicFileAttributes
import me.zhanghai.android.files.file.AxmlDecoder
import me.zhanghai.android.files.filejob.NativeExtractor
import me.zhanghai.android.files.provider.archive.ArchiveWriteBack
import me.zhanghai.android.files.provider.archive.archiver.ArchiveWriter
import me.zhanghai.android.files.provider.archive.isArchivePath
import me.zhanghai.android.files.provider.common.PosixFileAttributes
import me.zhanghai.android.files.provider.common.copyTo
import me.zhanghai.android.files.provider.common.createDirectories
import me.zhanghai.android.files.provider.common.delete
import me.zhanghai.android.files.provider.common.exists
import me.zhanghai.android.files.provider.common.moveTo
import me.zhanghai.android.files.provider.common.newByteChannel
import me.zhanghai.android.files.provider.common.newDirectoryStream
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.common.newOutputStream
import me.zhanghai.android.files.provider.common.readAttributes
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.settings.Settings
import me.zhanghai.android.files.util.valueCompat
import me.zhanghai.android.libarchive.Archive
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.charset.Charset
import java.security.MessageDigest
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/** Files of the phone, inside archives and on the saved servers, all with the same tools. */
@OptIn(ExperimentalEncodingApi::class)
class FileTools(private val context: Context, private val paths: McpPaths) {
    private fun path(name: String = "path", isRequired: Boolean = true, text: String = McpPaths.TEXT) =
        McpSchema.Property(name, "string", text, isRequired)

    private fun McpCall.path(use: McpPaths.Use, name: String = "path"): Path = paths.get(client, string(name), use)

    private fun attributes(path: Path): BasicFileAttributes =
        path.readAttributes(BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)

    private fun describe(path: Path, name: String): JSONObject {
        val json = JSONObject().put("name", name)
        try {
            val a = attributes(path)
            json.put("type", if (a.isDirectory) "folder" else if (a.isSymbolicLink) "link" else if (a.isRegularFile) "file" else "other")
            if (!a.isDirectory) json.put("size", a.size())
            json.put("modified", a.lastModifiedTime().toString())
        } catch (e: Exception) {
            json.put("error", e.message ?: e.javaClass.simpleName)
        }
        return json
    }

    /** Without what is never given out, also when all of what is around is copied. */
    private fun children(path: Path): List<Path> = path.newDirectoryStream().use { it.toList() }.filterNot { paths.isPrivate(it) }

    private fun nameOf(path: Path): String = path.fileName?.toString() ?: "/"

    /** Stops when the client is gone. */
    private fun checkCancelled() {
        if (Thread.interrupted()) throw InterruptedException()
    }

    private fun walk(path: Path, visit: (Path, BasicFileAttributes) -> Boolean) {
        val left = ArrayDeque<Path>().apply { add(path) }
        while (left.isNotEmpty()) {
            checkCancelled()
            val next = left.removeLast()
            val a = runCatching { attributes(next) }.getOrNull() ?: continue
            if (!visit(next, a)) return
            // Links to folders are not followed: they can go round for ever.
            if (a.isDirectory) runCatching { children(next) }.getOrNull()?.let { left.addAll(it) }
        }
    }

    private fun digest(path: Path, algorithm: String): String {
        val digest = MessageDigest.getInstance(algorithm)
        val buffer = ByteArray(1 shl 17)
        path.newInputStream().use {
            while (true) {
                checkCancelled()
                val n = it.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    /** Copies all of it and says how many files. */
    private fun copy(call: McpCall, from: Path, to: Path, overwrite: Boolean, isMove: Boolean): Int {
        if (!overwrite && to.exists(LinkOption.NOFOLLOW_LINKS)) throw McpToolException("$to already exists: choose another name or set overwrite")
        if (to == from || to.startsWithSame(from)) throw McpToolException("The destination is inside of what is copied")
        val options = if (overwrite) arrayOf(StandardCopyOption.REPLACE_EXISTING) else arrayOf<StandardCopyOption>()
        if (to.isArchivePath) return copyIn(from, to, isMove)
        if (isMove) {
            // At once when both are in the same place.
            if (runCatching { from.moveTo(to, *options, StandardCopyOption.ATOMIC_MOVE) }.isSuccess) return 1
        }
        var count = 0
        fun one(source: Path, target: Path) {
            checkCancelled()
            if (attributes(source).isDirectory) {
                target.createDirectories()
                for (child in children(source)) one(child, target.resolve(nameOf(child)))
            } else {
                source.copyTo(target, *options, StandardCopyOption.COPY_ATTRIBUTES, LinkOption.NOFOLLOW_LINKS)
            }
            count++
            call.progress(count.toDouble(), null, nameOf(source))
        }
        one(from, to)
        // Only when all of it has arrived.
        if (isMove) deleteTree(from)
        return count
    }

    private fun copyIn(from: Path, to: Path, isMove: Boolean): Int {
        writable(to)
        val folder = to.parent ?: to.root
        val count = if (nameOf(from) == nameOf(to)) {
            ArchiveWriteBack.addFiles(context, folder, listOf(from)).names.size
        } else {
            if (!from.isLinuxPath || attributes(from).isDirectory) throw McpToolException("Give it the same name in the archive, or copy a file of the phone")
            ArchiveWriteBack.writeFiles(context, listOf(to to from.toFile())).names.size
        }
        if (isMove) deleteTree(from)
        return count
    }

    private fun Path.startsWithSame(other: Path): Boolean = fileSystem == other.fileSystem && startsWith(other)

    private fun deleteTree(path: Path): Int {
        checkCancelled()
        if (path.isArchivePath) return ArchiveWriteBack.deleteEntries(context, listOf(writable(path))).names.size
        var count = 1
        if (attributes(path).isDirectory) for (child in children(path)) count += deleteTree(child)
        path.delete()
        return count
    }

    private fun read(path: Path, from: Long, limit: Int): ByteArray {
        val out = ByteArrayOutputStream(minOf(limit, 1 shl 16))
        path.newInputStream().use { input ->
            var skip = from
            while (skip > 0) {
                val n = input.skip(skip)
                if (n <= 0) if (input.read() < 0) return ByteArray(0) else skip-- else skip -= n
            }
            copyUpTo(input, out, limit)
        }
        return out.toByteArray()
    }

    private fun copyUpTo(input: InputStream, out: ByteArrayOutputStream, limit: Int) {
        val buffer = ByteArray(1 shl 16)
        while (out.size() < limit) {
            checkCancelled()
            val n = input.read(buffer, 0, minOf(buffer.size, limit - out.size()))
            if (n < 0) break
            out.write(buffer, 0, n)
        }
    }

    private fun writable(path: Path): Path =
        if (ArchiveWriteBack.isSupported(path)) path else throw McpToolException("Only what is in a ZIP, APK, JAR or AAR of the phone can be changed")

    private fun write(path: Path, bytes: ByteArray, isAppend: Boolean = false) {
        if (path.isArchivePath) {
            if (isAppend) throw McpToolException("Inside an archive a file is replaced whole")
            ArchiveWriteBack.write(context, writable(path), bytes)
            return
        }
        val options = if (isAppend) arrayOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND)
        else arrayOf(StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)
        path.newOutputStream(*options).use { it.write(bytes) }
    }

    private fun charset(call: McpCall): Charset = call.stringOrNull("encoding")?.let {
        try {
            Charset.forName(it)
        } catch (e: IllegalArgumentException) {
            throw McpToolException("Unknown encoding: $it")
        }
    } ?: Charsets.UTF_8

    private val encoding = McpSchema.Property("encoding", "string", "Text encoding, UTF-8 by default")

    val tools = listOf(
        McpTool(
            "storage_list", McpGroup.FILES, McpAccess.READ, "Storages",
            "The places with files: internal storage, SD cards, folders of other apps and the servers saved in OpenManager (SFTP, FTP, SMB, WebDAV), with the address the other tools take.",
            McpSchema()
        ) { call ->
            val hasServers = (call.client.access[McpGroup.NETWORK] ?: McpAccess.NONE) >= McpAccess.READ
            val list = JSONArray()
            for (storage in Settings.STORAGES.valueCompat) {
                val path = storage.path
                val where = storage.linuxPath ?: path?.let { if (it.isLinuxPath) it.toString() else if (hasServers) it.toUri().toString() else null }
                if (where != null) list.put(JSONObject().put("name", storage.getName(context)).put("path", where))
            }
            McpResult.json(JSONObject().put("storages", list))
        },
        McpTool(
            "file_list", McpGroup.FILES, McpAccess.READ, "List a folder",
            "What is in a folder (or in an archive, as if it were one): names, types, sizes and dates. Folders first.",
            McpSchema(
                path(), McpSchema.Property("offset", "integer", "How many to skip"),
                McpSchema.Property("limit", "integer", "How many to return, 500 by default")
            ), summary = { it.optString("path") }
        ) { call ->
            val path = call.path(McpPaths.Use.READ)
            val all = children(path)
            val offset = call.int("offset", 0).coerceAtLeast(0)
            val entries = all.map { describe(it, nameOf(it)) }
                .sortedWith(compareBy({ it.optString("type") != "folder" }, { it.getString("name").lowercase() }))
                .drop(offset).take(call.int("limit", 500).coerceIn(1, 2000))
            McpResult.json(JSONObject().put("total", all.size).put("offset", offset).put("entries", JSONArray(entries)))
        },
        McpTool(
            "file_info", McpGroup.FILES, McpAccess.READ, "Details of a file",
            "Size, dates, permissions and owner; optionally its hash, or the total size of a folder.",
            McpSchema(
                path(), McpSchema.Property("hash", "string", "Calculate it too", values = listOf("MD5", "SHA-1", "SHA-256", "SHA-512")),
                McpSchema.Property("total", "boolean", "For a folder: count all of what is inside")
            ), summary = { it.optString("path") }
        ) { call ->
            val path = call.path(McpPaths.Use.READ)
            // Said here and not inside a field: it is all that was asked.
            attributes(path)
            val json = describe(path, nameOf(path)).put("path", call.string("path"))
            val posix = runCatching { path.readAttributes(PosixFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS) }.getOrNull()
            if (posix != null) {
                posix.mode()?.let { mode -> json.put("permissions", mode.map { it.name }.sorted().joinToString(" ")) }
                posix.owner()?.let { json.put("owner", it.name ?: it.id.toString()) }
                posix.group()?.let { json.put("group", it.name ?: it.id.toString()) }
                posix.seLinuxContext()?.let { json.put("selinux", it.toString()) }
            }
            call.stringOrNull("hash")?.let { json.put(it, digest(path, it)) }
            if (call.boolean("total")) {
                var files = 0L
                var size = 0L
                walk(path) { _, a ->
                    if (!a.isDirectory) {
                        files++
                        size += a.size()
                    }
                    true
                }
                json.put("files", files).put("totalSize", size)
            }
            McpResult.json(json)
        },
        McpTool(
            "file_read", McpGroup.FILES, McpAccess.READ, "Read a file",
            "The content of a file. As text it is returned by lines, with how to ask for the rest; as base64, by bytes; as image, to look at it. The compiled XML inside an APK (AndroidManifest.xml, res/) is read as text, and file_edit or file_write compile it again.",
            McpSchema(
                path(), McpSchema.Property("as", "string", "text by default", values = listOf("text", "base64", "image")),
                McpSchema.Property("line", "integer", "First line, from 1"), McpSchema.Property("lines", "integer", "How many lines, 1000 by default"),
                McpSchema.Property("offset", "integer", "With base64: first byte"), McpSchema.Property("length", "integer", "With base64: how many bytes, at most 45000"),
                encoding
            ), summary = { it.optString("path") }
        ) { call ->
            val path = call.path(McpPaths.Use.READ)
            when (call.stringOrNull("as") ?: "text") {
                "base64" -> {
                    val offset = call.long("offset", 0).coerceAtLeast(0)
                    val bytes = read(path, offset, call.int("length", 45_000).coerceIn(1, 45_000))
                    McpResult.json(JSONObject().put("offset", offset).put("length", bytes.size).put("base64", Base64.encode(bytes)))
                }
                "image" -> McpImages.read(path.newInputStream().use { input ->
                    ByteArrayOutputStream().also { copyUpTo(input, it, 32 shl 20) }.toByteArray()
                })
                else -> lines(path, charset(call), call.int("line", 1).coerceAtLeast(1), call.int("lines", 1000).coerceAtLeast(1))
            }
        },
        McpTool(
            "file_write", McpGroup.FILES, McpAccess.CHANGE, "Write a file",
            "Writes a text (or bytes in base64) to a file, making it and its folders if they do not exist. For a small change in a text, file_edit is safer.",
            McpSchema(
                path(), McpSchema.Property("content", "string", "What to write", true),
                McpSchema.Property("mode", "string", "create fails if it exists (by default); replace; append", values = listOf("create", "replace", "append")),
                McpSchema.Property("base64", "boolean", "The content is base64"), encoding
            ), summary = { it.optString("path") }
        ) { call ->
            val path = call.path(McpPaths.Use.WRITE)
            val mode = call.stringOrNull("mode") ?: "create"
            if (mode == "create" && path.exists()) throw McpToolException("$path already exists: use file_edit, or the mode replace or append")
            val bytes = if (call.boolean("base64")) {
                try {
                    Base64.decode(call.string("content"))
                } catch (e: IllegalArgumentException) {
                    throw McpToolException("The content is not base64")
                }
            } else call.string("content").toByteArray(charset(call))
            if (!path.isArchivePath) path.parent?.let { if (!it.exists()) it.createDirectories() }
            write(path, bytes, mode == "append")
            McpResult.text("${bytes.size} bytes written to ${call.string("path")}")
        },
        McpTool(
            "file_edit", McpGroup.FILES, McpAccess.CHANGE, "Change a text",
            "Replaces a part of a text file by another. The old part must be written exactly as it is, and be only once in the file unless all is set.",
            McpSchema(
                path(), McpSchema.Property("old", "string", "The part to replace", true), McpSchema.Property("new", "string", "What goes there", true),
                McpSchema.Property("all", "boolean", "Every time it appears"), encoding
            ), summary = { it.optString("path") }
        ) { call ->
            val path = call.path(McpPaths.Use.WRITE)
            val charset = charset(call)
            val bytes = open(path).use { input -> ByteArrayOutputStream().also { copyUpTo(input, it, MAX_EDIT + 1) }.toByteArray() }
            if (bytes.size > MAX_EDIT) throw McpToolException("It is bigger than ${MAX_EDIT shr 20} MB")
            val text = String(bytes, charset)
            // Not with bytes that would not come back the same.
            if (!text.toByteArray(charset).contentEquals(bytes)) throw McpToolException("It is not a text in ${charset.name()}: give its encoding, or use the hex tools")
            val old = call.string("old")
            if (old.isEmpty()) throw McpToolException("The old part is empty")
            var count = 0
            var at = text.indexOf(old)
            while (at >= 0) {
                count++
                at = text.indexOf(old, at + old.length)
            }
            if (count == 0) throw McpToolException("The old part is not in the file: read it again")
            if (count > 1 && !call.boolean("all")) throw McpToolException("The old part is $count times in the file: write more of what is around it, or set all")
            write(path, text.replace(old, call.string("new")).toByteArray(charset))
            McpResult.text("$count replaced")
        },
        McpTool(
            "file_search", McpGroup.FILES, McpAccess.READ, "Search files",
            "Looks for files under a folder (or in an archive) by name, by what they contain, or both.",
            McpSchema(
                path(), McpSchema.Property("name", "string", "Part of the name, or a pattern with * and ?"),
                McpSchema.Property("content", "string", "Text inside the file (files up to 8 MB)"),
                McpSchema.Property("regex", "boolean", "The content is a regular expression"),
                McpSchema.Property("limit", "integer", "How many to return, 100 by default")
            ), summary = { it.optString("path") + " " + it.optString("name") + " " + it.optString("content") }
        ) { call -> search(call) },
        McpTool(
            "file_copy", McpGroup.FILES, McpAccess.CHANGE, "Copy",
            "Copies a file or a whole folder; from, to or between archives, servers and the phone. The destination is the new path, name included.",
            McpSchema(path("from"), path("to", text = "The new path, with the name"), McpSchema.Property("overwrite", "boolean", "Replace what exists")),
            summary = { "${it.optString("from")} → ${it.optString("to")}" }
        ) { call ->
            val count = copy(call, call.path(McpPaths.Use.READ, "from"), call.path(McpPaths.Use.WRITE, "to"), call.boolean("overwrite"), false)
            McpResult.text("$count copied")
        },
        McpTool(
            "file_move", McpGroup.FILES, McpAccess.CHANGE, "Move or rename",
            "Moves or renames a file or folder. The destination is the new path, name included.",
            McpSchema(path("from"), path("to", text = "The new path, with the name"), McpSchema.Property("overwrite", "boolean", "Replace what exists")),
            summary = { "${it.optString("from")} → ${it.optString("to")}" }
        ) { call ->
            copy(call, call.path(McpPaths.Use.DELETE, "from"), call.path(McpPaths.Use.WRITE, "to"), call.boolean("overwrite"), true)
            McpResult.text("Moved")
        },
        McpTool(
            "file_delete", McpGroup.FILES, McpAccess.CHANGE, "Delete",
            "Deletes files or whole folders. It cannot be undone.",
            McpSchema(McpSchema.Property("paths", "array", "What to delete. " + McpPaths.TEXT, true)), isDestructive = true,
            summary = { json -> json.optJSONArray("paths")?.let { list -> (0 until list.length()).joinToString("\n") { list.optString(it) } }.orEmpty() }
        ) { call ->
            // All are checked before the first one goes.
            val all = call.strings("paths").map { paths.get(call.client, it, McpPaths.Use.DELETE) }
            var count = 0
            for (path in all) count += deleteTree(path)
            McpResult.text("$count deleted")
        },
        McpTool(
            "folder_create", McpGroup.FILES, McpAccess.CHANGE, "Make a folder", "Makes a folder, and the ones above it if they do not exist.",
            McpSchema(path()), summary = { it.optString("path") }
        ) { call ->
            val path = call.path(McpPaths.Use.WRITE)
            if (path.isArchivePath) ArchiveWriteBack.createEntry(context, writable(path).parent ?: path.root, nameOf(path), true) else path.createDirectories()
            McpResult.text("Made")
        },
        McpTool(
            "archive_create", McpGroup.FILES, McpAccess.CHANGE, "Make an archive",
            "Packs files and folders in a new ZIP, 7z or tar. The kind is taken from the name: .zip, .7z, .tar, .tar.gz, .tar.xz, .tar.zst.",
            McpSchema(
                path("to", text = "The archive to make"), McpSchema.Property("paths", "array", "What to pack", true),
                McpSchema.Property("password", "string", "Only for ZIP")
            ), summary = { it.optString("to") }
        ) { call ->
            val to = call.path(McpPaths.Use.WRITE, "to")
            if (to.exists()) throw McpToolException("$to already exists")
            val name = nameOf(to).lowercase()
            val (format, filter) = KINDS.firstOrNull { name.endsWith(it.first) }?.second ?: throw McpToolException("Unknown kind of archive: $name")
            val password = call.stringOrNull("password")
            if (password != null && format != Archive.FORMAT_ZIP) throw McpToolException("Only ZIP can have a password")
            val sources = call.strings("paths").map { paths.get(call.client, it, McpPaths.Use.READ) }
            var count = 0
            var isDone = false
            try {
                to.newByteChannel(StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE).use { channel ->
                    ArchiveWriter(channel, format, filter, password).use { writer ->
                        for (source in sources) {
                            fun one(file: Path, entry: Path) {
                                checkCancelled()
                                writer.write(file, entry, 1000, null)
                                call.progress((++count).toDouble(), null, nameOf(file))
                                if (attributes(file).isDirectory) for (child in children(file)) one(child, entry.resolve(nameOf(child)))
                            }
                            one(source, java8.nio.file.Paths.get(nameOf(source)))
                        }
                    }
                }
                isDone = true
            } finally {
                if (!isDone) runCatching { to.delete() }
            }
            McpResult.text("$count packed in ${call.string("to")}, ${attributes(to).size()} bytes")
        },
        McpTool(
            "archive_extract", McpGroup.FILES, McpAccess.CHANGE, "Extract an archive",
            "Extracts a whole archive to a new folder. For only a part, or one with a format that this does not open, use file_copy from archive!/part.",
            McpSchema(path(text = "The archive"), path("to", text = "The folder to make")), summary = { "${it.optString("path")} → ${it.optString("to")}" }
        ) { call ->
            val from = call.path(McpPaths.Use.READ)
            val to = call.path(McpPaths.Use.WRITE, "to")
            if (to.exists()) throw McpToolException("$to already exists")
            val native = if (from.isLinuxPath && to.isLinuxPath && NativeExtractor.isAvailable && from.toFile().canRead()) extract(call, from, to) else null
            if (native != null) return@McpTool McpResult.text(native)
            McpResult.text("${copy(call, paths.get(call.client, call.string("path") + "!/", McpPaths.Use.READ), to, false, false)} extracted")
        }
    )

    /** Null: the other engine has to do it. */
    private fun extract(call: McpCall, from: Path, to: Path): String? {
        val result = NativeExtractor.extract(
            from.toString(), to.toString(), null, Runtime.getRuntime().availableProcessors().coerceIn(1, 4), 0,
            object : NativeExtractor.Listener {
                override fun onProgress(files: Long, totalFiles: Long, bytes: Long, totalBytes: Long): Boolean {
                    call.progress(bytes.toDouble(), totalBytes.takeIf { it > 0 }?.toDouble(), "$files files")
                    return !Thread.currentThread().isInterrupted
                }

                override fun onError(message: String) = Unit
            }
        )
        checkCancelled()
        if (result.isSuccess) return "${result.files} files and ${result.dirs} folders extracted, ${result.bytes} bytes"
        if (to.exists()) runCatching { deleteTree(to) }
        return when (result.code) {
            NativeExtractor.CODE_NO_SPACE -> throw McpToolException("There is not enough space")
            NativeExtractor.CODE_CORRUPT -> throw McpToolException("The archive is damaged")
            NativeExtractor.CODE_PASSWORD_REQUIRED, NativeExtractor.CODE_WRONG_PASSWORD -> throw McpToolException("It has a password: the person can open it in OpenManager")
            else -> null
        }
    }

    /** The compiled XML of an APK is read as the text it was; written back, it is compiled again. */
    private fun open(path: Path): InputStream {
        val input = path.newInputStream().buffered()
        if (!nameOf(path).endsWith(".xml", true)) return input
        input.mark(8)
        val head = ByteArray(8)
        val count = input.read(head)
        input.reset()
        if (count < 8 || !AxmlDecoder.isAxml(head)) return input
        val bytes = input.use { it.readBytes() }
        val table = if (path.isArchivePath) runCatching {
            path.root.resolve("resources.arsc").newInputStream().use { it.readBytes() }
        }.getOrNull() else null
        return AxmlDecoder.decode(bytes, table, true).byteInputStream()
    }

    private fun lines(path: Path, charset: Charset, first: Int, count: Int): McpResult {
        val text = StringBuilder()
        var number = 0
        var last = first - 1
        var hasMore = false
        open(path).bufferedReader(charset).use { reader ->
            while (true) {
                val line = reader.readLine() ?: break
                if (++number % 1000 == 0) checkCancelled()
                if (number < first) continue
                if (number >= first + count || text.isNotEmpty() && text.length + line.length > McpResult.MAX_TEXT) {
                    hasMore = true
                    break
                }
                if (number > first) text.append('\n')
                // One of megabytes: its start, and how to get the rest.
                if (line.length > McpResult.MAX_TEXT) text.append(line, 0, McpResult.MAX_TEXT).append("… (line of ${line.length} characters: use base64 for the rest)") else text.append(line)
                last = number
            }
        }
        if (number < first && first > 1) return McpResult.error("It only has $number lines")
        if (hasMore) text.append("\n\n[Lines $first to $last. There is more: ask from line ${last + 1}]")
        return McpResult.text(text.toString())
    }

    private fun search(call: McpCall): McpResult {
        val name = call.stringOrNull("name")
        val content = call.stringOrNull("content")
        if (name == null && content == null) throw McpToolException("Give a name, a content or both")
        val pattern = name?.let {
            if ('*' in it || '?' in it) Regex(it.map { c -> if (c == '*') ".*" else if (c == '?') "." else Regex.escape(c.toString()) }.joinToString(""), RegexOption.IGNORE_CASE)
            else Regex(".*" + Regex.escape(it) + ".*", RegexOption.IGNORE_CASE)
        }
        val inside = content?.let {
            try {
                if (call.boolean("regex")) Regex(it) else Regex(Regex.escape(it), RegexOption.IGNORE_CASE)
            } catch (e: IllegalArgumentException) {
                throw McpToolException("The regular expression is not right: ${e.message}")
            }
        }
        val root = call.path(McpPaths.Use.READ)
        attributes(root)
        val limit = call.int("limit", 100).coerceIn(1, 1000)
        val found = JSONArray()
        var seen = 0
        walk(root) { path, a ->
            if (++seen % 200 == 0) call.progress(seen.toDouble(), null, "$seen seen, ${found.length()} found")
            if (path == root || pattern != null && !pattern.matches(nameOf(path))) return@walk true
            val entry = JSONObject().put("path", root.relativize(path).toString())
            if (inside != null) {
                if (!a.isRegularFile || a.size() > MAX_EDIT) return@walk true
                val bytes = runCatching { read(path, 0, MAX_EDIT) }.getOrNull() ?: return@walk true
                // A program or an image: what is found there is of no use as lines.
                if ((0 until minOf(bytes.size, 4096)).any { bytes[it].toInt() == 0 }) return@walk true
                val lines = JSONArray()
                String(bytes).lineSequence().forEachIndexed { i, line ->
                    if (lines.length() < 5 && inside.containsMatchIn(line)) lines.put("${i + 1}: ${line.trim().take(300)}")
                }
                if (lines.length() == 0) return@walk true
                entry.put("lines", lines)
            } else {
                entry.put("type", if (a.isDirectory) "folder" else "file")
                if (!a.isDirectory) entry.put("size", a.size())
            }
            found.put(entry)
            found.length() < limit
        }
        return McpResult.json(JSONObject().put("under", call.string("path")).put("found", found).put("isCut", found.length() >= limit))
    }

    companion object {
        private const val MAX_EDIT = 8 shl 20
        private val KINDS = listOf(
            ".zip" to (Archive.FORMAT_ZIP to Archive.FILTER_NONE), ".apks" to (Archive.FORMAT_ZIP to Archive.FILTER_NONE),
            ".7z" to (Archive.FORMAT_7ZIP to Archive.FILTER_NONE), ".tar" to (Archive.FORMAT_TAR to Archive.FILTER_NONE),
            ".tar.gz" to (Archive.FORMAT_TAR to Archive.FILTER_GZIP), ".tgz" to (Archive.FORMAT_TAR to Archive.FILTER_GZIP),
            ".tar.xz" to (Archive.FORMAT_TAR to Archive.FILTER_XZ), ".tar.zst" to (Archive.FORMAT_TAR to Archive.FILTER_ZSTD)
        )
    }
}
