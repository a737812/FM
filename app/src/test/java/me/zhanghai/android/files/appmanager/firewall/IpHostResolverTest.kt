/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class IpHostResolverTest {
    private fun resolver(hosts: Map<String, String> = emptyMap(), now: () -> Long = { 0 }, reverse: (String) -> String?) =
        IpHostResolver(reverse, { hosts }, now)

    private fun IpHostResolver.waitFor(count: Int) = runBlocking { withTimeout(10_000) { version.first { it >= count } } }

    @Test
    fun theNamesArriveLater() {
        val answer = CountDownLatch(1)
        val asked = AtomicInteger()
        val resolver = resolver {
            asked.incrementAndGet()
            answer.await(10, TimeUnit.SECONDS)
            "dns.google"
        }
        resolver.request(listOf("8.8.8.8", "8.8.8.8"))
        assertNull(resolver.hostOf("8.8.8.8"))
        // It is already on its way.
        resolver.request(listOf("8.8.8.8"))
        answer.countDown()
        resolver.waitFor(1)
        assertEquals("dns.google", resolver.hostOf("8.8.8.8"))
        resolver.request(listOf("8.8.8.8"))
        assertEquals(1, asked.get())
    }

    @Test
    fun neverAsksForMoreThanFourAtOnce() {
        val running = AtomicInteger()
        val most = AtomicInteger()
        val resolver = resolver {
            val count = running.incrementAndGet()
            most.updateAndGet { old -> maxOf(old, count) }
            Thread.sleep(5)
            running.decrementAndGet()
            "a.example.com"
        }
        resolver.request((1..40).map { "1.1.1.$it" })
        resolver.waitFor(40)
        assertTrue("${most.get()}", most.get() in 1..4)
    }

    @Test
    fun whatHasNoNameIsAskedAgainAfterAWhile() {
        var time = 0L
        val asked = AtomicInteger()
        val resolver = resolver(now = { time }) { address ->
            if (address == "9.9.9.9") "dns9.quad9.net" else if (asked.incrementAndGet() == 1) error("No network") else "one.one.one.one"
        }
        resolver.request(listOf("1.1.1.1"))
        val end = System.nanoTime() + 10_000_000_000
        while (asked.get() == 0 && System.nanoTime() < end) Thread.sleep(5)
        // Whatever comes before is done by then.
        Thread.sleep(200)
        resolver.request(listOf("1.1.1.1", "9.9.9.9"))
        resolver.waitFor(1)
        assertNull(resolver.hostOf("1.1.1.1"))
        assertEquals(1, asked.get())
        time += 5 * 60_000
        resolver.request(listOf("1.1.1.1"))
        resolver.waitFor(2)
        assertEquals("one.one.one.one", resolver.hostOf("1.1.1.1"))
    }

    @Test
    fun whatTheAppsSaidIsBetter() {
        val resolver = resolver(mapOf("192.168.1.9" to "nas")) { "reverse.example.com" }
        resolver.request(listOf("192.168.1.9", "1.1.1.1"))
        resolver.waitFor(2)
        assertEquals("nas", resolver.hostOf("192.168.1.9"))
        assertEquals("reverse.example.com", resolver.hostOf("1.1.1.1"))
        resolver.learn(mapOf("1.1.1.1" to "example.com", "2606:4700:0:0:0:0:0:1111" to "six.example.com"))
        assertEquals("example.com", resolver.hostOf("1.1.1.1"))
        assertEquals("six.example.com", resolver.hostOf("[2606:4700::1111]"))
    }

    @Test
    fun forgetsTheOldestOnes() {
        val resolver = resolver { null }
        fun address(i: Int) = "10.0.${i / 256}.${i % 256}"
        for (i in 0 until IpHostResolver.CAPACITY) resolver.learn(mapOf(address(i) to "h$i"))
        // The first one was just used.
        assertEquals("h0", resolver.hostOf(address(0)))
        resolver.learn(mapOf(address(IpHostResolver.CAPACITY) to "last"))
        assertEquals("h0", resolver.hostOf(address(0)))
        assertNull(resolver.hostOf(address(1)))
        assertEquals("last", resolver.hostOf(address(IpHostResolver.CAPACITY)))
    }

    @Test
    fun onlyAsksForAddresses() {
        val asked = AtomicInteger()
        val resolver = resolver {
            asked.incrementAndGet()
            "a.example.com"
        }
        resolver.request(listOf("example.com", "", "1.1.1.1"))
        resolver.waitFor(1)
        assertEquals(1, asked.get())
        assertNull(resolver.hostOf("example.com"))
    }

    @Test
    fun readsTheHostsFile() {
        val text = """
            # A comment
            127.0.0.1 localhost
            ::1 ip6-localhost
            0.0.0.0 ads.example.com
            192.168.1.9	NAS.lan nas # The one of home
              fd00::9 nas6.lan
            192.168.1.9 other.lan
            192.168.1.10
            nonsense here
        """.trimIndent()
        assertEquals(mapOf("192.168.1.9" to "nas.lan", "fd00::9" to "nas6.lan"), IpHostResolver.parseHosts(text.lineSequence()))
        val many = (0 until 1000).asSequence().map { "10.0.${it / 256}.${it % 256} h$it" }
        assertEquals(IpHostResolver.CAPACITY, IpHostResolver.parseHosts(many).size)
    }

    @Test
    fun knowsWhoseItIs() {
        val providers = mapOf(
            "mad41s08-in-f14.1e100.net" to "Google", "server-1.mad50.r.cloudfront.net" to "CloudFront",
            "ec2-1-2-3-4.compute-1.amazonaws.com" to "AWS", "xx-fbcdn-shv-01-mad1.fbcdn.net" to "Meta", "edge.facebook.com" to "Meta",
            "one.one.one.one" to "Cloudflare", "a.ns.cloudflare.com" to "Cloudflare",
            "a1.deploy.static.akamaitechnologies.com" to "Akamai", "prod.fastly.net" to "Fastly", "a-0001.a-msedge.net" to "Microsoft",
            "x.azurewebsites.net" to "Microsoft", "api.telegram.org" to "Telegram", "Courier.push.Apple.com" to "Apple",
            "example.com" to null, "pineapple.com" to null, "apple.com.example.org" to null, "azure" to null, "" to null
        )
        for ((host, provider) in providers) assertEquals(host, provider, IpHostResolver.provider(host))
        assertNull(IpHostResolver.provider(null))
        assertEquals("Google", IpHostResolver.provider("www.google.com/search"))
    }

    @Test
    fun writesAnAddressAsAPersonWould() {
        fun format(host: String?, port: Int, proto: String = "tcp", ip: String = "1.2.3.4") =
            IpHostResolver.formatEndpoint(host, ip, port, proto)
        assertEquals("https://example.com (443 tcp)", format("example.com", 443, "tcp6"))
        assertEquals("https://example.com (QUIC) (443 udp)", format("example.com", 443, "udp"))
        assertEquals("http://example.com (80)", format("example.com", 80))
        assertEquals("http://example.com/api/v1", format("example.com/api/v1", 80))
        assertEquals("http://example.com:8080/api/v1", format("example.com/api/v1", 8080))
        assertEquals("dot://dns.google:853", format("dns.google", 853))
        assertEquals("example.com:40312 (tcp)", format("example.com", 40312))
        assertEquals("example.com", format("example.com", 0, "icmp"))
        assertEquals("https://1.2.3.4 (443 tcp)", format(null, 443))
        assertEquals("https://[2606:4700::1111] (443 tcp)", format("", 443, ip = "2606:4700::1111"))
    }
}
