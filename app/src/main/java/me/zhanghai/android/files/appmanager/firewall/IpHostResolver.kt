/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.net.InetAddress

/**
 * The names of the addresses: the ones that the apps used, those of /etc/hosts and, for the rest,
 * what the DNS server of the phone answers. Nobody waits for it: [hostOf] says what is known by now,
 * and [version] changes when there is more. No Android here.
 */
class IpHostResolver internal constructor(
    /** Blocking. Null or empty: it has no name. */
    private val reverse: (String) -> String? = { reverseDns(it) },
    private val readHosts: () -> Map<String, String> = { File(HOSTS).useLines { parseHosts(it) } },
    private val now: () -> Long = { System.nanoTime() / 1_000_000 }
) {
    /** With an empty [host] it was asked and has none. */
    private class Answer(val host: String, val at: Long)

    private class Recent<V> : LinkedHashMap<String, V>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, V>): Boolean = size > CAPACITY
    }

    private val answers = Recent<Answer>()
    private val learned = Recent<String>()
    private val waiting = HashSet<String>()
    private val hosts by lazy { runCatching { readHosts() }.getOrDefault(emptyMap()) }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val slots = Semaphore(MAX_AT_ONCE)

    private val mutableVersion = MutableStateFlow(0)
    val version: StateFlow<Int> = mutableVersion

    /** Null: it has no name, or it is not known yet. */
    @Synchronized
    fun hostOf(address: String): String? {
        val key = keyOf(address) ?: return null
        return learned[key] ?: answers[key]?.host?.ifEmpty { null }
    }

    /** What the apps themselves said, by address: better than what a DNS server answers. */
    @Synchronized
    fun learn(names: Map<String, String>) {
        for ((address, host) in names) keyOf(address)?.let { learned[it] = host }
    }

    /**
     * Looks for the names that are not known. With more than [MAX_ASKED] at a time, some would push
     * the others out of the cache and it would never end.
     */
    fun request(addresses: Collection<String>) {
        for (key in addresses.mapNotNullTo(LinkedHashSet()) { keyOf(it) }.take(MAX_ASKED)) {
            if (!mustAsk(key)) continue
            scope.launch {
                slots.withPermit { onAnswer(key, runCatching { hosts[key] ?: reverse(key) }.getOrNull().orEmpty()) }
            }
        }
    }

    @Synchronized
    private fun mustAsk(key: String): Boolean {
        if (key in learned) return false
        val old = answers[key]
        // Without a name it may only be that there was no network.
        if (old != null && (old.host.isNotEmpty() || now() - old.at < RETRY_MS)) return false
        return waiting.add(key)
    }

    private fun onAnswer(key: String, host: String) {
        synchronized(this) {
            waiting -= key
            answers[key] = Answer(host, now())
        }
        if (host.isNotEmpty()) mutableVersion.update { it + 1 }
    }

    companion object {
        const val CAPACITY = 256
        /** The activity, the destinations and the sheet of an app ask at the same time, and all of them have to fit. */
        const val MAX_ASKED = 100
        private const val MAX_AT_ONCE = 4
        private const val RETRY_MS = 5 * 60_000L
        private const val HOSTS = "/etc/hosts"

        val instance by lazy { IpHostResolver() }

        /** The same address is always written in the same way. Null: it is not one, so nothing is asked. */
        private fun keyOf(address: String): String? =
            IpCountryLookup.parse(address)?.let { NetworkStatsAggregator.addressText(it) }

        private fun reverseDns(address: String): String? =
            InetAddress.getByName(address).canonicalHostName
                // Without a name it answers with the same address.
                .takeIf { IpCountryLookup.parse(it) == null }?.let { TunPacket.hostName(it) }

        /** By address. Those that only block a name, by sending it to nowhere, are not of anybody. */
        fun parseHosts(lines: Sequence<String>): Map<String, String> {
            val result = HashMap<String, String>()
            for (line in lines) {
                if (line.startsWith("0.0.0.0") || line.startsWith("127.") || line.startsWith("#")) continue
                val fields = line.substringBefore('#').trim().split(SPACES)
                val key = keyOf(fields[0]) ?: continue
                val host = TunPacket.hostName(fields.getOrElse(1) { "" })
                if (host.isEmpty() || key == "::" || key == "::1" || key in result) continue
                result[key] = host
                if (result.size >= CAPACITY) break
            }
            return result
        }

        /** Whose computer it is, as far as its name says it. */
        fun provider(host: String?): String? {
            val name = host.orEmpty().substringBefore('/').lowercase()
            val domain = name.split('.').takeLast(2).joinToString(".")
            return PROVIDERS[domain] ?: if (name == "one.one.one.one") "Cloudflare" else {
                // They have many domains, such as a-msedge.net or azurewebsites.net.
                FAMILIES.firstOrNull { (word, _) -> '.' in domain && word in domain }?.second
            }
        }

        private val PROVIDERS = mapOf(
            "1e100.net" to "Google", "google.com" to "Google", "dns.google" to "Google", "googleapis.com" to "Google",
            "gstatic.com" to "Google", "googlevideo.com" to "Google", "googleusercontent.com" to "Google", "youtube.com" to "Google",
            "cloudfront.net" to "CloudFront", "amazonaws.com" to "AWS", "awsglobalaccelerator.com" to "AWS",
            "fbcdn.net" to "Meta", "facebook.com" to "Meta", "instagram.com" to "Meta", "whatsapp.net" to "Meta", "whatsapp.com" to "Meta",
            "microsoft.com" to "Microsoft", "windows.net" to "Microsoft", "office.com" to "Microsoft", "cloudapp.net" to "Microsoft",
            "t.me" to "Telegram", "apple.com" to "Apple", "icloud.com" to "Apple", "aaplimg.com" to "Apple"
        )

        private val FAMILIES = listOf(
            "cloudflare" to "Cloudflare", "akamai" to "Akamai", "fastly" to "Fastly", "msedge" to "Microsoft", "azure" to "Microsoft",
            "telegram" to "Telegram"
        )

        /**
         * As a person would write it, such as "https://example.com (443 tcp)". The [host] may bring
         * its path, and then it is of HTTP; without it, the address is used.
         */
        fun formatEndpoint(host: String?, ip: String, port: Int, proto: String): String {
            val name = host.orEmpty().ifEmpty { if (':' in ip) "[$ip]" else ip }
            val transport = proto.removeSuffix("6").lowercase()
            return when {
                '/' in name ->
                    "http://" + if (port == 80 || port == 0) name else name.replaceFirst("/", ":$port/")
                port == 0 -> name
                port == 80 -> "http://$name (80)"
                port == 443 && transport == "udp" -> "https://$name (QUIC) (443 udp)"
                port == 443 -> "https://$name (443 $transport)"
                else -> SCHEMES[port]?.let { "$it://$name:$port" } ?: "$name:$port ($transport)"
            }
        }

        private val SCHEMES = mapOf(
            21 to "ftp", 22 to "ssh", 23 to "telnet", 25 to "smtp", 53 to "dns", 110 to "pop3", 123 to "ntp", 143 to "imap",
            445 to "smb", 465 to "smtps", 587 to "smtp", 853 to "dot", 993 to "imaps", 995 to "pop3s", 1883 to "mqtt",
            3389 to "rdp", 3478 to "stun", 5222 to "xmpp", 5223 to "xmpp", 8080 to "http", 8443 to "https", 8883 to "mqtts"
        )

        private val SPACES = Regex("\\s+")
    }
}
