package com.bitchat.android.nostr

import java.net.URI

/**
 * Normalize a Nostr relay URL the way iOS [NostrRelayURL] does.
 *
 * Bare hostnames get a default scheme (usually `wss`). Clearnet relays require
 * TLS (`wss` / `https`); plaintext `ws` / `http` is only permitted for `.onion`
 * hidden services and local loopback hosts (`localhost`, `127.0.0.1`, `[::1]`).
 * Hosts are lowercased; default ports and a lone `/` path are stripped so stored
 * values compare exactly against connection keys.
 */
object NostrRelayURL {
    fun normalized(rawValue: String, defaultScheme: String? = null): String? {
        var value = rawValue.trim()
        if (value.isEmpty()) return null

        if (!value.contains("://") && defaultScheme != null) {
            value = "$defaultScheme://$value"
        }

        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return null
        }

        if (uri.rawUserInfo != null || uri.rawFragment != null) return null

        val rawScheme = uri.scheme?.lowercase() ?: return null
        val rawHost = uri.host?.lowercase() ?: return null
        if (rawHost.isEmpty()) return null

        val (scheme, dropPort) = when (rawScheme) {
            "wss", "https" -> "wss" to 443
            "ws", "http" -> {
                if (!allowsPlaintextWebSocket(rawHost)) return null
                "ws" to 80
            }
            else -> return null
        }

        val port = uri.port.takeIf { it > 0 && it != dropPort }
        // rawPath / rawQuery keep percent escapes. URI.path and URI.query decode them, so
        // `?token=a%26b` would split into two parameters and `/private%23relay` would become a fragment.
        var path = uri.rawPath.orEmpty()
        if (path == "/") path = ""
        val query = uri.rawQuery?.takeIf { it.isNotEmpty() }?.let { "?$it" }.orEmpty()
        val portPart = port?.let { ":$it" }.orEmpty()

        return "$scheme://$rawHost$portPart$path$query"
    }

    private fun allowsPlaintextWebSocket(lowercaseHost: String): Boolean {
        val host = lowercaseHost.trimEnd('.')
        return host == "localhost" ||
            host == "127.0.0.1" ||
            host == "[::1]" ||
            host == "::1" ||
            (host.endsWith(".onion") && host.length > ".onion".length)
    }
}
