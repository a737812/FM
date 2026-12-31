/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.URL
import java.net.URLEncoder
import java.util.Collections

/**
 * Asks public services about an address, only when the person wants to know about that one. They get
 * the address, and the name if there is one: never which app it was.
 */
object NetworkIntelClient {
    private const val TIMEOUT_MS = 6000
    private const val TOTAL_MS = 12_000L
    private const val MAX_BYTES = 1024 * 1024L

    // region What the person chose

    private const val PREFERENCES = "om_network_intel"
    private const val KEY_OFFLINE = "offline_mode"
    private const val KEY_IPAPI_IS = "ipapi_is_key"

    private fun preferences(context: Context): SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFERENCES, Context.MODE_PRIVATE)

    /** Nothing of the network suite connects to anywhere: neither for addresses, nor for trackers, nor for lists. */
    fun isOfflineMode(context: Context): Boolean = preferences(context).getBoolean(KEY_OFFLINE, false)

    fun setOfflineMode(context: Context, isOffline: Boolean) =
        preferences(context).edit().putBoolean(KEY_OFFLINE, isOffline).apply()

    /** The key that the person has in ipapi.is, or null. The app has none of its own. */
    fun ipApiIsKey(context: Context): String? = preferences(context).getString(KEY_IPAPI_IS, null)?.ifEmpty { null }

    /** Null or empty takes it away. False: it cannot be a key. */
    fun setIpApiIsKey(context: Context, key: String?): Boolean {
        val text = key.orEmpty().trim()
        if (text.any { it !in '!'..'~' }) return false
        preferences(context).edit().apply { if (text.isEmpty()) remove(KEY_IPAPI_IS) else putString(KEY_IPAPI_IS, text) }.apply()
        return true
    }

    // endregion

    /**
     * What is known of [ip], and of [domain] if the app said a name. An answer of the same day is used
     * again unless [forceRefresh]. Never throws because of the network: see [IpIntelReport.error].
     */
    suspend fun lookupIp(
        context: Context, ip: String, domain: String? = null, forceRefresh: Boolean = false
    ): IpIntelReport = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val name = BlocklistStore.domain(domain.orEmpty().substringBefore('/').substringBefore(':')).orEmpty()
        val bytes = IpCountryLookup.parse(ip)?.let { IpCountryLookup.ipv4Inside(it) ?: it }
            ?: return@withContext IpIntelReport(ip, name, error = "Not an address")
        val address = NetworkStatsAggregator.addressText(bytes)
        val matches = runCatching {
            (BlocklistManager.matchIp(app, address) + BlocklistManager.matchDomain(app, name)).distinct()
        }.getOrDefault(emptyList())
        val nothing = IpIntelReport(address, name, blocklistMatches = matches)
        // Nobody out there knows about the computers at home, and they do not need to know that they exist.
        if (IpCountryLookup.isLocal(bytes)) return@withContext nothing.copy(ipType = IpCountryLookup.LAN)

        val cache = NetworkIntelCache.get(app)
        val id = "$address $name"
        val old = cache.get(id)?.let { entry ->
            runCatching { IpIntelReport.fromJson(JSONObject(entry.json), entry.fetchedAt).copy(blocklistMatches = matches) }.getOrNull()
        }
        if (isOfflineMode(app)) return@withContext old ?: nothing.copy(error = OfflineModeException().message)
        val now = System.currentTimeMillis()
        if (old != null && !forceRefresh && NetworkIntelCache.isFresh(old.fetchedAt, now)) return@withContext old

        val errors = Collections.synchronizedList(ArrayList<String>())
        val parts = ask(address, name, ipApiIsKey(app), errors)
        if (parts.isEmpty()) {
            val error = errors.firstOrNull() ?: "No answer"
            return@withContext (old ?: nothing).copy(error = error)
        }
        val report = NetworkIntelParser.merge(address, name, parts, now)
        cache.put(id, report.toJson().toString(), now)
        report.copy(blocklistMatches = matches)
    }

    /** Those that answered, the ones that know best first. One that fails does not matter to the others. */
    private suspend fun ask(
        ip: String, domain: String, key: String?, errors: MutableList<String>
    ): List<NetworkIntelParser.Part> = coroutineScope {
        /** [mustSay]: an answer that does not say of whom it is does not count. */
        fun request(
            url: String, headers: Map<String, String> = emptyMap(), mustSay: Boolean = false,
            parse: (JSONObject) -> NetworkIntelParser.Part = NetworkIntelParser::parseIpInfo
        ): NetworkIntelParser.Part? = try {
            val json = getJson(url, headers)
            val isAbout = NetworkIntelParser.isAbout(json, ip)
            if (isAbout == true || isAbout == null && !mustSay) parse(json) else {
                errors += "${URL(url).host}: about another address"
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            errors += "${URL(url).host}: ${e.message ?: e.javaClass.simpleName}"
            null
        }

        val answers = listOfNotNull(
            async { request("https://ipaddress.you/api/ip/$ip") },
            async { request("https://ipaddress.you/api/reputation/$ip", parse = NetworkIntelParser::parseReputation) },
            async { request("https://ipaddress.you/api/blacklist/$ip", parse = NetworkIntelParser::parseBlacklist) },
            if (domain.isEmpty()) null else async {
                val url = "https://rdap.org/domain/${NetworkIntelParser.registeredDomain(domain)}"
                request(url, parse = NetworkIntelParser::parseRdapDomain)
            },
            async { request("https://rdap.org/ip/$ip", parse = NetworkIntelParser::parseRdapIp) },
            if (key == null) null else async { request("https://api.ipapi.is/?q=$ip", mapOf("Authorization" to "Bearer $key")) },
            async { request("https://ipinfo.zip/api/$ip", mustSay = true, parse = NetworkIntelParser::parseIpInfoZip) }
        ).awaitAll().filterNotNull()
        // One more has to know the address only if the others do not say where it is.
        val place = if (answers.any { it.hasPlace }) null else request("https://free.freeipapi.com/api/v1/json/$ip")
        (answers + listOfNotNull(place)).filter { it != NetworkIntelParser.Part() }
    }

    private fun getJson(url: String, headers: Map<String, String>): JSONObject = NetworkHttp.get(
        url, headers + ("Accept" to "application/json, application/rdap+json"), TIMEOUT_MS, TOTAL_MS, MAX_BYTES
    ) { JSONObject(it.bufferedReader().readText()) }

    // region Pages for the browser

    fun bgpHeUrl(ip: String): String = "https://bgp.he.net/ip/${encode(ip.removePrefix("[").removeSuffix("]"))}"

    /** [asn] with or without "AS". */
    fun peeringDbSearchUrl(asn: String): String =
        "https://www.peeringdb.com/search?q=${encode("AS" + asn.trim().uppercase().removePrefix("AS"))}"

    fun bgpToolsDnsUrl(domain: String): String = "https://bgp.tools/dns/${encode(domain.substringBefore('/'))}"

    // A ":" is as it is in a path.
    private fun encode(text: String): String = URLEncoder.encode(text, "UTF-8").replace("%3A", ":")

    // endregion
}
