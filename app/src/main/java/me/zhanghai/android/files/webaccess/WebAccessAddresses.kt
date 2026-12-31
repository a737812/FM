/*
 * Copyright (c) 2026 OpenManager
 * All Rights Reserved.
 */

package me.zhanghai.android.files.webaccess

import java.net.Inet4Address
import java.net.NetworkInterface

/** The addresses other devices can reach this phone at: Wi-Fi, its hotspot, a USB cable... (#46). */
object WebAccessAddresses {
    /** In the order they are offered. */
    enum class Kind { WIFI, ETHERNET, HOTSPOT, USB, BLUETOOTH, OTHER }

    data class Address(val host: String, val kind: Kind)

    /** [wifiHost]: the address in the Wi-Fi network the phone is connected to, if any. */
    fun find(wifiHost: String?): List<Address> {
        val found = ArrayList<Pair<String, String>>()
        try {
            for (network in NetworkInterface.getNetworkInterfaces() ?: return emptyList()) {
                if (!network.isUp || network.isLoopback) continue
                for (address in network.inetAddresses) {
                    if (address is Inet4Address && address.isSiteLocalAddress) {
                        found.add(network.name to address.hostAddress!!)
                    }
                }
            }
        } catch (_: Exception) {
            // Networks come and go while they are listed: the next time will tell.
        }
        return choose(found, wifiHost)
    }

    /** From pairs of an interface's name and its address. */
    fun choose(found: List<Pair<String, String>>, wifiHost: String?): List<Address> =
        found.mapNotNull { (name, host) -> kindOf(name, host == wifiHost)?.let { Address(host, it) } }
            .distinctBy { it.host }.sortedBy { it.kind }

    /** Null for the mobile network, where nobody can connect to the phone. */
    fun kindOf(name: String, isWifiConnection: Boolean): Kind? {
        fun startsWith(vararg prefixes: String) = prefixes.any { name.startsWith(it) }
        return when {
            isWifiConnection -> Kind.WIFI
            startsWith("rmnet", "r_rmnet", "rev_rmnet", "v4-", "ccmni", "cc3mni", "pdp", "clat", "dummy", "lo", "ip6", "sit") -> null
            startsWith("ap", "swlan", "softap", "wigig", "wl0.") -> Kind.HOTSPOT
            // An own address in the interface of the Wi-Fi, without being connected to any network.
            startsWith("wlan") -> Kind.HOTSPOT
            startsWith("rndis", "usb", "ncm") -> Kind.USB
            startsWith("eth") -> Kind.ETHERNET
            startsWith("bt-pan", "bnep") -> Kind.BLUETOOTH
            else -> Kind.OTHER
        }
    }

    /** What a phone's camera reads to join a Wi-Fi network. */
    fun wifiQrText(name: String, password: String?): String {
        fun escape(text: String) = text.replace(Regex("""([\\;,:"])"""), """\\$1""")
        return if (password.isNullOrEmpty()) "WIFI:T:nopass;S:${escape(name)};;"
        else "WIFI:T:WPA;S:${escape(name)};P:${escape(password)};;"
    }
}
