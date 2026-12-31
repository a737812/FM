/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import android.content.Context
import android.util.AtomicFile
import me.zhanghai.android.files.extensions.OmPluginService
import org.json.JSONObject
import java.io.File

/** What is kept between one time and the next: who can connect, and what they did. */
class McpStore private constructor(context: Context) {
    // Not in the backups of the phone: a key is of this phone only.
    private val file = AtomicFile(File(context.noBackupFilesDir, "om_mcp.json"))
    private val logFile = File(context.noBackupFilesDir, "om_mcp_log.jsonl")

    class Entry(val time: Long, val client: String, val tool: String, val summary: String, val outcome: McpProtocol.Outcome)

    @Volatile
    private var settings = runCatching { McpSettings.read(JSONObject(String(file.readFully()))) }.getOrNull() ?: McpSettings()
    val clients: List<McpClient> get() = settings.clients
    val isOnNetwork: Boolean get() = settings.isOnNetwork

    @Synchronized
    private fun save(new: McpSettings) {
        settings = new
        val stream = file.startWrite()
        try {
            stream.write(new.toJson().toString().toByteArray())
            file.finishWrite(stream)
        } catch (e: Exception) {
            file.failWrite(stream)
            throw e
        }
    }

    @Synchronized
    fun put(client: McpClient, closesNetwork: Boolean = false) = save(settings.with(client, closesNetwork))

    @Synchronized
    fun remove(id: String) = save(settings.without(id))

    @Synchronized
    fun setOnNetwork(value: Boolean) = save(settings.onNetwork(value))

    /** How many times the list of what was done has changed. */
    @Volatile
    var changes = 0
        private set

    @Synchronized
    fun add(entry: Entry) {
        changes++
        runCatching {
            if (logFile.length() > MAX_LOG) {
                val lines = logFile.readLines()
                logFile.writeText(lines.drop(lines.size / 2).joinToString("") { it + "\n" })
            }
            logFile.appendText(
                JSONObject().put("time", entry.time).put("client", entry.client).put("tool", entry.tool).put("summary", entry.summary.take(2000)).put("outcome", entry.outcome.name).toString() + "\n"
            )
        }
    }

    /** The latest first. */
    @Synchronized
    fun log(limit: Int): List<Entry> = runCatching {
        logFile.readLines().takeLast(limit).asReversed().mapNotNull { line ->
            runCatching {
                val json = JSONObject(line)
                Entry(json.getLong("time"), json.getString("client"), json.getString("tool"), json.getString("summary"), McpProtocol.Outcome.valueOf(json.getString("outcome")))
            }.getOrNull()
        }
    }.getOrDefault(emptyList())

    @Synchronized
    fun clearLog() {
        changes++
        logFile.delete()
    }

    companion object {
        private const val MAX_LOG = 512 * 1024L
        const val PLUGIN_ID = "org.openmanager.mcp"

        private var instance: McpStore? = null

        @Synchronized
        fun get(context: Context): McpStore = instance ?: McpStore(context.applicationContext).also { instance = it }

        fun isRunning(): Boolean = OmPluginService.status.value?.let { it.pluginId == PLUGIN_ID && it.isRunning } == true
    }
}
