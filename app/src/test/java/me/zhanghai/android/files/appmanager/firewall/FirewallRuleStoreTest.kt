/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class FirewallRuleStoreTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val self = 10123
    private val brave = 10180
    private val game = 10147

    private fun ints(json: JSONObject, name: String): List<Int> = json.getJSONArray(name).let { array ->
        (0 until array.length()).map { array.getInt(it) }
    }

    private fun strings(array: JSONArray) = (0 until array.length()).map { array.getString(it) }

    @Test
    fun isOffAndSafeUntilSomeoneTurnsItOn() {
        val state = FirewallRuleStore(folder.root).load()
        assertFalse(state.enabled)
        assertEquals(FirewallMode.DENYLIST, state.mode)
        assertTrue(state.allowEssentialSystem)
        assertTrue(state.killOnBlock)
        assertTrue(state.rules.isEmpty())
    }

    @Test
    fun whatIsSavedComesBackTheSame() {
        val state = FirewallState(
            enabled = true, mode = FirewallMode.ALLOWLIST, allowEssentialSystem = false, killOnBlock = false, logConnections = true
        )
            .withAllowed(brave, "com.brave.browser", NetworkKind.entries, true)
            .copy(mode = FirewallMode.DENYLIST)
            .withAllowed(game, "com.game", listOf(NetworkKind.MOBILE), false)
        FirewallRuleStore(folder.root).save(state)
        assertEquals(state, FirewallRuleStore(folder.root).load())
        assertEquals(listOf(FirewallRuleStore.RULES_FILE), folder.root.list()!!.toList())
    }

    @Test
    fun aDamagedFileOrAnUnfinishedOneIsNotACrash() {
        val store = FirewallRuleStore(folder.root)
        store.save(FirewallState(enabled = true))
        File(folder.root, FirewallRuleStore.RULES_FILE + ".tmp").writeText("{\"enabled\":fal")
        assertTrue(store.load().enabled)
        File(folder.root, FirewallRuleStore.RULES_FILE).writeText("{\"enabled\":tr")
        assertEquals(FirewallState(), store.load())
        File(folder.root, FirewallRuleStore.TRAFFIC_FILE).writeText("{\"snapshots\":[{\"t\":1}]}")
        assertTrue(store.loadTraffic().snapshots.isEmpty())
        File(folder.root, FirewallRuleStore.EVENTS_FILE).writeText("{\"events\":[{\"ti")
        assertTrue(store.loadEvents().events().isEmpty())
    }

    @Test
    fun theLastEventsAreKeptApartFromTheRules() {
        val store = FirewallRuleStore(folder.root)
        store.save(FirewallState(enabled = true))
        val event = FirewallEvent(1_700_000_000_000, game, true, "udp", "1.1.1.1:443", "wlan0")
        store.saveEvents(FirewallEventLog().apply { add(event) })
        assertEquals(listOf(event), FirewallRuleStore(folder.root).loadEvents().events())
        assertTrue(store.load().enabled)
    }

    @Test
    fun wifiAndMobileAreChosenApart() {
        val state = FirewallState().withAllowed(game, "com.game", listOf(NetworkKind.MOBILE), false)
        assertTrue(state.isAllowed(game, NetworkKind.WIFI, self))
        assertFalse(state.isAllowed(game, NetworkKind.MOBILE, self))
        val policy = FirewallPolicy.of(state, self).toJson()
        assertEquals(emptyList<Int>(), ints(policy, "wifi_blocked"))
        assertEquals(listOf(game), ints(policy, "mobile_blocked"))
        assertEquals(false to "", policy.getBoolean("log_connections") to policy.getString("blocked_cidrs_file"))
        val whole = FirewallPolicy.of(state.copy(logConnections = true), self, "/data/active_cidrs.txt").toJson()
        assertEquals(true to "/data/active_cidrs.txt", whole.getBoolean("log_connections") to whole.getString("blocked_cidrs_file"))
        // Without anything chosen there is no rule left.
        assertTrue(state.withAllowed(game, "com.game", listOf(NetworkKind.MOBILE), true).rules.isEmpty())
    }

    @Test
    fun everythingBlockedExceptBrave() {
        val state = FirewallState(enabled = true, mode = FirewallMode.ALLOWLIST)
            .withAllowed(brave, "com.brave.browser", NetworkKind.entries, true)
        assertTrue(state.isAllowed(brave, NetworkKind.WIFI, self))
        assertTrue(state.isAllowed(brave, NetworkKind.MOBILE, self))
        assertFalse(state.isAllowed(game, NetworkKind.WIFI, self))
        assertFalse(state.isAllowed(game, NetworkKind.MOBILE, self))
        val policy = FirewallPolicy.of(state, self).toJson()
        assertEquals("allowlist", policy.getString("mode"))
        assertEquals(self, policy.getInt("self_uid"))
        assertTrue(policy.getBoolean("allow_essential"))
        assertEquals(listOf(brave), ints(policy, "wifi_allowed"))
        assertEquals(listOf(brave), ints(policy, "mobile_allowed"))
        assertEquals(emptyList<Int>(), ints(policy, "wifi_blocked"))
        assertEquals(emptyList<Int>(), ints(policy, "mobile_blocked"))
        assertEquals(listOf("wlan+"), strings(policy.getJSONArray("wifi_ifaces")))
        assertEquals(listOf("rmnet+", "ccmni+", "wwan+", "pdp+"), strings(policy.getJSONArray("mobile_ifaces")))
        assertEquals(
            setOf(
                "mode", "allow_essential", "self_uid", "wifi_blocked", "mobile_blocked",
                "wifi_allowed", "mobile_allowed", "wifi_ifaces", "mobile_ifaces",
                "log_connections", "blocked_cidrs_file"
            ),
            policy.keys().asSequence().toSet()
        )
    }

    @Test
    fun eachModeKeepsItsOwnChoices() {
        val denied = FirewallState().withAllowed(game, "com.game", NetworkKind.entries, false)
        val allowed = denied.copy(mode = FirewallMode.ALLOWLIST).withAllowed(brave, "com.brave.browser", NetworkKind.entries, true)
        assertEquals(setOf(brave), allowed.chosenUids(self))
        val back = allowed.copy(mode = FirewallMode.DENYLIST)
        assertEquals(setOf(game), back.chosenUids(self))
        assertFalse(back.isAllowed(game, NetworkKind.WIFI, self))
        assertTrue(back.isAllowed(brave, NetworkKind.WIFI, self))
        assertEquals(emptyList<Int>(), ints(FirewallPolicy.of(back, self).toJson(), "wifi_allowed"))
    }

    @Test
    fun neitherAndroidNorOpenManagerAreBlocked() {
        val state = FirewallState()
            .withAllowed(mapOf(1000 to "android", 1010073 to "", self to "com.y.om", game to "com.game"), NetworkKind.entries, false)
        assertTrue(state.isAllowed(1000, NetworkKind.WIFI, self))
        assertTrue(state.isAllowed(self, NetworkKind.WIFI, self))
        assertEquals(listOf(game, 1010073), FirewallPolicy.of(state, self).wifiBlocked)
        val allowlist = state.copy(mode = FirewallMode.ALLOWLIST)
        assertTrue(allowlist.isAllowed(0, NetworkKind.MOBILE, self))
        assertTrue(allowlist.isAllowed(self, NetworkKind.MOBILE, self))
        // Android can be blocked if that is asked for; OpenManager cannot.
        val all = state.copy(allowEssentialSystem = false)
        assertFalse(all.isAllowed(1000, NetworkKind.WIFI, self))
        assertTrue(all.isAllowed(self, NetworkKind.WIFI, self))
        assertEquals(listOf(1000, game, 1010073), FirewallPolicy.of(all, self).wifiBlocked)
        // The services of Android for a second person of the phone are also essential.
        assertTrue(FirewallState.isEssential(1001073))
        assertFalse(FirewallState.isEssential(1010073))
    }

    @Test
    fun theRulesFollowTheAppAndNotItsNumber() {
        val state = FirewallState().withAllowed(mapOf(game to "com.game", brave to "com.brave.browser"), NetworkKind.entries, false)
        // The game was installed again, and its old number is now of another app; Brave is gone.
        val new = state.reconciled(mapOf("com.game" to 10200, "com.other" to game))
        assertEquals(setOf(10200), new.rules.keys)
        val same = mapOf("com.game" to game, "com.brave.browser" to brave)
        assertTrue(state === state.reconciled(same))
    }

    @Test
    fun theScriptRefusesOnlyWhatIsChosen() {
        val denied = FirewallState().withAllowed(game, "com.game", listOf(NetworkKind.WIFI), false)
        val rules = FirewallScripts.rules(FirewallPolicy.of(denied, self), "REJECT")
        assertEquals(listOf("-A omfw_sh_w -m owner --uid-owner $game -j REJECT"), rules.filter { it.endsWith("REJECT") })
        assertTrue(rules.indexOf("-A omfw_sh_w -m owner --uid-owner $self -j RETURN") < rules.indexOfFirst { it.endsWith("REJECT") })

        val allowed = FirewallState(mode = FirewallMode.ALLOWLIST).withAllowed(brave, "com.brave.browser", NetworkKind.entries, true)
        val strict = FirewallScripts.rules(FirewallPolicy.of(allowed, self), "REJECT")
        for (chain in listOf("omfw_sh_w", "omfw_sh_m")) {
            val own = strict.filter { it.startsWith("-A $chain ") }
            assertEquals(
                listOf("$self -j RETURN", "0-9999 -j RETURN", "$brave -j RETURN", "0-4294967294 -j REJECT"),
                own.map { it.substringAfter("--uid-owner ") }
            )
        }
        assertEquals("*filter", strict.first())
        assertEquals("COMMIT", strict.last())
    }

    @Test
    fun onlyRealAddressesGetIntoACommand() {
        val good = LiveSocket("tcp6", "ESTABLISHED", game, "[fe80::1]:5000", "[2606:4700::1111]:443", 1)
        assertEquals("ss -K -n -t src '[fe80::1]:5000' dst '[2606:4700::1111]:443' >/dev/null 2>&1", FirewallScripts.kill(listOf(good)))
        assertNull(FirewallScripts.kill(listOf(good.copy(remote = "1.1.1.1:443'; reboot; '"))))
    }
}
