/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The answers of ipinfo.zip and of the reputation of ipaddress.you have the fields of the real ones. The
 * others are written by hand with the shapes that the parser accepts.
 */
class NetworkIntelParserTest {
    private val now = 1_700_000_000_000

    private fun info(json: String) = NetworkIntelParser.parseIpInfo(JSONObject(json))

    private fun blacklist(json: String) = NetworkIntelParser.parseBlacklist(JSONObject(json))

    // region Any service

    @Test
    fun readsTheReputation() {
        val part = info(
            """{"ip":"8.8.8.8","score":12,"type":"Datacenter","is_vpn":false,"is_proxy":true,"tor":{"detected":false},"blacklisted":false}"""
        )
        assertEquals(12, part.reputationScore)
        assertEquals("Datacenter", part.ipType)
        assertEquals(listOf(false, true, false, true, false), listOf(part.isVpn, part.isProxy, part.isTor, part.isHosting, part.isBlacklisted))
        // It is not from 0 to 100, and what it does not say is not a "no".
        val other = info("""{"success":true,"data":{"reputation":{"score":870},"type":"IPv4"}}""")
        assertNull(other.reputationScore)
        assertNull(other.ipType)
        assertNull(other.isVpn)
        assertEquals(35, info("""{"data":{"reputation":{"score":"35"}}}""").reputationScore)
    }

    @Test
    fun readsWhereAnAddressIs() {
        val flat = info(
            """{"ip":"8.8.8.8","countryName":"United States","countryCode":"US","cityName":"Mountain View","asn":15169,
                "asnOrganization":"Google LLC","isProxy":false,"hostname":"dns.google","regionName":null}"""
        )
        assertEquals(listOf("United States", "Mountain View", "AS15169"), listOf(flat.country, flat.city, flat.asn))
        assertEquals(listOf("Google LLC", "dns.google"), listOf(flat.isp, flat.reverseDns))
        val nested = info(
            """{"location":{"country":{"code":"US","name":"United States"},"city":"Ashburn"},"is_datacenter":true,
                "asn":{"asn":"AS14618","org":"Amazon.com, Inc.","route":"3.80.0.0/12"},"company":{"name":"Amazon","type":"hosting"}}"""
        )
        assertEquals(listOf("United States", "Ashburn", "AS14618"), listOf(nested.country, nested.city, nested.asn))
        assertEquals(listOf("Amazon.com, Inc.", "3.80.0.0/12"), listOf(nested.org, nested.cidr))
        assertEquals(true, nested.isHosting)
        assertEquals("AS13335", info("""{"as":"AS13335 Cloudflare, Inc."}""").asn)
        assertEquals("AS13335", info("""{"asn":{"number":13335}}""").asn)
        // Without a name, some services give the address again.
        assertEquals("", info("""{"hostname":"8.8.8.8","asn":"8.8.8.0/24"}""").let { it.reverseDns + it.asn })
        assertFalse(info("""{"error":"rate limit"}""").hasPlace)
    }

    @Test
    fun readsIpInfoZip() {
        val json = JSONObject(
            """{"ip":"8.8.8.8","network":"8.8.8.0/24","is_datacenter":true,"is_vpn":false,"is_proxy":false,"is_mobile":false,
                "asn":{"asn":15169,"name":"GOOGLE","org":"Google LLC","country":"US"},
                "company":{"name":"Google Public DNS","type":"hosting","network":"8.8.0.0/16"},"threat":{"score":3,"level":"low"}}"""
        )
        assertEquals(true, NetworkIntelParser.isAbout(json, "8.8.8.8"))
        // How dangerous it is does not go as the reputation: they are not the same scale.
        assertEquals(
            NetworkIntelParser.Part(
                threat = "low (3)", ipType = "hosting", isVpn = false, isProxy = false, isHosting = true, isMobile = false,
                asn = "AS15169", isp = "Google LLC", org = "Google Public DNS", country = "US", cidr = "8.8.8.0/24"
            ),
            NetworkIntelParser.parseIpInfoZip(json)
        )
        val poor = """{"ip":"1.2.3.4","network":null,"asn":{"asn":"AS64500","name":"SOME","org":null},"company":null}"""
        assertEquals(NetworkIntelParser.Part(asn = "AS64500", isp = "SOME"), NetworkIntelParser.parseIpInfoZip(JSONObject(poor)))
    }

    private fun reputation(blacklist: String) = NetworkIntelParser.parseReputation(
        JSONObject(
            """{"ip":"8.8.8.8","score":92,"rating":"Good","type":"datacenter","type_label":"Data center","summary":"Nothing bad.",
                "geo_asn":{"autonomous_system_number":15169,"autonomous_system_organization":"Google LLC","network":"8.8.8.0/24"},
                "geo_city":{"country":{"names":{"de":"USA","en":"United States"}},"city":{"names":{"en":"Mountain View"}}},
                "blacklist":$blacklist}"""
        )
    )

