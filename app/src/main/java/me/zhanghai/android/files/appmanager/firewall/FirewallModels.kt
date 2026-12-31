/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONArray
import org.json.JSONObject

/** Which apps the rules are about: those without network, or the only ones with it. */
enum class FirewallMode(val id: String) {
    DENYLIST("denylist"),
    ALLOWLIST("allowlist");

    companion object {
        fun of(id: String?): FirewallMode = entries.firstOrNull { it.id == id } ?: DENYLIST
    }
}

enum class NetworkKind { WIFI, MOBILE }

/**
 * What was chosen for one UID. The choices of each mode are kept apart, so going from one to the
 * other and back loses nothing. [packageName] tells whether the UID is still of the same app.
 */
data class FirewallRule(
    val packageName: String = "",
    val wifiBlocked: Boolean = false,
    val mobileBlocked: Boolean = false,
    val wifiAllowed: Boolean = false,
    val mobileAllowed: Boolean = false
) {
    val isEmpty: Boolean
        get() = !wifiBlocked && !mobileBlocked && !wifiAllowed && !mobileAllowed

    fun isBlocked(kind: NetworkKind): Boolean = if (kind == NetworkKind.WIFI) wifiBlocked else mobileBlocked

    fun isAllowed(kind: NetworkKind): Boolean = if (kind == NetworkKind.WIFI) wifiAllowed else mobileAllowed
}

data class FirewallState(
    val enabled: Boolean = false,
    val mode: FirewallMode = FirewallMode.DENYLIST,
    /** Android's own services (DNS, updates of the clock, phone...) are never left without network. */
    val allowEssentialSystem: Boolean = true,
    /** Ends the open connections of an app when it is blocked. */
    val killOnBlock: Boolean = true,
    val rules: Map<Int, FirewallRule> = emptyMap(),
    /** The kernel also tells the connections that it lets through, not only the blocked ones. */
    val logConnections: Boolean = false
) {
    /** The rules cannot touch it: this app, or a part of Android while they are protected. */
    fun isProtected(uid: Int, selfUid: Int): Boolean =
        uid == selfUid || (allowEssentialSystem && isEssential(uid))

    fun isAllowed(uid: Int, kind: NetworkKind, selfUid: Int): Boolean = when {
        isProtected(uid, selfUid) -> true
        mode == FirewallMode.DENYLIST -> rules[uid]?.isBlocked(kind) != true
        else -> rules[uid]?.isAllowed(kind) == true
    }

    /** Only changes the choice of the current mode. */
    fun withAllowed(uid: Int, packageName: String, kinds: Collection<NetworkKind>, allowed: Boolean): FirewallState =
        withAllowed(mapOf(uid to packageName), kinds, allowed)

    fun withAllowed(apps: Map<Int, String>, kinds: Collection<NetworkKind>, allowed: Boolean): FirewallState {
        val changed = LinkedHashMap(rules)
        for ((uid, packageName) in apps) {
            var rule = (changed[uid] ?: FirewallRule()).copy(packageName = packageName)
            for (kind in kinds) {
                rule = when {
                    mode == FirewallMode.DENYLIST && kind == NetworkKind.WIFI -> rule.copy(wifiBlocked = !allowed)
                    mode == FirewallMode.DENYLIST -> rule.copy(mobileBlocked = !allowed)
                    kind == NetworkKind.WIFI -> rule.copy(wifiAllowed = allowed)
                    else -> rule.copy(mobileAllowed = allowed)
                }
            }
            if (rule.isEmpty) changed.remove(uid) else changed[uid] = rule
        }
        return copy(rules = changed)
    }

    /**
     * An app that was installed again has another UID, and Android gives the old ones to new apps:
     * the rules follow the app, and those of the apps that are gone go too.
     */
    fun reconciled(uids: Map<String, Int>): FirewallState {
        val changed = LinkedHashMap<Int, FirewallRule>()
        for ((uid, rule) in rules) {
            if (rule.packageName.isEmpty()) {
                changed.getOrPut(uid) { rule }
            } else {
                uids[rule.packageName]?.let { changed[it] = rule }
            }
        }
        return if (changed == rules) this else copy(rules = changed)
    }

    /** Apps with a rule of the current mode: the blocked ones, or the ones allowed. */
    fun chosenUids(selfUid: Int): Set<Int> = rules.filter { (uid, rule) ->
        !isProtected(uid, selfUid) && NetworkKind.entries.any {
            if (mode == FirewallMode.DENYLIST) rule.isBlocked(it) else rule.isAllowed(it)
        }
    }.keys

    fun toJson(): JSONObject = JSONObject()
        .put("version", 1)
        .put("enabled", enabled)
        .put("mode", mode.id)
        .put("allow_essential", allowEssentialSystem)
        .put("kill_on_block", killOnBlock)
        .put("log_connections", logConnections)
        .put("rules", JSONArray().also { array ->
            for ((uid, rule) in rules) {
                array.put(
                    JSONObject().put("uid", uid).put("package", rule.packageName)
                        .put("wifi_blocked", rule.wifiBlocked).put("mobile_blocked", rule.mobileBlocked)
                        .put("wifi_allowed", rule.wifiAllowed).put("mobile_allowed", rule.mobileAllowed)
                )
            }
        })

    companion object {
        private const val PER_USER = 100000
        private const val FIRST_APP = 10000

        fun isEssential(uid: Int): Boolean = uid % PER_USER in 0 until FIRST_APP

        fun fromJson(json: JSONObject): FirewallState {
            val rules = LinkedHashMap<Int, FirewallRule>()
            val array = json.optJSONArray("rules") ?: JSONArray()
            for (i in 0 until array.length()) {
                val item = array.optJSONObject(i) ?: continue
                val uid = item.optInt("uid", -1)
                val rule = FirewallRule(
                    packageName = item.optString("package"),
                    wifiBlocked = item.optBoolean("wifi_blocked"),
                    mobileBlocked = item.optBoolean("mobile_blocked"),
                    wifiAllowed = item.optBoolean("wifi_allowed"),
                    mobileAllowed = item.optBoolean("mobile_allowed")
                )
                if (uid >= 0 && !rule.isEmpty) rules[uid] = rule
            }
            return FirewallState(
                enabled = json.optBoolean("enabled", false),
                mode = FirewallMode.of(json.optString("mode")),
                allowEssentialSystem = json.optBoolean("allow_essential", true),
                killOnBlock = json.optBoolean("kill_on_block", true),
                rules = rules,
                logConnections = json.optBoolean("log_connections", false)
            )
        }
    }
}

