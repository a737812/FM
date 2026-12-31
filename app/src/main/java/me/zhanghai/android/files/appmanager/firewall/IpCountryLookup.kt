/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import android.content.Context
import android.util.Log
import java.nio.ByteBuffer
import java.util.Arrays
import java.util.Locale

/**
 * The country where an address is registered, from a small table inside the app: nothing is asked to
 * anybody. The table is made by tools/build-ip-countries.py, which tells how it is written.
 */
class IpCountryLookup private constructor(
    private val countries: Array<String>,
    // Where each range starts, with the first bit changed: so the order of numbers with sign is theirs.
    private val starts4: IntArray,
    private val owners4: ByteArray,
    private val starts6: LongArray,
    private val owners6: ByteArray
) {
    /** A code of two letters, [LAN], or null if it is not known. */
    fun countryOf(address: String): String? = parse(address)?.let { countryOf(it) }

    private fun countryOf(address: ByteArray): String? {
        ipv4Inside(address)?.let { return countryOf(it) }
        if (isLocal(address)) return LAN
        val buffer = ByteBuffer.wrap(address)
        val owner = if (address.size == 4) {
            owner(Arrays.binarySearch(starts4, buffer.int xor Int.MIN_VALUE), owners4)
        } else {
            owner(Arrays.binarySearch(starts6, buffer.long xor Long.MIN_VALUE), owners6)
        }
        return if (owner == 0) null else countries[owner - 1]
    }

    /** [found]: as binarySearch says it, the range itself or the one that would go after it. */
    private fun owner(found: Int, owners: ByteArray): Int {
        val index = if (found >= 0) found else -found - 2
        return if (index < 0) 0 else owners[index].toInt() and 0xFF
    }

    companion object {
        /** Not a country: the same network, or the phone itself. */
        const val LAN = "LAN"
        const val ASSET = "ip_countries.bin"
        private const val MAGIC = 0x4F4D4943

        @Volatile
        private var instance: IpCountryLookup? = null

        /** Blocking the first time. Without its table there are no flags, and nothing else fails. */
        fun get(context: Context): IpCountryLookup = instance ?: synchronized(this) {
            instance ?: runCatching { fromBytes(context.applicationContext.assets.open(ASSET).use { it.readBytes() }) }
                .getOrElse {
                    Log.w("OMFirewall", "There are no countries", it)
                    IpCountryLookup(emptyArray(), IntArray(0), ByteArray(0), LongArray(0), ByteArray(0))
                }
                .also { instance = it }
        }

        /** Throws if it is not a whole table. */
        fun fromBytes(bytes: ByteArray): IpCountryLookup {
            val buffer = ByteBuffer.wrap(bytes)
            require(buffer.int == MAGIC && buffer.get().toInt() == 1) { "Not a table of countries" }
            val countries = Array(buffer.get().toInt() and 0xFF) {
                String(charArrayOf(buffer.get().toInt().toChar(), buffer.get().toInt().toChar()))
            }
            fun owners(count: Int) = ByteArray(count).also { owners ->
                buffer.get(owners)
                require(owners.all { (it.toInt() and 0xFF) <= countries.size }) { "A country that is not there" }
            }
            val starts4 = IntArray(buffer.int) { buffer.int xor Int.MIN_VALUE }
            val owners4 = owners(starts4.size)
            val starts6 = LongArray(buffer.int) { buffer.long xor Long.MIN_VALUE }
            return IpCountryLookup(countries, starts4, owners4, starts6, owners(starts6.size))
        }

        /** "US" is 🇺🇸: each letter has its own character. A house for [LAN], the world for the unknown. */
        fun flag(country: String?): String = when {
            country == LAN -> "\uD83C\uDFE0"
            country == null || country.length != 2 || country.any { it !in 'A'..'Z' } -> "\uD83C\uDF10"
            else -> country.map { String(Character.toChars(0x1F1E6 + (it - 'A'))) }.joinToString("")
        }

        /** In the language of the phone. */
        fun name(country: String): String = Locale("", country).displayCountry.ifEmpty { country }

        /** The 4 or 16 bytes of an address as text. Never a name, so nothing is looked up. */
        fun parse(address: String): ByteArray? {
            val plain = address.removePrefix("[").removeSuffix("]").substringBefore('%')
            return if (':' in plain) parseIpv6(plain) else parseIpv4(plain)
        }

        private fun parseIpv4(text: String): ByteArray? {
            val parts = text.split('.')
            if (parts.size != 4) return null
            return ByteArray(4) { i ->
                val part = parts[i]
                if (part.length !in 1..3 || part.any { it !in '0'..'9' }) return null
                part.toInt().also { if (it > 255) return null }.toByte()
            }
        }

        private fun parseIpv6(text: String): ByteArray? {
            var groups = text
            var end: ByteArray? = null
            if ('.' in text) {
                end = parseIpv4(text.substringAfterLast(':')) ?: return null
                // Two groups that hold its place.
                groups = text.substringBeforeLast(':') + ":0:0"
            }
            val halves = groups.split("::")
            if (halves.size > 2) return null
            val (head, tail) = listOf(halves[0], halves.getOrElse(1) { "" }).map { half ->
                if (half.isEmpty()) emptyList() else half.split(':').map { group ->
                    if (group.length !in 1..4 || group.any { Character.digit(it, 16) < 0 }) return null
                    group.toInt(16)
                }
            }
            val missing = 8 - head.size - tail.size
            if (if (halves.size == 1) missing != 0 else missing < 1) return null
            val bytes = ByteBuffer.allocate(16)
            (head + List(missing) { 0 } + tail).forEach { bytes.putShort(it.toShort()) }
            end?.copyInto(bytes.array(), 12)
            return bytes.array()
        }

        /** Networks with only IPv6 write the IPv4 ones inside: 64:ff9b::/96, and 2002::/16 before them. */
        internal fun ipv4Inside(address: ByteArray): ByteArray? {
            if (address.size != 16) return null
            fun startsWith(vararg start: Int) = start.indices.all { address[it].toInt() and 0xFF == start[it] }
            return when {
                startsWith(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0xFF, 0xFF) || startsWith(0, 0x64, 0xFF, 0x9B, 0, 0, 0, 0, 0, 0, 0, 0) ->
                    address.copyOfRange(12, 16)
                startsWith(0x20, 0x02) -> address.copyOfRange(2, 6)
                else -> null
            }
        }

        internal fun isLocal(address: ByteArray): Boolean {
            val first = address[0].toInt() and 0xFF
            val second = address[1].toInt() and 0xFF
            return if (address.size == 4) {
                // Private, of the operator, of the phone itself, without DHCP, or for many at once.
                first == 0 || first == 10 || first == 127 || first >= 224 || first == 192 && second == 168 ||
                    first == 172 && second in 16..31 || first == 169 && second == 254 || first == 100 && second in 64..127
            } else {
                first == 0xFF || first and 0xFE == 0xFC || first == 0xFE && second and 0xC0 == 0x80 ||
                    (0 until 15).all { address[it].toInt() == 0 }
            }
        }
    }
}