    @Test
    fun readsTheReputationWithItsBlacklists() {
        val clean = reputation(
            """{"checked":2,"listed_count":0,"clean":true,"results":[{"zone":"zen.spamhaus.org","name":"Spamhaus ZEN","status":"clean"},
                {"zone":"bl.spamcop.net","name":"SpamCop","status":"timeout"}]}"""
        )
        assertEquals(
            NetworkIntelParser.Part(
                reputationScore = 92, rating = "Good", summary = "Nothing bad.", ipType = "datacenter", ipTypeLabel = "Data center",
                isHosting = true, isBlacklisted = false, asn = "AS15169", isp = "Google LLC", country = "United States",
                city = "Mountain View", cidr = "8.8.8.0/24"
            ),
            clean
        )
        val listed = reputation(
            """{"checked":2,"listed_count":1,"clean":false,"results":[{"zone":"zen.spamhaus.org","name":"Spamhaus ZEN","status":"listed"},
                {"zone":"bl.spamcop.net","name":"SpamCop","status":"clean"}]}"""
        )
        assertEquals(true, listed.isBlacklisted)
        assertEquals(listOf("Spamhaus ZEN"), listed.blacklistSources)
        val poor = """{"ip":"8.8.8.8","geo_asn":null,"geo_city":{"country":{"iso_code":"US"},"city":null}}"""
        assertEquals(NetworkIntelParser.Part(country = "US"), NetworkIntelParser.parseReputation(JSONObject(poor)))
    }

    @Test
    fun anAnswerAboutTheOneWhoAsksDoesNotCount() {
        fun isAbout(json: String, ip: String) = NetworkIntelParser.isAbout(JSONObject(json), ip)
        assertEquals(true, isAbout("""{"data":{"ip":"8.8.8.8"}}""", "8.8.8.8"))
        assertEquals(true, isAbout("""{"ipAddress":"2001:4860:4860:0:0:0:0:8888"}""", "2001:4860:4860::8888"))
        assertEquals(false, isAbout("""{"ip":"203.0.113.7"}""", "8.8.8.8"))
        assertNull(isAbout("""{"country":"US"}""", "8.8.8.8"))
    }

    // endregion

    @Test
    fun readsTheBlacklists() {
        val objects = blacklist(
            """{"ip":"1.2.3.4","listed":true,"results":[{"name":"Spamhaus ZEN","listed":true},{"name":"SORBS","listed":false},
                {"host":"bl.spamcop.net","listed":true}]}"""
        )
        assertEquals(true, objects.isBlacklisted)
        assertEquals(listOf("Spamhaus ZEN", "bl.spamcop.net"), objects.blacklistSources)
        val names = blacklist("""{"lists":{"zen.spamhaus.org":true,"dnsbl.sorbs.net":false,"b.barracudacentral.org":{"listed":true}}}""")
        assertEquals(setOf("zen.spamhaus.org", "b.barracudacentral.org"), names.blacklistSources.toSet())
        assertEquals(listOf("zen.spamhaus.org"), blacklist("""{"listed_on":["zen.spamhaus.org"]}""").blacklistSources)
        assertEquals(true, blacklist("""{"listedCount":2}""").isBlacklisted)
        assertEquals(false, blacklist("""{"listedCount":0,"checked":["zen.spamhaus.org"]}""").isBlacklisted)
        assertEquals(NetworkIntelParser.Part(), blacklist("""{"error":"rate limit"}"""))
    }

    // region RDAP

    @Test
    fun readsWhoseIsANetwork() {
        val part = NetworkIntelParser.parseRdapIp(
            JSONObject(
                """{"handle":"NET-8-8-8-0-2","startAddress":"8.8.8.0","endAddress":"8.8.8.255","name":"GOGL",
                "cidr0_cidrs":[{"v4prefix":"8.8.8.0","length":24}],
                "events":[{"eventAction":"last changed","eventDate":"2023-12-28T17:24:56-05:00"},
                    {"eventAction":"registration","eventDate":"2023-12-28T17:24:33-05:00"}],
                "entities":[{"handle":"GOGL","roles":["registrant"],"vcardArray":["vcard",[["version",{},"text","4.0"],
                    ["fn",{},"text","Google LLC"],["kind",{},"text","org"]]]}]}"""
            )
        )
        assertEquals("Google LLC", part.rdapOwner)
        assertEquals("8.8.8.0/24", part.cidr)
        assertEquals("registration: 2023-12-28, last changed: 2023-12-28", part.rdapDates)
        // With almost nothing.
        val poor = NetworkIntelParser.parseRdapIp(JSONObject("""{"startAddress":"5.0.0.0","endAddress":"5.0.1.255","name":"SOME-NET"}"""))
        assertEquals("5.0.0.0 - 5.0.1.255" to "SOME-NET", poor.cidr to poor.rdapOwner)
        assertEquals(NetworkIntelParser.Part(), NetworkIntelParser.parseRdapIp(JSONObject("{}")))
    }

