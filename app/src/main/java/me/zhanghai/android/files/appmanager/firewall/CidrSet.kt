/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.appmanager.firewall

import java.nio.ByteBuffer

/**
 * Many addresses and networks, in little memory and quick to look in. None is inside another one, as
 * the sets of the kernel want them. No Android here.
 */
class CidrSet private constructor(
    // Where each one starts, and in the last 8 bits how long its prefix is. In order.
    private val v4: LongArray,
    private val v6: List<Network6>
) {
    /** [prefix] is of 128 bits. */
    private class Network6(val high: Long, val low: Long, val prefix: Int) : Comparable<Network6> {
        override fun compareTo(other: Network6): Int = compare(other.high, other.low).let { if (it != 0) it else prefix - other.prefix }

        /** As numbers without sign. */
        fun compare(otherHigh: Long, otherLow: Long): Int {
            val first = (high xor Long.MIN_VALUE).compareTo(otherHigh xor Long.MIN_VALUE)
            return if (first != 0) first else (low xor Long.MIN_VALUE).compareTo(otherLow xor Long.MIN_VALUE)
        }

        fun contains(otherHigh: Long, otherLow: Long): Boolean = when {
            prefix == 0 -> true
            prefix <= 64 -> (high xor otherHigh) ushr (64 - prefix) == 0L
            else -> high == otherHigh && (low xor otherLow) ushr (128 - prefix) == 0L
        }
    }

    val size: Int
        get() = v4.size + v6.size

    /** The 4 or 16 bytes of [address], as [IpCountryLookup.parse] gives them. */
    fun contains(address: ByteArray): Boolean {
        val plain = IpCountryLookup.ipv4Inside(address) ?: address
        val buffer = ByteBuffer.wrap(plain)
        return if (plain.size == 4) contains4(buffer.int.toLong() and 0xFFFFFFFFL) else contains6(buffer.long, buffer.long)
    }

    private fun contains4(address: Long): Boolean {
        // After the last one that starts there or before: no prefix is that long.
        val index = -v4.binarySearch(address shl 8 or 0xFF) - 2
        return index >= 0 && contains4(v4[index], address)
    }

    private fun contains6(high: Long, low: Long): Boolean {
        val index = v6.binarySearch { if (it.compare(high, low) <= 0) -1 else 1 }
        return (-index - 2).let { it >= 0 && v6[it].contains(high, low) }
    }

    /** One in each line of a file: "1.2.3.0/24", also with the prefix of a single address. */
    fun lines(): Sequence<String> = v4.asSequence().map { network ->
        NetworkStatsAggregator.addressText(ByteBuffer.allocate(4).putInt((network ushr 8).toInt()).array()) + "/${network and 0xFF}"
    } + v6.asSequence().map { network ->
        NetworkStatsAggregator.addressText(ByteBuffer.allocate(16).putLong(network.high).putLong(network.low).array()) +
            "/${network.prefix}"
    }

    /** What was read of a line. The bits of [address] after [prefix] are zero. */
    internal class Network(val address: ByteArray, val prefix: Int)

    class Builder {
        private var v4 = LongArray(1024)
        private var count = 0
        private val v6 = ArrayList<Network6>()

        /** False: it is not an address nor a network, or it is one that must not be blocked. */
        fun add(line: String): Boolean {
            val network = parse(line) ?: return false
            val buffer = ByteBuffer.wrap(network.address)
            if (network.address.size == 4) add4((buffer.int.toLong() and 0xFFFFFFFFL) shl 8 or network.prefix.toLong())
            else v6 += Network6(buffer.long, buffer.long, network.prefix)
            return true
        }

        fun add(set: CidrSet) {
            set.v4.forEach { add4(it) }
            v6 += set.v6
        }

        private fun add4(network: Long) {
            if (count == v4.size) v4 = v4.copyOf(count * 2)
            v4[count++] = network
        }

        fun build(): CidrSet {
            // The widest one of those that start at the same place goes first, so it is enough to look at the last one.
            v4.sort(0, count)
            var kept = 0
            for (i in 0 until count) {
                if (kept == 0 || !contains4(v4[kept - 1], v4[i] ushr 8)) v4[kept++] = v4[i]
            }
            val kept6 = ArrayList<Network6>()
            for (network in v6.sorted()) {
                if (kept6.isEmpty() || !kept6.last().contains(network.high, network.low)) kept6 += network
            }
            count = kept
            return CidrSet(v4.copyOf(kept), kept6)
        }
    }

    companion object {
        /** A wider one than what anybody has is a mistake that would leave half of Internet out. */
        private const val MIN_PREFIX_4 = 8
        private const val MIN_PREFIX_6 = 16

        /**
         * Some lists bring the networks that should never come from Internet, and those are the ones at
         * home: without them there is no router, nor its DNS.
         */
        private val LOCAL = listOf(
            "0.0.0.0" to 8, "10.0.0.0" to 8, "100.64.0.0" to 10, "127.0.0.0" to 8, "169.254.0.0" to 16, "172.16.0.0" to 12,
            "192.168.0.0" to 16, "224.0.0.0" to 3, "::" to 8, "fc00::" to 7, "fe80::" to 10, "ff00::" to 8
        ).map { (address, prefix) -> Network(IpCountryLookup.parse(address)!!, prefix) }

        private fun contains4(network: Long, address: Long): Boolean =
            ((network ushr 8) xor address) ushr (32 - (network and 0xFF).toInt()) == 0L

        /** Null: it is not a network, or not one that can be blocked. */
        internal fun parse(line: String): Network? {
            val text = line.substringBefore('#').substringBefore(';').trim()
            if (text.isEmpty() || text.any { it !in '0'..'9' && it !in 'a'..'f' && it !in 'A'..'F' && it !in ".:/" }) return null
            val address = IpCountryLookup.parse(text.substringBefore('/')) ?: return null
            val bits = address.size * 8
            val prefix = if ('/' !in text) bits else {
                text.substringAfter('/').takeIf { it.length in 1..3 }?.toIntOrNull() ?: return null
            }
            if (prefix < (if (bits == 32) MIN_PREFIX_4 else MIN_PREFIX_6) || prefix > bits) return null
            for (i in address.indices) {
                val own = (prefix - i * 8).coerceIn(0, 8)
                address[i] = (address[i].toInt() and (0xFF shl (8 - own))).toByte()
            }
            return Network(address, prefix).takeIf { network -> LOCAL.none { overlap(it, network) } }
        }

        private fun overlap(one: Network, other: Network): Boolean {
            if (one.address.size != other.address.size) return false
            return (0 until minOf(one.prefix, other.prefix)).all { bit(one.address, it) == bit(other.address, it) }
        }

        private fun bit(address: ByteArray, at: Int): Int = address[at / 8].toInt() shr (7 - at % 8) and 1
    }
}
