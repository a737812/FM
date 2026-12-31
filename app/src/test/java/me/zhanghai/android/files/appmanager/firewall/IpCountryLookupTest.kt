/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class IpCountryLookupTest {
    private val asset = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
        .resolve(IpCountryLookup.ASSET)
    private val lookup = IpCountryLookup.fromBytes(asset.readBytes())

    private fun assertCountry(country: String?, vararg addresses: String) {
        for (address in addresses) assertEquals(address, country, lookup.countryOf(address))
    }

    @Test
    fun theTableIsSmall() {
        assertTrue("${asset.length()} bytes", asset.length() <= 200 * 1024)
    }

    @Test
    fun knowsWhereAnAddressIsRegistered() {
        assertCountry("US", "142.250.98.188", "8.8.8.8", "104.16.132.229", "2001:4860:4860::8888", "[2606:4700:4700::1111]")
        // The DNS of Cloudflare is in a block of Australia.
        assertCountry("AU", "1.1.1.1", "1.0.0.1")
        assertCountry("DE", "5.9.1.1", "2a01:4f8::1")
        assertCountry("JP", "126.0.0.0", "126.255.255.255")
        assertCountry("IE", "2a00:1450:4003:80a::200e")
        // A block of Canada inside one of the United States, and what is around it.
        assertCountry("US", "24.75.255.255", "24.88.0.0")
        assertCountry("CA", "24.76.0.0", "24.87.255.255")
    }

    @Test
    fun saysNothingOfWhatItDoesNotKnow() {
        assertCountry(null, "128.0.0.1", "203.0.113.7", "2001:db8::1")
        assertCountry(null, "", "example.com", "1.2.3", "1.2.3.256", "1.2.3.4.5", "1..2.3", "*", "1::2::3", "12345::1", "1:2:3", "g::1")
    }

    @Test
    fun theSameNetworkIsNotACountry() {
        assertCountry(
            IpCountryLookup.LAN, "192.168.1.1", "10.0.2.2", "172.16.0.1", "172.31.255.255", "100.64.0.1", "169.254.1.1", "127.0.0.1",
            "0.0.0.0", "224.0.0.251", "255.255.255.255", "::1", "::", "fe80::1%wlan0", "fd00::1", "ff02::fb"
        )
        assertCountry("US", "100.128.0.1")
        for (outside in listOf("172.32.0.1", "192.169.1.1")) {
            assertTrue(outside, lookup.countryOf(outside) != IpCountryLookup.LAN)
        }
    }

    @Test
    fun findsTheIpv4InsideAnIpv6() {
        assertCountry("US", "::ffff:142.250.98.188", "::ffff:8efa:62bc", "64:ff9b::808:808", "64:ff9b::8.8.8.8", "2002:808:808::1")
        assertCountry(IpCountryLookup.LAN, "::ffff:192.168.1.1")
    }

    @Test
    fun readsTheAddressesByHand() {
        assertArrayEquals(byteArrayOf(1, 2, 3, 0xFF.toByte()), IpCountryLookup.parse("1.2.3.255"))
        val address = IpCountryLookup.parse("[2001:db8::a:1]")!!
        assertEquals("2001:db8::a:1", NetworkStatsAggregator.addressText(address))
        assertEquals(16, address.size)
    }

    @Test
    fun aCodeBecomesAFlag() {
        assertEquals("🇺🇸", IpCountryLookup.flag("US"))
        assertEquals("🇪🇸", IpCountryLookup.flag("ES"))
        assertEquals("🏠", IpCountryLookup.flag(IpCountryLookup.LAN))
        for (unknown in listOf(null, "", "U", "us", "USA", "1A")) assertEquals("🌐", IpCountryLookup.flag(unknown))
    }

    /** One by one, these questions would take minutes. */
    @Test(timeout = 20_000)
    fun aBigTableIsAsFastAsASmallOne() {
        val count = 1 shl 18
        val step = 1 shl 14
        val bytes = ByteBuffer.allocate(4 + 2 + 4 + 4 + count * 5 + 4)
        bytes.putInt(0x4F4D4943).put(1).put(2).put("AABB".toByteArray())
        bytes.putInt(count)
        for (i in 0 until count) bytes.putInt(i * step)
        for (i in 0 until count) bytes.put((i % 3).toByte())
        bytes.putInt(0)
        val big = IpCountryLookup.fromBytes(bytes.array())
        for (i in 0 until count) {
            // The first and the last address of each range, without those of the same network.
            for (address in intArrayOf(i * step, i * step + step - 1)) {
                val text = NetworkStatsAggregator.addressText(ByteBuffer.allocate(4).putInt(address).array())
                val country = big.countryOf(text)
                if (country != IpCountryLookup.LAN) assertEquals(text, listOf(null, "AA", "BB")[i % 3], country)
            }
        }
    }

    @Test
    fun aDamagedTableIsNotRead() {
        val bytes = asset.readBytes()
        assertNull(runCatching { IpCountryLookup.fromBytes(bytes.copyOf(bytes.size / 2)) }.getOrNull())
        assertNull(runCatching { IpCountryLookup.fromBytes(ByteArray(100)) }.getOrNull())
    }
}
