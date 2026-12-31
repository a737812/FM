/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.watch

import android.content.Context
import com.topjohnwu.superuser.Shell
import me.zhanghai.android.files.provider.root.LibSuFileServiceLauncher
import me.zhanghai.android.files.util.escapeShellArg
import org.json.JSONObject
import java.io.File

/**
 * Follows one app from inside the kernel with om-kernel (native/om-kernel, eBPF), as root. It only
 * looks. Of what goes over the network it tells the addresses, and the names that TLS sends in clear
 * at the beginning (SNI): nothing is decrypted or changed. The engine goes on by itself while the
 * person uses the other app, writing to a private file of ours, until it is stopped or reaches its
 * limits.
 */
object AppWatch {
    private const val LIBRARY_NAME = "libomkernel.so"
    private const val PREFS = "om_app_watch"
    const val MAX_MINUTES = 30
    private const val MAX_MB = 48

    class Session(val packageName: String, val uid: Int, val pid: Int, val startedAt: Long)

    private fun library(context: Context): File? =
        context.applicationInfo.nativeLibraryDir?.let { File(it, LIBRARY_NAME) }?.takeIf { it.isFile }

    /** Only the builds for 64 bits have the engine. */
    fun isSupported(context: Context): Boolean = library(context) != null

    fun file(context: Context): File = File(context.noBackupFilesDir, "om_app_watch.jsonl")

    /** The last one started, going on or not. */
    @Synchronized
    fun session(context: Context): Session? {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val packageName = prefs.getString("package", null) ?: return null
        return Session(packageName, prefs.getInt("uid", -1), prefs.getInt("pid", -1), prefs.getLong("started", 0))
    }

    /** Blocking. Asks for root the first time. */
    fun hasRoot(): Boolean = runCatching {
        LibSuFileServiceLauncher.initBuilder()
        Shell.cmd("id").exec().out.any { it.contains("uid=0") }
    }.getOrDefault(false)

    /** Blocking. Returns what went wrong, or null. */
    @Synchronized
    fun start(context: Context, packageName: String, uid: Int): String? {
        val library = library(context) ?: return ""
        // Never root: the list would be the whole phone's.
        if (uid <= 0) return ""
        stop(context)
        val file = file(context)
        file.delete()
        file.createNewFile()
        val result = Shell.cmd(
            "${library.path.escapeShellArg()} watch --uid $uid --seconds ${MAX_MINUTES * 60} " +
                "--max-mb $MAX_MB --out ${file.path.escapeShellArg()}"
        ).exec()
        val answer = result.out.firstNotNullOfOrNull { line -> runCatching { JSONObject(line) }.getOrNull() }
        val pid = answer?.optInt("pid") ?: 0
        if (pid <= 1) return answer?.optString("error").orEmpty().ifEmpty { (result.out + result.err).joinToString("\n") }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("package", packageName).putInt("uid", uid).putInt("pid", pid)
            .putLong("started", System.currentTimeMillis()).apply()
        return null
    }

    // Another program may have its number by now.
    private fun ifOurs(pid: Int, command: String) =
        "grep -q $LIBRARY_NAME /proc/$pid/cmdline 2>/dev/null && $command"

    /** Blocking. */
    fun isRunning(context: Context): Boolean {
        val pid = session(context)?.pid ?: return false
        // There is one only if there was root; after a restart of the app it has to be asked again.
        return pid > 1 && hasRoot() && Shell.cmd(ifOurs(pid, "true")).exec().isSuccess
    }

    /** Blocking: until it has written its last lines, or 3 seconds. */
    @Synchronized
    fun stop(context: Context) {
        val pid = session(context)?.pid ?: return
        if (pid <= 1 || !hasRoot()) return
        if (!Shell.cmd(ifOurs(pid, "kill $pid")).exec().isSuccess) return
        repeat(30) {
            if (!Shell.cmd(ifOurs(pid, "true")).exec().isSuccess) return
            Thread.sleep(100)
        }
    }

    /** What it saw is about the person: it does not stay when they are done with it. */
    @Synchronized
    fun forget(context: Context) {
        file(context).delete()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }
}
