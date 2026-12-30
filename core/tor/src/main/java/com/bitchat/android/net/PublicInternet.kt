package com.bitchat.android.net

import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * Guards requests whose URL was chosen by somebody else, so that a message cannot make this device
 * contact itself, its local network or a cloud metadata service.
 */
object PublicInternet {
    private val PLAIN_HOST = Regex("[a-z0-9._-]+")
    private val DOTTED_IPV4 = Regex("""(0|[1-9]\d{0,2})(\.(0|[1-9]\d{0,2})){3}""")
    private val LOCAL_SUFFIXES = listOf("localhost", "local", "internal", "home.arpa", "onion")

    /** Parses [raw] if it is an HTTPS URL without credentials on a public host. */
    fun httpsUrl(raw: String): HttpUrl? = raw.toHttpUrlOrNull()?.takeIf { url ->
        url.isHttps && url.username.isEmpty() && url.password.isEmpty() && isPublicHost(url.host)
    }

    /**
     * Resolver for direct connections that also rejects public names pointing at private addresses.
     * Behind Tor the exit node resolves names, so this is never consulted there.
     *
     * Some VPN apps answer every name with a placeholder in 198.18.0.0/15 and connect by name
     * themselves. No local network uses that range, so it is let through here, though not in a URL.
     */
    val dns: Dns = object : Dns {
        override fun lookup(hostname: String): List<InetAddress> =
            Dns.SYSTEM.lookup(hostname).filter { isPublicAddress(it) || isVpnPlaceholder(it) }.ifEmpty {
                throw UnknownHostException("No public address")
            }
    }

    private fun isVpnPlaceholder(address: InetAddress): Boolean =
        address is Inet4Address && address.address.let { it[0] == 198.toByte() && it[1] in 18..19 }

    private fun isPublicHost(rawHost: String): Boolean {
        if (':' in rawHost) {
            // An IPv6 literal. HttpUrl has already validated it, so this cannot trigger a lookup.
            return isPublicAddress(InetAddress.getByName(rawHost))
        }
        val host = rawHost.lowercase().removeSuffix(".")
        if (!PLAIN_HOST.matches(host) || '.' !in host || host.startsWith(".") || host.endsWith(".")) {
            return false
        }
        if (LOCAL_SUFFIXES.any { host == it || host.endsWith(".$it") }) return false
        if (host.substringAfterLast('.').first().isDigit()) {
            // No public TLD starts with a digit, so this is an IPv4 address. Refuse the hex, octal
            // and shortened spellings that some resolvers accept.
            if (!DOTTED_IPV4.matches(host) || host.split('.').any { it.toInt() > 255 }) return false
            return isPublicAddress(InetAddress.getByName(host))
        }
        return true
    }

    internal fun isPublicAddress(address: InetAddress): Boolean {
        val bytes = address.address.map { it.toInt() and 0xFF }
        return when (address) {
            is Inet4Address -> isPublicIpv4(bytes[0], bytes[1], bytes[2])
            is Inet6Address -> isPublicIpv6(bytes)
            else -> false
        }
    }

    private fun isPublicIpv4(a: Int, b: Int, c: Int): Boolean = when {
        a == 0 || a == 10 || a == 127 || a >= 224 -> false
        a == 100 && b in 64..127 -> false // Carrier-grade NAT
        a == 169 && b == 254 -> false // Link-local, cloud metadata
        a == 172 && b in 16..31 -> false
        a == 192 && b == 168 -> false
        a == 192 && b == 0 && (c == 0 || c == 2) -> false // Protocol assignments, documentation
        a == 198 && (b == 18 || b == 19) -> false // Benchmarking
        a == 198 && b == 51 && c == 100 -> false // Documentation
        a == 203 && b == 0 && c == 113 -> false // Documentation
        else -> true
    }

    /** Only global unicast (2000::/3), minus the blocks in it that tunnel or are reserved. */
    private fun isPublicIpv6(bytes: List<Int>): Boolean = when {
        bytes[0] and 0xE0 != 0x20 -> false
        bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] < 0x02 -> false // 2001::/23, includes Teredo
        bytes[0] == 0x20 && bytes[1] == 0x01 && bytes[2] == 0x0D && bytes[3] == 0xB8 -> false
        bytes[0] == 0x20 && bytes[1] == 0x02 -> false // 6to4
        else -> true
    }
}
