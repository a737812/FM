/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import android.content.pm.PackageManager
import android.os.BatteryManager
import android.os.Build
import android.os.Environment
import android.os.StatFs
import android.os.SystemClock
import android.system.Os
import me.zhanghai.android.files.appmanager.PrivilegedCommand
import me.zhanghai.android.files.appmanager.running.RunningAppsLoader
import me.zhanghai.android.files.appmanager.settingsdb.SettingsDatabase
import me.zhanghai.android.files.appmanager.watch.AppWatch
import me.zhanghai.android.files.appmanager.watch.BinderNames
import me.zhanghai.android.files.appmanager.watch.WatchLog
import me.zhanghai.android.files.compat.waitForCompat
import me.zhanghai.android.files.filelist.ScriptRunnerHelper
import me.zhanghai.android.files.provider.root.DeadManProtectionManager
import me.zhanghai.android.files.provider.root.ShizukuManager
import me.zhanghai.android.files.terminal.TerminalExpansionManager
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Commands, processes, settings and what an app does inside, seen from the kernel. */
class SystemTools(private val context: Context) {
    private fun quote(text: String) = "'" + text.replace("'", "'\\''") + "'"

    val tools = listOf(
        McpTool(
            "shell_run", McpGroup.TERMINAL, McpAccess.CHANGE, "Run a command",
            "Runs a command in the terminal of OpenManager and returns what it writes. python3 is there too, and the tools of the installed plugins (without root). " +
                "With root, Dead Man and DFRoot go on protecting the system. It is stopped after the timeout.",
            McpSchema(
                McpSchema.Property("command", "string", "One or several lines for sh", true), McpSchema.Property("root", "boolean", "As root"),
                McpSchema.Property("folder", "string", "Where to run it, /storage/emulated/0 by default"),
                McpSchema.Property("timeout", "integer", "Seconds, 60 by default and at most 1800")
            ), isDestructive = true, summary = { (if (it.optBoolean("root")) "# " else "$ ") + it.optString("command") }
        ) { call -> shell(call) },
        McpTool(
            "device_info", McpGroup.SYSTEM, McpAccess.READ, "The phone", "Model, Android, kernel, memory, storage, battery and whether there is root or Shizuku.", McpSchema()
        ) { _ -> device() },
        McpTool(
            "process_list", McpGroup.SYSTEM, McpAccess.READ, "Processes",
            "What is running, with its memory and CPU. Without root or Shizuku, Android only shows some.",
            McpSchema(McpSchema.Property("query", "string", "Part of the name"), McpSchema.Property("limit", "integer", "100 by default")),
            summary = { it.optString("query") }
        ) { call ->
            val query = call.stringOrNull("query").orEmpty()
            val all = RunningAppsLoader.loadRunningProcesses(context)
                .filter { it.processName.contains(query, true) || it.label.contains(query, true) || it.cmdline.contains(query, true) }
                .sortedByDescending { it.memoryBytes }
            val list = JSONArray()
            for (p in all.take(call.int("limit", 100).coerceIn(1, 1000))) {
                list.put(
                    JSONObject().put("pid", p.pid).put("name", p.processName).put("user", p.user).put("uid", p.uid).put("memory", p.memoryBytes)
                        .put("cpu", p.cpuPercent.toDouble()).put("threads", p.threadCount).apply { if (p.cmdline.isNotEmpty() && p.cmdline != p.processName) put("command", p.cmdline.take(300)) }
                )
            }
            McpResult.json(JSONObject().put("total", all.size).put("processes", list))
        },
        McpTool(
            "process_kill", McpGroup.SYSTEM, McpAccess.CHANGE, "End a process", "Ends a process at once. For an app, app_control with force_stop is better.",
            McpSchema(McpSchema.Property("pid", "integer", "Its number", true)), isDestructive = true, needsRoot = true, summary = { "PID ${it.optString("pid")}" }
        ) { call ->
            val pid = call.int("pid", 0)
            if (pid <= 1 || pid == android.os.Process.myPid()) throw McpToolException("Not that one")
            if (RunningAppsLoader.killProcess(pid)) McpResult.text("Ended") else McpResult.error("Android did not let it")
        },
        McpTool(
            "setting_list", McpGroup.SYSTEM, McpAccess.READ, "Android settings", "The values in Android's settings tables. Without root or Shizuku, only what any app can read.",
            McpSchema(NAMESPACE, McpSchema.Property("query", "string", "Part of the name")), summary = { "${it.optString("table")} ${it.optString("query")}" }
        ) { call ->
            val query = call.stringOrNull("query").orEmpty()
            val json = JSONObject()
            for (row in SettingsDatabase(context).list(call.string("table"))) if (row.name.contains(query, true)) json.put(row.name, row.value ?: JSONObject.NULL)
            McpResult.json(json)
        },
        McpTool(
            "setting_write", McpGroup.SYSTEM, McpAccess.CHANGE, "Change an Android setting",
            "Writes a value in Android's settings tables, or removes it. OpenManager keeps the original, and the person can put it back.",
            McpSchema(NAMESPACE, McpSchema.Property("name", "string", "The setting", true), McpSchema.Property("value", "string", "Its new value; without it, it is removed")),
            isDestructive = true, needsRoot = true, summary = { "${it.optString("table")}/${it.optString("name")} = ${it.optString("value", "—")}" }
        ) { call ->
            val database = SettingsDatabase(context)
            if (!database.canWrite) throw McpToolException("It needs root or Shizuku")
            database.write(call.string("table"), call.string("name"), call.stringOrNull("value"))?.let { throw McpToolException(it.ifEmpty { "Android did not keep the value" }) }
            McpResult.text("Changed")
        },
        McpTool(
            "log_read", McpGroup.SYSTEM, McpAccess.READ, "Log of Android", "The last lines of logcat, all or of one app.",
            McpSchema(
                McpSchema.Property("lines", "integer", "How many, 300 by default"), McpSchema.Property("package", "string", "Only of this app, that must be running"),
                McpSchema.Property("level", "string", "From this one on: V by default", values = listOf("V", "D", "I", "W", "E", "F")),
                McpSchema.Property("query", "string", "Only the lines with this text")
            ), needsRoot = true, summary = { it.optString("package") + " " + it.optString("query") }
        ) { call ->
            var command = "logcat -d -v time '*:${call.stringOrNull("level") ?: "V"}'"
            call.stringOrNull("package")?.let {
                val pids = privileged("pidof ${quote(it)}").trim().split(Regex("\\s+")).filter { pid -> pid.isNotEmpty() }
                if (pids.isEmpty()) throw McpToolException("$it is not running")
                command += " | grep -E '\\( *(${pids.joinToString("|")})\\):'"
            }
            call.stringOrNull("query")?.let { command += " | grep -i -F -- ${quote(it)}" }
            McpResult.text(privileged("$command | tail -n ${call.int("lines", 300).coerceIn(1, 3000)}").takeLast(McpResult.MAX_TEXT).ifBlank { "Nothing" })
        },
        McpTool(
            "screen_capture", McpGroup.SYSTEM, McpAccess.READ, "See the screen", "A picture of what is on the screen of the phone now.", McpSchema(), needsRoot = true
        ) { _ ->
            val file = File(context.externalCacheDir ?: context.cacheDir, "mcp_screen_${System.nanoTime()}.png")
            try {
                privileged("screencap -p ${quote(file.path)} && chmod 644 ${quote(file.path)}")
                if (file.length() == 0L) throw McpToolException("Android did not let the screen be captured")
                McpImages.read(file.readBytes())
            } finally {
                if (!file.delete() && file.exists()) runCatching { privileged("rm -f ${quote(file.path)}") }
            }
        },
        McpTool(
            "app_watch_start", McpGroup.KERNEL, McpAccess.READ, "Follow an app from the kernel",
            "Begins to follow an app with eBPF, as root: the files it opens, changes and deletes, its connections, the programs it runs and the calls to the services of Android. " +
                "Also the name of the server that each TLS connection asks for (tls_sni), that goes in clear even with private DNS: nothing is decrypted. " +
                "It does not touch the app and hardly slows it. Then use the app (app_control open) and read with app_watch_read. One at a time, ${AppWatch.MAX_MINUTES} minutes at most.",
            McpSchema(McpSchema.Property("package", "string", "The app", true)), needsRoot = true, summary = { it.optString("package") }
        ) { call ->
            if (!AppWatch.isSupported(context)) throw McpToolException("This version of OpenManager for 32 bits does not have the engine")
            if (!AppWatch.hasRoot()) throw McpToolException("It needs root")
            val name = call.string("package")
            val uid = try {
                context.packageManager.getApplicationInfo(name, 0).uid
            } catch (e: PackageManager.NameNotFoundException) {
                throw McpToolException("There is no app $name")
            }
            AppWatch.start(context, name, uid)?.let { throw McpToolException(it.ifEmpty { "It cannot be followed" }) }
            synchronized(log) { log.clear() }
            McpResult.text("Following $name. Now use it." + waitReady(call))
        },
        McpTool(
            "app_watch_read", McpGroup.KERNEL, McpAccess.READ, "What the app did",
            "What was seen since app_watch_start, the latest first: each different thing once, with how many times. " +
                "In network, tls_sni has the names of the servers.",
            McpSchema(
                McpSchema.Property("kind", "string", "Only this", values = listOf("files", "network", "processes", "services")),
                McpSchema.Property("query", "string", "Only what has this text"), McpSchema.Property("limit", "integer", "200 by default")
            ), needsRoot = true, summary = { it.optString("kind") + " " + it.optString("query") }
        ) { call -> watched(call) },
        McpTool(
            "app_watch_stop", McpGroup.KERNEL, McpAccess.READ, "Stop following", "Ends app_watch_start. What was seen can still be read, unless forget is set.",
            McpSchema(McpSchema.Property("forget", "boolean", "Delete what was seen")), needsRoot = true
        ) { call ->
            AppWatch.stop(context)
            if (call.boolean("forget")) {
                AppWatch.forget(context)
                synchronized(log) { log.clear() }
            }
            McpResult.text("Stopped")
        }
    )

