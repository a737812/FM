/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * A program that can connect, with a key of its own: the phone only keeps what recognizes it, and
 * taking the key away from one leaves the others as they were.
 */
class McpClient(
    val id: String,
    val name: String,
    val keyHash: String,
    val access: Map<McpGroup, McpAccess>,
    val canUseRoot: Boolean,
    /** Whether what cannot be undone is asked on the phone each time. */
    val asksDestructive: Boolean = true
) {
    fun allows(tool: McpTool): Boolean =
        (access[tool.group] ?: McpAccess.NONE) >= tool.access && (canUseRoot || !tool.needsRoot)

    /** The same one, only to see. Root stays as it was: without changing anything, it only lets it see more. */
    fun strict() = McpClient(id, name, keyHash, STRICT, canUseRoot, true)

    val isStrict: Boolean get() = asksDestructive && STRICT.all { (group, value) -> (access[group] ?: McpAccess.NONE) == value }

    companion object {
        /** It sees everything and changes nothing. The terminal cannot only see. */
        val STRICT: Map<McpGroup, McpAccess> = McpGroup.entries.associateWith { if (it == McpGroup.TERMINAL) McpAccess.NONE else McpAccess.READ }

        private const val PREFIX = "om_"

        /** 256 bits: nobody guesses it by trying. */
        fun newKey(): String = PREFIX + hex(ByteArray(32).also { SecureRandom().nextBytes(it) })

        fun hash(key: String): String = hex(MessageDigest.getInstance("SHA-256").digest(key.toByteArray()))

        /** The one that [authorization] (the header of the request) belongs to. */
        fun find(clients: List<McpClient>, authorization: String?): McpClient? {
            val key = authorization?.takeIf { it.startsWith("Bearer ", true) }?.substring(7)?.trim() ?: return null
            val hash = hash(key).toByteArray()
            return clients.firstOrNull { MessageDigest.isEqual(it.keyHash.toByteArray(), hash) }
        }

        private fun hex(bytes: ByteArray): String = bytes.joinToString("") { "%02x".format(it) }
    }
}

/** Who can connect, and from where. */
class McpSettings(
    val clients: List<McpClient> = emptyList(),
    /** Also from the rest of the network, and not only from the phone and by USB. */
    val isOnNetwork: Boolean = false
) {
    /** With [client] instead of the one it was, or as a new one; [closesNetwork] leaves only the phone and USB. */
    fun with(client: McpClient, closesNetwork: Boolean = false) = McpSettings(
        if (clients.any { it.id == client.id }) clients.map { if (it.id == client.id) client else it } else clients + client,
        isOnNetwork && !closesNetwork
    )

    fun without(id: String) = McpSettings(clients.filterNot { it.id == id }, isOnNetwork)

    fun onNetwork(value: Boolean) = McpSettings(clients, value)

    fun toJson(): JSONObject {
        val list = JSONArray()
        for (c in clients) {
            val access = JSONObject()
            for ((group, value) in c.access) access.put(group.name, value.name)
            list.put(JSONObject().put("id", c.id).put("name", c.name).put("key", c.keyHash).put("access", access).put("root", c.canUseRoot).put("asks", c.asksDestructive))
        }
        return JSONObject().put("network", isOnNetwork).put("clients", list)
    }

    companion object {
        fun read(json: JSONObject) = McpSettings(
            json.getJSONArray("clients").let { list -> (0 until list.length()).map { client(list.getJSONObject(it)) } }, json.optBoolean("network")
        )

        private fun client(json: JSONObject): McpClient {
            val access = json.getJSONObject("access")
            return McpClient(
                json.getString("id"), json.getString("name"), json.getString("key"),
                McpGroup.entries.associateWith { group -> McpAccess.entries.firstOrNull { it.name == access.optString(group.name) } ?: McpAccess.NONE },
                json.getBoolean("root"), json.getBoolean("asks")
            )
        }
    }
}