    @Test
    fun readsWhoRegisteredAName() {
        val part = NetworkIntelParser.parseRdapDomain(
            JSONObject(
                """{"ldhName":"EXAMPLE.COM","events":[{"eventAction":"registration","eventDate":"1995-08-14T04:00:00Z"},
                {"eventAction":"expiration","eventDate":"2027-08-13T04:00:00Z"},{"eventAction":"last update of RDAP database","eventDate":"2026-01-01"}],
                "entities":[{"roles":["abuse"]},{"handle":"376","roles":["registrar"],"vcardArray":["vcard",[["fn",{},"text","Some Registrar"]]]}]}"""
            )
        )
        assertEquals("Some Registrar", part.rdapRegistrar)
        assertEquals("registration: 1995-08-14, expiration: 2027-08-13", part.rdapDates)
        assertEquals("", part.rdapOwner)
        val bare = """{"entities":[{"handle":"376","roles":["registrar"],"vcardArray":["vcard",[["fn",{},"text",""]]]}]}"""
        assertEquals("376", NetworkIntelParser.parseRdapDomain(JSONObject(bare)).rdapRegistrar)
    }

    @Test
    fun asksForTheNameThatWasRegistered() {
        assertEquals("example.com", NetworkIntelParser.registeredDomain("a.b.example.com"))
        assertEquals("example.com", NetworkIntelParser.registeredDomain("example.com"))
        assertEquals("example.co.uk", NetworkIntelParser.registeredDomain("www.example.co.uk"))
        assertEquals("co.uk", NetworkIntelParser.registeredDomain("co.uk"))
    }

    // endregion

    // region The report

    @Test
    fun putsTheAnswersTogether() {
        val report = NetworkIntelParser.merge(
            "8.8.8.8", "dns.google",
            listOf(
                NetworkIntelParser.Part(country = "United States", isVpn = false),
                NetworkIntelParser.Part(country = "US", city = "Mountain View", isVpn = true, reputationScore = 5),
                NetworkIntelParser.Part(blacklistSources = listOf("One"), isBlacklisted = false),
                NetworkIntelParser.Part(blacklistSources = listOf("One", "Two"))
            ),
            now
        )
        assertEquals("United States" to "Mountain View", report.country to report.city)
        assertEquals(5, report.reputationScore)
        assertTrue(report.isVpn && report.isBlacklisted)
        assertFalse(report.isTor)
        assertEquals(listOf("One", "Two"), report.blacklistSources)
        assertNull(report.error)
        assertTrue(report.isBlacklistKnown)
        // That nobody looked is not the same as being clean.
        assertFalse(NetworkIntelParser.merge("8.8.8.8", "", listOf(NetworkIntelParser.Part(country = "US")), now).isBlacklistKnown)
    }

    @Test
    fun comesBackTheSameFromTheCache() {
        val whole = IpIntelReport(
            ip = "8.8.8.8", domain = "dns.google", reputationScore = 0, rating = "Bad", summary = "S", threat = "high (90)",
            ipType = "hosting", ipTypeLabel = "Hosting", isVpn = true, isTor = true, isMobile = true, isBlacklistKnown = true,
            isBlacklisted = true, blacklistSources = listOf("One"), asn = "AS15169", isp = "Google", org = "Google LLC",
            country = "US", city = "X", cidr = "8.8.8.0/24", rdapOwner = "Google LLC", rdapRegistrar = "R", rdapDates = "D",
            reverseDns = "dns.google", fetchedAt = now
        )
        for (report in listOf(whole, IpIntelReport("8.8.8.8", "", fetchedAt = now))) {
            assertEquals(report.copy(fromCache = true), IpIntelReport.fromJson(JSONObject(report.toJson().toString()), now))
        }
    }

    @Test
    fun anAnswerLastsOneDay() {
        assertTrue(NetworkIntelCache.isFresh(now, now))
        assertTrue(NetworkIntelCache.isFresh(now, now + NetworkIntelCache.TTL_MS - 1))
        assertFalse(NetworkIntelCache.isFresh(now, now + NetworkIntelCache.TTL_MS))
        assertFalse(NetworkIntelCache.isFresh(now + 1, now))
    }

    @Test
    fun writesTheAddressesOfThePages() {
        assertEquals("https://bgp.he.net/ip/8.8.8.8", NetworkIntelClient.bgpHeUrl("8.8.8.8"))
        assertEquals("https://bgp.he.net/ip/2001:4860:4860::8888", NetworkIntelClient.bgpHeUrl("[2001:4860:4860::8888]"))
        assertEquals("https://www.peeringdb.com/search?q=AS15169", NetworkIntelClient.peeringDbSearchUrl("15169"))
        assertEquals("https://www.peeringdb.com/search?q=AS15169", NetworkIntelClient.peeringDbSearchUrl("as15169"))
        assertEquals("https://bgp.tools/dns/example.com", NetworkIntelClient.bgpToolsDnsUrl("example.com/path?a=1"))
    }

    // endregion
}
