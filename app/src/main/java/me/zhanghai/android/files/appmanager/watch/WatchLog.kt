/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.watch

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile

/**
 * What om-kernel has written about an app, read as it grows: the same action on the same thing is
 * one row that counts. Not thread safe: read and asked from one thread at a time.
 */
class WatchLog {
    enum class Group { FILES, NETWORK, PROCESSES, SERVICES }

    /** [kind] is the engine's name of the action; [detail] what goes with it (a mode, a new name…). */
    class Row(val group: Group, val kind: String, val text: String, val detail: String) {
        var count = 0L
        var lastNs = 0L
        /** Who did it last inside the app: the name of its thread. */
        var thread = ""
        internal var told = 0L

        fun copy() = Row(group, kind, text, detail).also {
            it.count = count
            it.lastNs = lastNs
            it.thread = thread
        }
    }

    private data class Key(val kind: String, val text: String, val detail: String)

    private val rows = LinkedHashMap<Key, Row>()
    private val partial = ByteArrayOutputStream()
    private var offset = 0L

    var isReady = false
        private set
    /** What this phone's kernel does not show. */
    var notSeen = emptyList<String>()
        private set
    var lost = 0L
        private set
    /** Why it ended (`time`, `size` or `asked`), or null while it goes on. */
    var ended: String? = null
        private set
    var error: String? = null
        private set
    /** More different things than are kept. */
    var isFull = false
        private set

    var hasServices = false
        private set

    fun clear() {
        hasServices = false
        rows.clear()
        partial.reset()
        offset = 0
        isReady = false
        notSeen = emptyList()
        lost = 0
        ended = null
        error = null
        isFull = false
    }

    /** Reads what is new, at most [limit] bytes. Returns whether there was something. */
    fun read(file: File, nowNs: Long, limit: Int = 4 shl 20): Boolean {
        val size = file.length()
        if (size < offset) clear()
        if (size <= offset) return false
        val bytes = ByteArray(minOf(size - offset, limit.toLong()).toInt())
        RandomAccessFile(file, "r").use {
            it.seek(offset)
            it.readFully(bytes)
        }
        offset += bytes.size
        var start = 0
        for (i in bytes.indices) {
            if (bytes[i] != '\n'.code.toByte()) continue
            partial.write(bytes, start, i - start)
            start = i + 1
            val line = partial.toString("UTF-8")
            partial.reset()
            // A line that cannot be read must not hide the others.
            runCatching { add(JSONObject(line), nowNs) }
        }
        partial.write(bytes, start, bytes.size - start)
        return true
    }

    private fun add(o: JSONObject, nowNs: Long) {
        if (o.has("error")) {
            error = o.getString("error")
            return
        }
        when (val kind = o.getString("kind")) {
            "ready" -> {
                val can = o.getJSONObject("can_see")
                notSeen = can.keys().asSequence().filter { !can.getJSONObject(it).getBoolean("seen") }.toList()
                isReady = true
            }
            "lost" -> lost += o.getLong("count")
            "end" -> ended = o.getString("why")
            "binder" -> row(Group.SERVICES, kind, o.getString("interface"), o.getInt("code").toString())?.let {
                // The total so far, which starts again if the kernel's table forgot it.
                val total = o.getLong("count")
                it.count += if (total >= it.told) total - it.told else total
                it.told = total
                it.lastNs = nowNs
            }
            else -> {
                val row = when (kind) {
                    "open" -> row(
                        Group.FILES, kind, o.getString("path"),
                        // Only to know what it is, which tells nothing to who reads the list.
                        when {
                            o.getBoolean("create") -> "create"
                            o.getString("mode") == "path" -> "read"
                            else -> o.getString("mode")
                        }
                    )
                    "delete", "delete_folder" -> row(Group.FILES, kind, o.getString("path"), "")
                    "create_folder" -> row(Group.FILES, kind, o.getString("path"), "")
                    "permissions" -> row(Group.FILES, kind, o.getString("path"), o.getString("permissions"))
                    "rename" -> row(Group.FILES, kind, o.getString("path"), o.getString("to"))
                    "connect", "send", "listen" -> address(kind, o)
                    // The server that a TLS connection asks for by its name, also when the DNS is private.
                    "tls_sni" -> row(Group.NETWORK, kind, o.getString("host"), "")
                    "run" -> row(Group.PROCESSES, kind, o.getString("path"), "")
                    "change_user" -> row(Group.PROCESSES, kind, o.getString("thread"), o.getLong("to_euid").toString())
                    "new_process", "exit" -> row(Group.PROCESSES, kind, o.getString("thread"), "")
                    else -> null
                } ?: return
                row.count++
                row.lastNs = o.getLong("ns")
                row.thread = o.getString("thread")
            }
        }
    }

    private fun address(kind: String, o: JSONObject): Row? {
        val address = o.optString("address")
        return when (o.getString("family")) {
            // Another program of the phone, not the network.
            "unix" -> if (address.isEmpty()) null else row(Group.SERVICES, kind, address, "")
            "ipv4" -> row(Group.NETWORK, kind, "$address:${o.getInt("port")}", "")
            "ipv6" -> {
                // An IPv4 address seen from an IPv6 socket.
                val v4 = address.removePrefix("::ffff:").takeIf { it != address && '.' in it }
                row(Group.NETWORK, kind, "${v4 ?: "[$address]"}:${o.getInt("port")}", "")
            }
            else -> null
        }
    }

    private fun row(group: Group, kind: String, text: String, detail: String): Row? {
        val key = Key(kind, text, detail)
        rows[key]?.let { return it }
        if (kind == "binder") hasServices = true
        if (rows.size >= MAX_ROWS) {
            isFull = true
            return null
        }
        return Row(group, kind, text, detail).also { rows[key] = it }
    }

    /** The latest first. Copies: they can be shown while this goes on reading. */
    fun rows(group: Group?, query: String): List<Row> =
        rows.values.filter {
            (group == null || it.group == group) &&
                (query.isEmpty() || it.text.contains(query, true) || it.detail.contains(query, true))
        }.sortedByDescending { it.lastNs }.map { it.copy() }

    val total: Long get() = rows.values.sumOf { it.count }

    companion object {
        const val MAX_ROWS = 20_000
    }
}
