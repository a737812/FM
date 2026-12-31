/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.viewer.elf

import android.content.Context
import androidx.annotation.WorkerThread
import java8.nio.file.Path
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import me.zhanghai.android.files.extensions.OmExtensionStorage
import me.zhanghai.android.files.extensions.OmPluginManager
import me.zhanghai.android.files.linux.OmLinux
import me.zhanghai.android.files.linux.OmTools
import me.zhanghai.android.files.provider.common.newInputStream
import me.zhanghai.android.files.provider.linux.isLinuxPath
import me.zhanghai.android.files.util.escapeShellArg
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID

/**
 * radare2 and Ghidra for native libraries. They are not in the app: the optional plugin
 * [PLUGIN_ID] installs `r2om` in the Linux of the tools, and this only asks it and reads its JSON.
 * The screen ([SoAnalyzerActivity]) and the MCP server (tools/mcp, SoTools) both use it.
 */
object R2Bridge {
    const val PLUGIN_ID = "org.openmanager.r2-decompiler"
    const val PLUGIN_NAME = "r2-decompiler"
    private const val PROGRAM = "r2om"

    /** As Linux sees it: whatever it can see of the storage, it always sees this. */
    private const val WORK = "/tmp/om-r2"
    private const val COPY = "library.so"
    private const val OUTPUT = "answer.json"
    private const val MAX_OUTPUT = 16L * 1024 * 1024

    private val ADDRESS = Regex("0x[0-9a-fA-F]{1,16}")
    /** Not all that a symbol may have: what means something to radare2 is left out (`;`, `|`, `@`, `~`, `!`…). */
    private val NAME = Regex("[A-Za-z_.\\$][A-Za-z0-9_.\\$:]{0,1023}")
    private const val MAX_FILTER = 200

    /** One at a time, whoever asks: each one can take hundreds of MB. */
    private val lock = Mutex()
    private var isWorkClean = false

    fun plugin(): OmExtensionStorage.InstalledPluginRecord? = OmPluginManager.installedPlugins().firstOrNull { it.manifest.id == PLUGIN_ID }

    /** Whether r2om can be used now: installed, with its program, and turned on. */
    fun isReady(context: Context): Boolean = plugin()?.let { it.enabled && OmTools.isReady(context, it.manifest) } == true

    fun isAddress(text: String): Boolean = ADDRESS.matches(text)

    /** An address or the name of a symbol, and nothing that a shell or radare2 could take for something else. */
    fun isTarget(text: String): Boolean = isAddress(text) || NAME.matches(text)

    fun isFilter(text: String): Boolean =
        text.isNotBlank() && text.length <= MAX_FILTER && !text.startsWith("-") && text.none { it.isISOControl() }

    /** For the shell, each argument by itself. */
    internal fun commandLine(arguments: List<String>): String = (listOf(PROGRAM) + arguments).joinToString(" ") { it.escapeShellArg() }

    /**
     * Prepares [path] to be asked about. What Linux cannot see as it is (inside an archive, of
     * another app or of a server, or only for root) is copied until the session is closed.
     */
    @WorkerThread
    @Throws(IOException::class, InterruptedException::class)
    fun open(context: Context, path: Path): R2Session {
        val app = context.applicationContext
        if (!isReady(app)) {
            throw R2Exception(R2Exception.Reason.MISSING, "The plugin $PLUGIN_NAME is not installed or is turned off")
        }
        // One with a Linux of its own may see nothing of the storage.
        val system = PLUGIN_ID.takeIf { plugin()?.manifest?.tool?.isSystem == true }
        val name = UUID.randomUUID().toString()
        val folder = File(workFolder(app, system), name)
        if (!folder.mkdirs()) throw IOException("Cannot create $folder")
        try {
            val file = (if (system == null) visiblePath(path) else null) ?: run {
                copy(path, File(folder, COPY))
                "$WORK/$name/$COPY"
            }
            return R2Session(file, { arguments, timeout -> run(app, File(folder, OUTPUT), arguments, timeout) }) { OmLinux.deleteTree(folder) }
        } catch (e: Throwable) {
            OmLinux.deleteTree(folder)
            throw e
        }
    }

    /** The copies left by an app that was closed in the middle go away with the first use. */
    @Synchronized
    private fun workFolder(context: Context, system: String?): File {
        val folder = OmLinux.hostFile(context, WORK, system)
        if (!isWorkClean) {
            OmLinux.deleteTree(folder)
            isWorkClean = true
        }
        return folder
    }

