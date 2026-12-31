/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

/**
 * The same rules with the iptables of the phone, for when the engine is not there. Everything is in
 * chains of our own, so taking them away leaves the phone as it was. Android forgets them when it
 * restarts.
 */
object FirewallScripts {
    private const val CHAIN = "omfw_sh"
    private const val WIFI = "omfw_sh_w"
    private const val MOBILE = "omfw_sh_m"

    // What belongs to no UID (answers of the kernel itself) is never refused.
    private const val ANY_UID = "0-4294967294"

    /** Old versions do not know how to wait for the others that are changing the rules. */
    private const val WAIT = "W=; iptables -w -S OUTPUT >/dev/null 2>&1 && W=-w"

    /** The rules of one table, as iptables-restore reads them. [refuse]: the target for what is blocked. */
    internal fun rules(policy: FirewallPolicy, refuse: String): List<String> {
        val lines = mutableListOf("*filter", ":$CHAIN - [0:0]", ":$WIFI - [0:0]", ":$MOBILE - [0:0]")
        lines += "-A $CHAIN -o lo -j RETURN"
        FirewallPolicy.WIFI_INTERFACES.forEach { lines += "-A $CHAIN -o $it -j $WIFI" }
        FirewallPolicy.MOBILE_INTERFACES.forEach { lines += "-A $CHAIN -o $it -j $MOBILE" }
        fun add(chain: String, blocked: List<Int>, allowed: List<Int>) {
            fun rule(uid: Any, target: String) {
                lines += "-A $chain -m owner --uid-owner $uid -j $target"
            }
            rule(policy.selfUid, "RETURN")
            if (policy.allowEssential) rule("0-9999", "RETURN")
            if (policy.mode == FirewallMode.DENYLIST) {
                blocked.forEach { rule(it, refuse) }
            } else {
                allowed.forEach { rule(it, "RETURN") }
                rule(ANY_UID, refuse)
            }
        }
        add(WIFI, policy.wifiBlocked, policy.wifiAllowed)
        add(MOBILE, policy.mobileBlocked, policy.mobileAllowed)
        lines += "COMMIT"
        return lines
    }

    /**
     * All the rules change at once, for IPv4 and IPv6. If one of the two cannot be done nothing is
     * left behind and it fails: an app that is "blocked" but still gets out by IPv6 is worse.
     */
    fun apply(policy: FirewallPolicy): String {
        val lines = rules(policy, "\$1").joinToString("\n") { "echo \"$it\"" }
        return """
            |$WAIT
            |rules() {
            |$lines
            |}
            |load() {
            |for try in 1 2 3; do
            |rules REJECT | ${'$'}1-restore -n 2>/dev/null && return 0
            |rules DROP | ${'$'}1-restore -n 2>/dev/null && return 0
            |sleep 1
            |done
            |return 1
            |}
            |undo() {
            |${clearCommands()}
            |}
            |for T in iptables ip6tables; do
            |if ! ${'$'}T ${'$'}W -S OUTPUT >/dev/null 2>&1; then
            |[ ${'$'}T = ip6tables ] && continue
            |echo "iptables is not available"; exit 1
            |fi
            |load ${'$'}T || { undo; echo "${'$'}T-restore failed"; exit 1; }
            |${'$'}T ${'$'}W -C OUTPUT -j $CHAIN 2>/dev/null || ${'$'}T ${'$'}W -I OUTPUT -j $CHAIN || { undo; echo "${'$'}T failed"; exit 1; }
            |done
            |exit 0
        """.trimMargin()
    }

    fun clear(): String = "$WAIT\n${clearCommands()}\nexit 0"

    private fun clearCommands(): String = """
        |for U in iptables ip6tables; do
        |${'$'}U ${'$'}W -S $CHAIN >/dev/null 2>&1 || continue
        |while ${'$'}U ${'$'}W -D OUTPUT -j $CHAIN 2>/dev/null; do :; done
        |for C in $CHAIN $WIFI $MOBILE; do ${'$'}U ${'$'}W -F ${'$'}C 2>/dev/null; done
        |for C in $CHAIN $WIFI $MOBILE; do ${'$'}U ${'$'}W -X ${'$'}C 2>/dev/null; done
        |done
    """.trimMargin()

    /** Succeeds only with the rules in place. */
    fun check(): String = "$WAIT\niptables ${'$'}W -C OUTPUT -j $CHAIN 2>/dev/null"

    /** Ends [sockets] one by one. Null: there is none that can be written safely. */
    fun kill(sockets: List<LiveSocket>): String? = sockets.mapNotNull { socket ->
        if (!ENDPOINT.matches(socket.local) || !ENDPOINT.matches(socket.remote)) return@mapNotNull null
        val type = if (socket.proto.startsWith("udp")) "-u" else "-t"
        "ss -K -n $type src '${socket.local}' dst '${socket.remote}' >/dev/null 2>&1"
    }.ifEmpty { null }?.joinToString("\n")

    private val ENDPOINT = Regex("(\\[[0-9a-fA-F:.]+]|[0-9.]+):[0-9]{1,5}")

    /** The four tables of sockets, each one after a line with its name. */
    fun sockets(): String = "for P in tcp tcp6 udp udp6; do echo \"#\$P\"; cat /proc/net/\$P 2>/dev/null; done; true"

    fun parseSockets(lines: List<String>): List<LiveSocket> {
        val tables = LinkedHashMap<String, StringBuilder>()
        var current: StringBuilder? = null
        for (line in lines) {
            if (line.startsWith("#")) current = tables.getOrPut(line.substring(1).trim()) { StringBuilder() }
            else current?.append(line)?.append('\n')
        }
        return tables.flatMap { (proto, text) -> NetworkStatsAggregator.parseProc(proto, text.toString()) }
    }
}