    private val log = WatchLog()

    /** It first tries each of its probes, and what is done meanwhile is not seen. */
    private fun waitReady(call: McpCall): String {
        val file = AppWatch.file(context)
        val from = SystemClock.elapsedRealtime()
        var isReady = false
        try {
            while (!isReady) {
                val seconds = (SystemClock.elapsedRealtime() - from) / 1000.0
                if (seconds > 60) throw McpToolException("The kernel did not answer in a minute")
                Thread.sleep(200)
                synchronized(log) {
                    while (log.read(file, System.nanoTime())) Unit
                    log.error?.let { throw McpToolException("The kernel of this phone cannot do it: $it") }
                    if (log.ended != null || !log.isReady && seconds > 5 && !AppWatch.isRunning(context)) throw McpToolException("It ended at once")
                    isReady = log.isReady
                }
                call.progress(seconds, null, "Trying the probes")
            }
        } finally {
            if (!isReady) AppWatch.stop(context)
        }
        return synchronized(log) { if (log.notSeen.isEmpty()) "" else " This kernel does not show: ${log.notSeen.joinToString()}" }
    }

    private fun watched(call: McpCall): McpResult {
        val session = AppWatch.session(context) ?: throw McpToolException("Nothing is being followed: use app_watch_start")
        val group = call.stringOrNull("kind")?.let { WatchLog.Group.valueOf(it.uppercase()) }
        return synchronized(log) {
            val file = AppWatch.file(context)
            while (log.read(file, System.nanoTime())) if (Thread.interrupted()) throw InterruptedException()
            log.error?.let { throw McpToolException("The kernel of this phone cannot do it: $it") }
            if (log.hasServices) BinderNames.load()
            val rows = log.rows(group, call.stringOrNull("query").orEmpty())
            val list = JSONArray()
            for (row in rows.take(call.int("limit", 200).coerceIn(1, 2000))) {
                val json = JSONObject().put("kind", row.kind)
                val code = if (row.kind == "binder") row.detail.toIntOrNull() else null
                json.put("what", if (code != null) "${row.text}.${BinderNames.method(row.text, code) ?: "#$code"}" else row.text)
                if (code == null && row.detail.isNotEmpty()) json.put("detail", row.detail)
                list.put(json.put("times", row.count).put("thread", row.thread))
            }
            McpResult.json(
                JSONObject().put("package", session.packageName).put("isGoing", log.ended == null && AppWatch.isRunning(context)).put("different", rows.size)
                    .put("seen", list).apply {
                        if (log.notSeen.isNotEmpty()) put("notSeenByThisKernel", JSONArray(log.notSeen))
                        if (log.lost > 0) put("lost", log.lost)
                    }
            )
        }
    }

    private fun privileged(command: String): String {
        val result = PrivilegedCommand.run(command)
        if (result.via == PrivilegedCommand.Via.NONE) throw McpToolException("It needs root or Shizuku, and OpenManager has none of them now")
        return result.output
    }

    private fun shell(call: McpCall): McpResult {
        val isRoot = call.boolean("root")
        if (isRoot && !call.client.canUseRoot) throw McpToolException("This program is not allowed to use root")
        if (isRoot && !AppWatch.hasRoot()) throw McpToolException("There is no root")
        val seconds = call.long("timeout", 60).coerceIn(1, 1800)
        val id = System.nanoTime()
        val script = File(context.filesDir, "mcp_$id.sh")
        val pid = File(context.cacheDir, "mcp_$id.pid")
        try {
            script.writeText(call.string("command") + "\n")
            val command = if (isRoot) {
                ScriptRunnerHelper.rootScriptCommand(
                    context, script.path, "/system/bin/sh", DeadManProtectionManager.isDeadManProtectionActive(context),
                    DeadManProtectionManager.isDfrootProtectionActive(context), null
                )
            } else ". ${quote(script.path)}"
            val config = TerminalExpansionManager.prepareLaunchConfig(
                context, forceRoot = isRoot, overrideCwd = call.stringOrNull("folder") ?: Environment.getExternalStorageDirectory().path,
                initialCommand = "echo \$\$ > ${quote(pid.path)}; $command"
            )
            val process = ProcessBuilder(listOf(config.executable) + config.args.drop(1)).apply {
                directory(File(config.cwd))
                environment().apply {
                    clear()
                    for (line in config.env) put(line.substringBefore('='), line.substringAfter('='))
                }
                redirectErrorStream(true)
            }.start()
            // The end is what tells most: of a long one, its middle is what is left out.
            val start = StringBuilder()
            val end = ArrayDeque<String>()
            var endSize = 0
            var cut = 0L
            val reader = thread(name = "om-mcp-shell") {
                runCatching {
                    process.inputStream.bufferedReader().forEachLine { line ->
                        synchronized(end) {
                            if (start.length + line.length < McpResult.MAX_TEXT / 2 && end.isEmpty()) start.append(line).append('\n') else {
                                val part = line.take(McpResult.MAX_TEXT / 2)
                                end.addLast(part)
                                endSize += part.length + 1
                                while (endSize > McpResult.MAX_TEXT / 2) {
                                    endSize -= end.removeFirst().length + 1
                                    cut++
                                }
                            }
                        }
                    }
                }
            }
            var isEnded = false
            try {
                process.outputStream.close()
                val until = SystemClock.elapsedRealtime() + seconds * 1000
                while (!isEnded && SystemClock.elapsedRealtime() < until) {
                    isEnded = process.waitForCompat(1, TimeUnit.SECONDS)
                    synchronized(end) { call.progress((seconds * 1000 - (until - SystemClock.elapsedRealtime())) / 1000.0, null, end.lastOrNull()?.take(200)) }
                }
            } finally {
                if (!isEnded) {
                    kill(pid, isRoot)
                    process.destroy()
                }
            }
            // Something left in the background can keep the output open.
            reader.join(1500)
            val text = synchronized(end) {
                buildString {
                    append(start)
                    if (cut > 0) append("[… $cut lines …]\n")
                    for (line in end) append(line).append('\n')
                    append(if (isEnded) "[exit ${process.exitValue()}]" else "[stopped after $seconds seconds]")
                }
            }
            return if (isEnded && process.exitValue() == 0) McpResult.text(text) else McpResult.error(text)
        } finally {
            script.delete()
            pid.delete()
        }
    }

    /** With all that it started. */
    private fun kill(pid: File, isRoot: Boolean) {
        val number = runCatching { pid.readText().trim().toInt() }.getOrNull() ?: return
        val script = "k() { for c in \$(pgrep -P \$1); do k \$c; done; kill -9 \$1; }; k $number"
        runCatching { ProcessBuilder(if (isRoot) listOf("su", "-c", script) else listOf("/system/bin/sh", "-c", script)).start().waitForCompat(3, TimeUnit.SECONDS) }
    }

    private fun device(): McpResult {
        val memory = HashMap<String, Long>()
        runCatching {
            File("/proc/meminfo").forEachLine { line -> memory[line.substringBefore(':')] = line.filter { it.isDigit() }.toLongOrNull() ?: 0 }
        }
        val storage = StatFs(Environment.getExternalStorageDirectory().path)
        val battery = context.getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val kernel = Os.uname()
        return McpResult.json(
            JSONObject().put("model", "${Build.MANUFACTURER} ${Build.MODEL}").put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
                .put("securityPatch", Build.VERSION.SECURITY_PATCH).put("build", Build.DISPLAY).put("cpu", JSONArray(Build.SUPPORTED_ABIS))
                .put("kernel", "${kernel.release} ${kernel.machine}").put("memoryTotal", (memory["MemTotal"] ?: 0) * 1024).put("memoryAvailable", (memory["MemAvailable"] ?: 0) * 1024)
                .put("storageTotal", storage.totalBytes).put("storageFree", storage.availableBytes)
                .put("battery", battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)).put("uptimeSeconds", SystemClock.elapsedRealtime() / 1000)
                .put("hasRoot", AppWatch.hasRoot()).put("hasShizuku", ShizukuManager.ready())
                .put("isDeadManOn", DeadManProtectionManager.isDeadManProtectionActive(context)).put("isDfrootOn", DeadManProtectionManager.isDfrootProtectionActive(context))
        )
    }

    companion object {
        private val NAMESPACE = McpSchema.Property("table", "string", "Which table", true, listOf("system", "secure", "global"))
    }
}