    /** native/om-box shows it /storage with the same path. A link may lead out of it. */
    private fun visiblePath(path: Path): String? {
        if (!path.isLinuxPath) return null
        val file = runCatching { path.toFile().canonicalFile }.getOrNull() ?: return null
        return file.path.takeIf { it.startsWith("/storage/") && it.none { c -> c.isISOControl() } && file.isFile && file.canRead() }
    }

    private fun copy(path: Path, target: File) {
        path.newInputStream().use { input ->
            target.outputStream().use { output ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    if (Thread.interrupted()) throw InterruptedException()
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
        }
    }

    /** Its answer goes through a file: [OmLinux.runTool] only keeps the end of a long one. */
    private fun run(context: Context, output: File, arguments: List<String>, timeoutMs: Long): String = runBlocking {
        lock.withLock {
            // Without a shell in between, ending it ends all that it started.
            val command = "exec ${commandLine(arguments)} > ${output.path.escapeShellArg()}"
            var failure: IOException? = null
            try {
                withTimeout(timeoutMs) { OmLinux.runTool(context, command) }
            } catch (e: TimeoutCancellationException) {
                throw R2Exception(R2Exception.Reason.TIMEOUT, "It took more than ${timeoutMs / 60_000} minutes and was stopped")
            } catch (e: IOException) {
                failure = e
            }
            answer(output, failure)
        }
    }

    /** What it wrote. If it [failure]s, it may still say why in its own way. */
    internal fun answer(output: File, failure: IOException?): String {
        if (output.length() > MAX_OUTPUT) {
            throw R2Exception(R2Exception.Reason.TOO_BIG, "The answer is too big: ask for less, with a filter or a limit")
        }
        val text = runCatching { output.readText() }.getOrDefault("")
        if (failure != null && !text.trimStart().startsWith("{")) {
            throw R2Exception(R2Exception.Reason.FAILED, failure.message ?: failure.toString())
        }
        return text
    }
}

/**
 * One library, already where r2om can read it. All of it waits for the answer, some minutes with a
 * big library, and stops if the thread is interrupted. [run] gets the arguments and the most it can take, in ms.
 */
class R2Session(
    private val file: String,
    private val run: (List<String>, Long) -> String,
    private val onClose: () -> Unit
) : Closeable {
    @WorkerThread
    fun info(): SoInfo = R2Parser.info(run(listOf("info", file), SHORT_MS))

    @WorkerThread
    fun functions(filter: String? = null, limit: Int? = null): SoFunctions =
        R2Parser.functions(run(listOf("functions", file) + options(filter, limit), LONG_MS))

    @WorkerThread
    fun strings(filter: String? = null, limit: Int? = null): SoStrings =
        R2Parser.strings(run(listOf("strings", file) + options(filter, limit), LONG_MS))

    @WorkerThread
    fun disasm(target: String, lines: Int? = null): SoDisasm {
        val arguments = listOf("disasm", file, checked(target))
        return R2Parser.disasm(run(if (lines == null) arguments else arguments + listOf("--lines", positive(lines)), LONG_MS))
    }

    @WorkerThread
    fun decompile(target: String): SoDecompile = R2Parser.decompile(run(listOf("decompile", file, checked(target)), LONG_MS))

    @WorkerThread
    fun xrefs(target: String): SoXrefs = R2Parser.xrefs(run(listOf("xrefs", file, checked(target)), LONG_MS))

    override fun close() = onClose()

    private fun options(filter: String?, limit: Int?): List<String> {
        if (filter != null && !R2Bridge.isFilter(filter)) throw bad("The filter must be a short text of one line that does not begin with -")
        return (if (filter == null) emptyList() else listOf("--filter", filter)) + (if (limit == null) emptyList() else listOf("--limit", positive(limit)))
    }

    private fun checked(target: String): String =
        if (R2Bridge.isTarget(target)) target else throw bad("The target must be an address as 0x1a2b or the plain name of a symbol: for any other, use its address")

    private fun positive(value: Int): String = if (value > 0) value.toString() else throw bad("The number must be greater than 0")

    private fun bad(message: String) = R2Exception(R2Exception.Reason.BAD_ARGUMENT, message)

    private companion object {
        /** Also the first start of the Linux, that is slow in some phones. */
        const val SHORT_MS = 2 * 60_000L
        const val LONG_MS = 10 * 60_000L
    }
}
