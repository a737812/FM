/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import android.content.pm.PackageManager
import com.android.apksig.ApkVerifier
import me.zhanghai.android.files.filelist.ApkSignerHelper
import me.zhanghai.android.files.filelist.ApktoolEngine
import me.zhanghai.android.files.provider.archive.ArchiveWriteBack
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.viewer.arsc.ArscEngine
import me.zhanghai.android.files.viewer.classfile.JavaToolsPlugin
import me.zhanghai.android.files.viewer.dex.DexEngine
import me.zhanghai.android.files.viewer.dex.JavaDecompilerEngine
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.InterruptedIOException
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Inside an APK: its classes as smali or Java, its texts and resources, and building and signing it. */
class CodeTools(private val context: Context, private val paths: McpPaths) : Closeable {
    private val path = McpSchema.Property("path", "string", "An APK or a DEX file of the phone. ${McpPaths.TEXT}", true)
    private val className = McpSchema.Property("class", "string", "com.example.Main, or Lcom/example/Main;", true)
    private val work = File(context.cacheDir, "mcp_code")

    /** The DEX files of the last one opened: a model asks many things of the same APK. */
    private class Opened(val key: String, val folder: File, val dexes: List<File>)

    private var opened: Opened? = null

    private fun isApk(file: File): Boolean = file.inputStream().use { it.read() == 'P'.code && it.read() == 'K'.code }

    /** A copy when it cannot be read as it is: an APK of a server, or one that needs root. */
    private fun local(call: McpCall, name: String = "path"): File {
        val path = paths.get(call.client, call.string(name), McpPaths.Use.READ)
        val file = runCatching { path.toFile() }.getOrNull()
        if (file != null && file.canRead()) return file
        val copy = File(work.apply { mkdirs() }, "copy_" + digest(call.string(name)) + "_" + path.fileName)
        path.newInputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
        return copy
    }

