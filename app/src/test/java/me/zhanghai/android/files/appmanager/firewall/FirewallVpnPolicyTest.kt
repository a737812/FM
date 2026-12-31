/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.junit.Assert.assertEquals
import org.junit.Test

class FirewallVpnPolicyTest {
    private val self = 10123
    private val apps = listOf(
        FirewallVpnPolicy.App("com.y.om", self),
        FirewallVpnPolicy.App("android", 1000),
        FirewallVpnPolicy.App("com.brave.browser", 10180),
        FirewallVpnPolicy.App("com.game", 10147),
        FirewallVpnPolicy.App("com.game.helper", 10147),
        FirewallVpnPolicy.App("com.mail", 10150)
    )

    private fun blocked(state: FirewallState, kind: NetworkKind?) =
        FirewallVpnPolicy.blockedPackages(state, apps, kind, "com.y.om", self)

    @Test
    fun onlyTheBlockedAppsGoIn() {
        val state = FirewallState(enabled = true).withAllowed(10147, "com.game", NetworkKind.entries, false)
        // Both apps have the same UID, and Android cannot tell their network apart.
        assertEquals(setOf("com.game", "com.game.helper"), blocked(state, NetworkKind.WIFI))
    }

    @Test
    fun thereIsNoVpnWithNothingToBlock() {
        assertEquals(emptySet<String>(), blocked(FirewallState(enabled = true), NetworkKind.WIFI))
        val off = FirewallState(enabled = false).withAllowed(10147, "com.game", NetworkKind.entries, false)
        assertEquals(emptySet<String>(), blocked(off, NetworkKind.WIFI))
        assertEquals(emptySet<String>(), blocked(off.copy(enabled = true), null))
    }

    @Test
    fun itFollowsTheNetworkInUse() {
        val state = FirewallState(enabled = true)
            .withAllowed(10150, "com.mail", listOf(NetworkKind.MOBILE), false)
            .withAllowed(10180, "com.brave.browser", listOf(NetworkKind.WIFI), false)
        assertEquals(setOf("com.brave.browser"), blocked(state, NetworkKind.WIFI))
        assertEquals(setOf("com.mail"), blocked(state, NetworkKind.MOBILE))
    }

    @Test
    fun onlyBraveHasNetwork() {
        val state = FirewallState(enabled = true, mode = FirewallMode.ALLOWLIST)
            .withAllowed(10180, "com.brave.browser", NetworkKind.entries, true)
        assertEquals(setOf("com.game", "com.game.helper", "com.mail"), blocked(state, NetworkKind.WIFI))
    }

    @Test
    fun openManagerNeverGoesIn() {
        val everything = apps.associate { it.uid to it.packageName }
        val denied = FirewallState(enabled = true, allowEssentialSystem = false).withAllowed(everything, NetworkKind.entries, false)
        val allowed = FirewallState(enabled = true, mode = FirewallMode.ALLOWLIST, allowEssentialSystem = false)
        val others = setOf("android", "com.brave.browser", "com.game", "com.game.helper", "com.mail")
        assertEquals(others, blocked(denied, NetworkKind.WIFI))
        assertEquals(others, blocked(allowed, NetworkKind.MOBILE))
    }
}