/** What the root engine receives: only the lists of the mode in use, without the protected UIDs. */
data class FirewallPolicy(
    val mode: FirewallMode,
    val allowEssential: Boolean,
    val selfUid: Int,
    val wifiBlocked: List<Int>,
    val mobileBlocked: List<Int>,
    val wifiAllowed: List<Int>,
    val mobileAllowed: List<Int>,
    val logConnections: Boolean = false,
    /** A file with one address or network in each line, that nobody may reach. Empty: there is none. */
    val blockedCidrsFile: String = ""
) {
    fun toJson(): JSONObject = JSONObject()
        .put("mode", mode.id)
        .put("allow_essential", allowEssential)
        .put("self_uid", selfUid)
        .put("wifi_blocked", JSONArray(wifiBlocked))
        .put("mobile_blocked", JSONArray(mobileBlocked))
        .put("wifi_allowed", JSONArray(wifiAllowed))
        .put("mobile_allowed", JSONArray(mobileAllowed))
        .put("wifi_ifaces", JSONArray(WIFI_INTERFACES))
        .put("mobile_ifaces", JSONArray(MOBILE_INTERFACES))
        .put("log_connections", logConnections)
        .put("blocked_cidrs_file", blockedCidrsFile)

    companion object {
        val WIFI_INTERFACES = listOf("wlan+")
        val MOBILE_INTERFACES = listOf("rmnet+", "ccmni+", "wwan+", "pdp+")

        fun of(state: FirewallState, selfUid: Int, blockedCidrsFile: String = ""): FirewallPolicy {
            fun uids(mode: FirewallMode, isChosen: (FirewallRule) -> Boolean): List<Int> =
                if (state.mode != mode) emptyList()
                else state.rules.filter { (uid, rule) -> isChosen(rule) && !state.isProtected(uid, selfUid) }.keys.sorted()
            return FirewallPolicy(
                mode = state.mode,
                allowEssential = state.allowEssentialSystem,
                selfUid = selfUid,
                wifiBlocked = uids(FirewallMode.DENYLIST) { it.wifiBlocked },
                mobileBlocked = uids(FirewallMode.DENYLIST) { it.mobileBlocked },
                wifiAllowed = uids(FirewallMode.ALLOWLIST) { it.wifiAllowed },
                mobileAllowed = uids(FirewallMode.ALLOWLIST) { it.mobileAllowed },
                logConnections = state.logConnections,
                blockedCidrsFile = blockedCidrsFile
            )
        }
    }
}

/** Without root: the apps that go into the VPN that leads nowhere. All the others never touch it. */
object FirewallVpnPolicy {
    data class App(val packageName: String, val uid: Int)

    /**
     * Empty means that there must be no VPN at all: Android takes a VPN without a list of apps as
     * one for every app.
     */
    fun blockedPackages(
        state: FirewallState,
        apps: Collection<App>,
        kind: NetworkKind?,
        selfPackage: String,
        selfUid: Int
    ): Set<String> {
        if (!state.enabled || kind == null) return emptySet()
        return apps.asSequence()
            .filter { it.packageName != selfPackage && it.uid != selfUid }
            .filter { !state.isAllowed(it.uid, kind, selfUid) }
            .map { it.packageName }
            .toSortedSet()
    }
}