    private fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).take(8).joinToString("") { "%02x".format(it) }

    private fun open(call: McpCall): Opened {
        val file = local(call)
        val key = "${file.path} ${file.length()} ${file.lastModified()}"
        opened?.takeIf { it.key == key && it.dexes.all { dex -> dex.isFile } }?.let { return it }
        close()
        val folder = File(work, digest(key)).apply { mkdirs() }
        val dexes = if (isApk(file)) ZipFile(file).use { zip ->
            zip.entries().asSequence().filter { DEX.matches(it.name) }.sortedBy { DexEngine.dexFileOrder(it.name) }.map { entry ->
                File(folder, entry.name).also { out -> zip.getInputStream(entry).use { input -> out.outputStream().use { input.copyTo(it) } } }
            }.toList()
        } else listOf(File(folder, "classes.dex").also { file.copyTo(it, true) })
        if (dexes.isEmpty()) throw McpToolException("It has no classes*.dex")
        return Opened(key, folder, dexes).also { opened = it }
    }

    override fun close() = synchronized(work) {
        opened = null
        work.deleteRecursively()
        Unit
    }

    private fun descriptor(name: String): String = if (name.startsWith("L") && name.endsWith(";")) name else "L" + name.replace('.', '/') + ";"

    private fun dexOf(opened: Opened, descriptor: String): File? = opened.dexes.firstOrNull { dex -> ApktoolEngine.loadDexSafely(dex).classes.any { it.type == descriptor } }

    private fun part(text: String, call: McpCall): McpResult {
        val lines = text.lines()
        val first = call.int("line", 1).coerceAtLeast(1)
        val out = StringBuilder()
        var last = first - 1
        for (i in first - 1 until lines.size) {
            if (out.isNotEmpty() && out.length + lines[i].length > McpResult.MAX_TEXT) break
            out.append(lines[i]).append('\n')
            last = i + 1
        }
        if (last < lines.size) out.append("\n[Lines $first to $last of ${lines.size}: ask from line ${last + 1}]")
        return McpResult.text(out.toString())
    }

    /** Puts the changed DEX files back where they came from. */
    private fun save(call: McpCall, opened: Opened, changed: List<File>) {
        val target = paths.get(call.client, call.string("path"), McpPaths.Use.WRITE)
        val file = paths.file(call.client, call.string("path"), McpPaths.Use.WRITE)
        if (isApk(file)) {
            if (!file.extension.equals("apk", true)) throw McpToolException("The file must be called .apk")
            ArchiveWriteBack.writeFiles(context, changed.map { paths.get(call.client, "$target!/${it.name}", McpPaths.Use.WRITE) to it })
        } else changed.single().copyTo(file, true)
        // It is the one we have, already changed.
        this.opened = Opened("${file.path} ${file.length()} ${file.lastModified()}", opened.folder, opened.dexes)
    }

    private fun isCancelled(): Boolean = Thread.currentThread().isInterrupted

    private fun checkCancelled() {
        if (Thread.interrupted()) throw InterruptedException()
    }

    private fun listener(call: McpCall) = object : ApktoolEngine.ApktoolListener {
        override fun onProgress(message: String, detail: String, percentage: Int) =
            call.progress(percentage.coerceAtLeast(0).toDouble(), 100.0, "$message $detail".trim())

        override fun onLog(message: String) = Unit
    }

    private fun key(call: McpCall) = call.stringOrNull("keystore")?.let {
        ApkSignerHelper.loadCustomKeystore(
            paths.file(call.client, it, McpPaths.Use.READ), call.stringOrNull("password").orEmpty(),
            call.stringOrNull("alias") ?: throw McpToolException("Give the alias of the key"), call.stringOrNull("keyPassword") ?: call.stringOrNull("password").orEmpty()
        )
    }

    private val keyArguments = arrayOf(
        McpSchema.Property("keystore", "string", "A keystore of the phone (PKCS12, JKS or BKS); without it, OpenManager's test key"),
        McpSchema.Property("password", "string", "Of the keystore"), McpSchema.Property("alias", "string", "Of the key"),
        McpSchema.Property("keyPassword", "string", "If the key has another one")
    )

    val tools = listOf(
        McpTool(
            "apk_info", McpGroup.CODE, McpAccess.READ, "Details of an APK",
            "Package, version, permissions, native libraries, DEX files and who signed it, checked. AndroidManifest.xml is read with file_read of file.apk!/AndroidManifest.xml.",
            McpSchema(path), summary = { it.optString("path") }
        ) { call -> info(call) },
        McpTool(
            "dex_search", McpGroup.CODE, McpAccess.READ, "Search in the code",
            "Looks for a text in the classes of an APK or DEX: in the names of classes and their members, in the texts, or in all the code (texts, methods and fields used, with where).",
            McpSchema(
                path, McpSchema.Property("query", "string", "What to look for", true),
                McpSchema.Property("in", "string", "classes by default", values = listOf("classes", "texts", "code")),
                McpSchema.Property("package", "string", "With code: only in this package"), McpSchema.Property("limit", "integer", "100 by default")
            ), summary = { "${it.optString("path")} ${it.optString("query")}" }
        ) { call -> search(call) },
        McpTool(
            "dex_class", McpGroup.CODE, McpAccess.READ, "Read a class", "A class as smali (exact, the one to change) or as Java (easier to understand).",
            McpSchema(path, className, McpSchema.Property("as", "string", "smali by default", values = listOf("smali", "java")), McpSchema.Property("line", "integer", "From this line")),
            summary = { "${it.optString("path")} ${it.optString("class")}" }
        ) { call ->
            val opened = open(call)
            val descriptor = descriptor(call.string("class"))
            val dex = dexOf(opened, descriptor) ?: throw McpToolException("There is no class $descriptor: use dex_search")
            if (call.stringOrNull("as") == "java") {
                if (!JavaToolsPlugin.isReady(context)) throw McpToolException("The plugin Java tools is not installed: the person can get it in the store of OpenManager. smali does not need it")
                part(JavaDecompilerEngine.decompileClass(dex, descriptor), call)
            } else part("# ${dex.name}\n" + DexEngine.disassembleClass(dex, descriptor), call)
        },
        McpTool(
            "dex_write", McpGroup.CODE, McpAccess.CHANGE, "Change a class",
            "Assembles a whole class in smali and puts it in the APK or DEX, in place of the one it had or as a new one. The APK has to be signed afterwards.",
            McpSchema(path, McpSchema.Property("smali", "string", "The whole class", true)), summary = { it.optString("path") }
        ) { call ->
            paths.file(call.client, call.string("path"), McpPaths.Use.WRITE)
            val smali = call.string("smali")
            val descriptor = CLASS.find(smali)?.groupValues?.get(1) ?: throw McpToolException("The smali has no .class line")
            val opened = open(call)
            val old = dexOf(opened, descriptor)
            val dex = old ?: opened.dexes.last()
            val (isDone, message) = DexEngine.assembleClassSmali(context, dex, smali, descriptor)
            if (!isDone) throw McpToolException(message)
            save(call, opened, listOf(dex))
            McpResult.text("$descriptor ${if (old == null) "added to" else "replaced in"} ${dex.name}")
        },
        McpTool(
            "dex_replace_text", McpGroup.CODE, McpAccess.CHANGE, "Change a text of the code", "Replaces a whole text wherever the code uses it.",
            McpSchema(path, McpSchema.Property("old", "string", "The whole text", true), McpSchema.Property("new", "string", "The new one", true)), summary = { "${it.optString("path")} ${it.optString("old")}" }
        ) { call ->
            paths.file(call.client, call.string("path"), McpPaths.Use.WRITE)
            val opened = open(call)
            val changed = ArrayList<File>()
            var count = 0
            for (dex in opened.dexes) {
                checkCancelled()
                val n = DexEngine.replaceString(dex, call.string("old"), call.string("new"), opened.folder)
                if (n > 0) changed += dex
                count += n
            }
            if (count == 0) throw McpToolException("No code uses exactly that text")
            save(call, opened, changed)
            McpResult.text("Changed in $count classes")
        },
        McpTool(
            "resource_search", McpGroup.CODE, McpAccess.READ, "Search the resources",
            "Looks in resources.arsc of an APK by the name of a resource or by its value, with the values for each language or screen.",
            McpSchema(
                McpSchema.Property("path", "string", "An APK or a resources.arsc", true), McpSchema.Property("query", "string", "Part of the name or the value, or an id as 0x7f…", true),
                McpSchema.Property("type", "string", "Only of this type: string, color, layout…"), McpSchema.Property("limit", "integer", "100 by default")
            ), summary = { "${it.optString("path")} ${it.optString("query")}" }
        ) { call -> resources(call) },
        McpTool(
            "resource_write", McpGroup.CODE, McpAccess.CHANGE, "Change a text of the resources", "Changes texts of resources.arsc by their number, the \"text\" that resource_search gives.",
            McpSchema(
                McpSchema.Property("path", "string", "An APK or a resources.arsc", true), McpSchema.Property("text", "integer", "Its number", true),
                McpSchema.Property("old", "string", "What it says now, to be sure", true), McpSchema.Property("new", "string", "What it will say", true)
            ), summary = { "${it.optString("path")} ${it.optString("old")} → ${it.optString("new")}" }
        ) { call ->
            val file = paths.file(call.client, call.string("path"), McpPaths.Use.WRITE)
            val bytes = table(file)
            val strings = ArscEngine.parse(bytes).strings.map { it.value }.toMutableList()
            val index = call.int("text", -1)
            if (strings.getOrNull(index) != call.string("old")) throw McpToolException("The text $index says: ${strings.getOrNull(index)}")
            strings[index] = call.string("new")
            val changed = ArscEngine.rebuildWithModifiedStrings(bytes, strings)
            if (isApk(file)) ArchiveWriteBack.write(context, paths.get(call.client, "${file.path}!/resources.arsc", McpPaths.Use.WRITE), changed) else file.writeBytes(changed)
            McpResult.text("Changed")
        },
        McpTool(
            "apk_decode", McpGroup.CODE, McpAccess.CHANGE, "Decode an APK", "Takes a whole APK apart in a new folder, as Apktool does: smali, resources and manifest as text.",
            McpSchema(path, McpSchema.Property("to", "string", "The folder to make", true)), summary = { "${it.optString("path")} → ${it.optString("to")}" }
        ) { call ->
            val to = paths.file(call.client, call.string("to"), McpPaths.Use.WRITE)
            if (to.exists()) throw McpToolException("$to already exists")
            cancellable { ApktoolEngine.decompileApk(local(call), to, isCancelled = ::isCancelled, listener = listener(call)) }
            McpResult.text("Decoded in $to")
        },
        McpTool(
            "apk_build", McpGroup.CODE, McpAccess.CHANGE, "Build an APK", "Builds the folder of apk_decode again as an APK, signed so it can be installed.",
            McpSchema(
                McpSchema.Property("folder", "string", "The folder of apk_decode", true), McpSchema.Property("to", "string", "The APK to make", true), *keyArguments
            ), summary = { "${it.optString("folder")} → ${it.optString("to")}" }
        ) { call ->
            val to = paths.file(call.client, call.string("to"), McpPaths.Use.WRITE)
            if (to.exists()) throw McpToolException("$to already exists")
            val key = key(call)
            val unsigned = File(work.apply { mkdirs() }, "unsigned.apk")
            try {
                cancellable {
                    ApktoolEngine.recompileApk(paths.file(call.client, call.string("folder"), McpPaths.Use.READ), unsigned, isCancelled = ::isCancelled, listener = listener(call))
                }
                ApkSignerHelper.signFileDirect(unsigned, to, customKey = key)
            } finally {
                unsigned.delete()
            }
            McpResult.text("Built and signed: $to, ${to.length()} bytes")
        },
        McpTool(
            "apk_sign", McpGroup.CODE, McpAccess.CHANGE, "Sign an APK",
            "Signs an APK (or each APK of an APKS, XAPK or APKM) in a new file. An installed app is only updated by one with the same key.",
            McpSchema(McpSchema.Property("path", "string", "The APK", true), McpSchema.Property("to", "string", "The signed one to make", true), *keyArguments),
            summary = { "${it.optString("path")} → ${it.optString("to")}" }
        ) { call ->
            val to = paths.file(call.client, call.string("to"), McpPaths.Use.WRITE)
            if (to.exists()) throw McpToolException("$to already exists")
            val from = local(call)
            if (to.extension.lowercase() in setOf("apks", "xapk", "apkm")) ApkSignerHelper.signSplitBundleDirect(from, to, customKey = key(call))
            else ApkSignerHelper.signFileDirect(from, to, customKey = key(call))
            McpResult.text("Signed: $to")
        }
    ).map { tool ->
        // One after the other: they share the files of the last APK.
        McpTool(tool.name, tool.group, tool.access, tool.title, tool.description, tool.schema, tool.isDestructive, tool.needsRoot, tool.summary) { call -> synchronized(work) { tool.run(call) } }
    }

    private fun cancellable(run: () -> Unit) {
        try {
            run()
        } catch (e: InterruptedIOException) {
            throw InterruptedException()
        }
        checkCancelled()
    }

    private fun info(call: McpCall): McpResult {
        val file = local(call)
        val json = JSONObject().put("size", file.length())
        val p = context.packageManager.getPackageArchiveInfo(file.path, PackageManager.GET_PERMISSIONS)
        if (p != null) {
            json.put("package", p.packageName).put("version", p.versionName)
            @Suppress("DEPRECATION")
            json.put("versionCode", p.versionCode)
            p.applicationInfo?.let { app ->
                app.sourceDir = file.path
                app.publicSourceDir = file.path
                json.put("name", app.loadLabel(context.packageManager).toString()).put("minSdk", app.minSdkVersion).put("targetSdk", app.targetSdkVersion)
            }
            json.put("permissions", JSONArray(p.requestedPermissions?.toList().orEmpty()))
        } else json.put("note", "Android cannot read its manifest")
        ZipFile(file).use { zip ->
            val names = zip.entries().asSequence().map { it.name }.toList()
            json.put("files", names.size).put("dex", JSONArray(names.filter { DEX.matches(it) }))
                .put("nativeLibraries", JSONArray(names.filter { it.startsWith("lib/") && it.endsWith(".so") }))
        }
        val verified = runCatching { ApkVerifier.Builder(file).build().verify() }
        val signature = JSONObject()
        verified.onSuccess { result ->
            signature.put("isValid", result.isVerified).put("v1", result.isVerifiedUsingV1Scheme).put("v2", result.isVerifiedUsingV2Scheme).put("v3", result.isVerifiedUsingV3Scheme)
            result.signerCertificates.firstOrNull()?.let { certificate ->
                signature.put("signer", certificate.subjectX500Principal.name)
                    .put("sha256", MessageDigest.getInstance("SHA-256").digest(certificate.encoded).joinToString("") { "%02x".format(it) })
            }
            if (!result.isVerified) signature.put("errors", JSONArray(result.errors.take(5).map { it.toString() }))
        }.onFailure { signature.put("isValid", false).put("errors", JSONArray(listOf(it.message ?: it.toString()))) }
        return McpResult.json(json.put("signature", signature))
    }

    private fun search(call: McpCall): McpResult {
        val opened = open(call)
        val query = call.string("query")
        val limit = call.int("limit", 100).coerceIn(1, 1000)
        val found = JSONArray()
        for ((i, dex) in opened.dexes.withIndex()) {
            checkCancelled()
            call.progress(i.toDouble(), opened.dexes.size.toDouble(), dex.name)
            val left = limit - found.length()
            if (left <= 0) break
            when (call.stringOrNull("in") ?: "classes") {
                "classes" -> DexEngine.parseDexFull(dex).searchClasses(query, ::isCancelled).take(left).forEach { match ->
                    found.put(JSONObject().put("class", match.model.descriptor).put("dex", dex.name).apply { match.matchedMember?.let { put("member", it) } })
                }
                "texts" -> DexEngine.findStringUsages(dex, query, false, limit = left, isCancelled = ::isCancelled).forEach { found.put(hit(it)) }
                else -> DexEngine.searchCodeAndMembers(dex, query, limit = left, packageName = call.stringOrNull("package"), isCancelled = ::isCancelled).forEach { found.put(hit(it)) }
            }
        }
        checkCancelled()
        return McpResult.json(JSONObject().put("found", found).put("isCut", found.length() >= limit))
    }

    private fun hit(hit: me.zhanghai.android.files.viewer.dex.DexSearchHit) = JSONObject().put("class", hit.classDescriptor).put("dex", hit.sourceDexName)
        .apply { hit.memberName?.let { put("member", it) } }.put("text", hit.snippet.take(400))

    private fun table(file: File): ByteArray = if (!isApk(file)) file.readBytes() else ZipFile(file).use { zip ->
        zip.getInputStream(zip.getEntry("resources.arsc") ?: throw McpToolException("It has no resources.arsc")).use { it.readBytes() }
    }

    private fun resources(call: McpCall): McpResult {
        val model = ArscEngine.parse(table(local(call)))
        val strings = model.strings.map { it.value }
        val query = call.string("query")
        val id = query.takeIf { it.startsWith("0x", true) }?.substring(2)?.toLongOrNull(16)?.toInt()
        val type = call.stringOrNull("type")
        val limit = call.int("limit", 100).coerceIn(1, 1000)
        val found = JSONArray()
        for (item in model.resources) {
            if (found.length() >= limit) break
            if (type != null && item.type != type) continue
            if (id != null && item.id != id) continue
            val isNamed = id != null || item.key.contains(query, true)
            val values = item.values.map { it to ArscEngine.formatValue(it, strings) }.filter { isNamed || it.second.contains(query, true) }
            if (!isNamed && values.isEmpty()) continue
            val list = JSONArray()
            for ((value, text) in values.take(40)) {
                list.put(JSONObject().put("for", value.config).put("value", text.take(500)).apply { if (value.dataType == ArscEngine.TYPE_STRING) put("text", value.data) })
            }
            found.put(JSONObject().put("name", "${item.type}/${item.key}").put("id", "0x%08x".format(item.id)).put("values", list))
        }
        return McpResult.json(JSONObject().put("packages", JSONArray(model.packages.map { it.name })).put("found", found).put("isCut", found.length() >= limit))
    }

    companion object {
        private val DEX = Regex("classes\\d*\\.dex")
        private val CLASS = Regex("(?m)^\\.class\\s+(?:.*\\s)?(L[^;\\s]+;)")
    }
}
