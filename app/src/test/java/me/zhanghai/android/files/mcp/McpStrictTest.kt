/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class McpStrictTest {
    /** One that can do everything, without being asked, and from the Wi-Fi. */
    private val open = McpClient("a", "Claude", "hash", McpGroup.entries.associateWith { McpAccess.CHANGE }, canUseRoot = true, asksDestructive = false)
    private val other = McpClient("b", "Other", "hash2", mapOf(McpGroup.FILES to McpAccess.CHANGE), canUseRoot = false)
    private val before = McpSettings(listOf(open, other), true)

    @Test
    fun `strict only sees, asks and stays in the phone`() {
        val after = before.with(open.strict(), closesNetwork = true)
        val client = after.clients.first()
        for (group in McpGroup.entries) assertEquals(group.name, if (group == McpGroup.TERMINAL) McpAccess.NONE else McpAccess.READ, client.access[group])
        assertTrue(client.asksDestructive)
        assertFalse(after.isOnNetwork)
        assertTrue(client.isStrict)
        assertFalse(open.isStrict)
        // Its key is still good, and the others are as they were.
        assertEquals("a Claude hash true", "${client.id} ${client.name} ${client.keyHash} ${client.canUseRoot}")
        assertEquals(listOf("a", "b"), after.clients.map { it.id })
        assertTrue(other === after.clients[1])
        assertFalse(open.copyOfRoot(false).strict().canUseRoot)
    }

    private fun McpClient.copyOfRoot(value: Boolean) = McpClient(id, name, keyHash, access, value, asksDestructive)

    @Test
    fun `strict is offered nothing that changes`() {
        val all = McpGroup.entries.flatMap { group ->
            listOf(McpAccess.READ, McpAccess.CHANGE).flatMap { access ->
                listOf(false, true).map { needsRoot -> McpTool("${group}_${access}_$needsRoot", group, access, "", "", McpSchema(), needsRoot = needsRoot) { McpResult.text("") } }
            }
        }
        fun offered(client: McpClient): List<String> {
            val protocol = McpProtocol("1", "", all, emptyList(), { _, _, _ -> true }) { _, _, _, _ -> }
            val list = protocol.handle("""{"jsonrpc":"2.0","id":1,"method":"tools/list"}""", { null }, client).body!!.getJSONObject("result").getJSONArray("tools")
            return (0 until list.length()).map { list.getJSONObject(it) }.onEach { assertTrue(it.getJSONObject("annotations").getBoolean("readOnlyHint")) }.map { it.getString("name") }
        }
        val expected = all.filter { it.access == McpAccess.READ && it.group != McpGroup.TERMINAL }
        assertEquals(expected.map { it.name }, offered(open.strict()))
        assertEquals(expected.filter { !it.needsRoot }.map { it.name }, offered(open.copyOfRoot(false).strict()))
    }

    @Test
    fun `it is kept as before, and a change ends it`() {
        val saved = McpSettings.read(JSONObject(before.with(open.strict(), true).toJson().toString()))
        assertFalse(saved.isOnNetwork)
        assertTrue(saved.clients[0].isStrict)
        assertEquals(McpAccess.CHANGE, saved.clients[1].access[McpGroup.FILES])
        assertEquals(McpAccess.NONE, saved.clients[1].access[McpGroup.MEMORY])

        val strict = open.strict()
        assertFalse(McpClient("a", "", "", strict.access + (McpGroup.FILES to McpAccess.CHANGE), true).isStrict)
        assertFalse(McpClient("a", "", "", strict.access, true, asksDestructive = false).isStrict)
        // Only the button closes the Wi-Fi.
        assertTrue(before.with(other).isOnNetwork)
        assertEquals(listOf("b"), before.without("a").clients.map { it.id })
        assertFalse(before.onNetwork(false).isOnNetwork)
        assertFalse(McpSettings().with(open).isOnNetwork)
    }
}
