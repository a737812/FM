/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONObject

/** A text of the documentation, that the client reads from the phone itself: a resource of MCP. */
class McpDoc(val uri: String, private val name: String, private val title: String, private val description: String, private val text: String) {
    fun toJson(): JSONObject = JSONObject().put("uri", uri).put("name", name).put("title", title).put("description", description)
        .put("mimeType", MIME_TYPE).put("size", text.toByteArray().size)

    fun toContent(): JSONObject = JSONObject().put("uri", uri).put("mimeType", MIME_TYPE).put("text", text)

    companion object {
        private const val MIME_TYPE = "text/markdown"
        const val GUIDE = "openmanager://docs/mcp"
        const val SKILL = "openmanager://docs/skill"

        /** The same files as in GitHub: tools/mcp/check.py says if they are not. */
        val ALL = listOf(
            McpDoc(GUIDE, "MCP.md", "OpenManager MCP guide", "What the tools do, the permissions they need, their limits, their errors and examples", McpDocTexts.GUIDE),
            McpDoc(SKILL, "SKILL.md", "Operating OpenManager safely", "How to work with this phone, step by step: look first, ask before what cannot be undone", McpDocTexts.SKILL)
        )
    }
}
