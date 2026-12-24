package com.bitchat.android.nostr.dm

import com.bitchat.android.net.PublicInternet
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProtocol.MAX_DM_RELAYS

/** NIP-17 kind-10050 events, in which an account names the relays of its DM inbox. */
internal object DmRelayListEvents {
    /**
     * Validates and normalizes a public-internet `wss://` relay URL.
     *
     * Rejects non-`wss://` schemes, credentials, queries, fragments, localhost, `.local`,
     * `.internal`, `.home.arpa`, `.onion`, private/link-local/reserved IP literals, and
     * malformed URLs via [PublicInternet.httpsUrl].
     */
    fun normalizeRelayUrl(raw: String): String? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        if (!trimmed.startsWith("wss://", ignoreCase = true)) return null
        if ('?' in trimmed || '#' in trimmed) return null

        val httpsEquivalent = "https://" + trimmed.substring(6)
        val parsed = PublicInternet.httpsUrl(httpsEquivalent) ?: return null
        if (parsed.encodedQuery != null || parsed.fragment != null) return null

        val portSuffix = if (parsed.port != 443) ":${parsed.port}" else ""
        val normalizedPath = parsed.encodedPath.let { path ->
            if (path == "/") "" else path.trimEnd('/')
        }
        return "wss://${parsed.host}$portSuffix$normalizedPath"
    }

    /**
     * Create a signed NIP-17 kind-10050 DM relay list event.
     * Filters to valid public `wss://` relay URLs, deduplicates, and caps at [MAX_DM_RELAYS].
     */
    fun createDmRelayListEvent(
        relayUrls: List<String>,
        senderIdentity: NostrIdentity,
        createdAt: Int
    ): NostrEvent {
        val sanitized = relayUrls
            .mapNotNull(::normalizeRelayUrl)
            .distinct()
            .take(MAX_DM_RELAYS)
        val tags = sanitized.map { listOf("relay", it) }
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex.lowercase(),
            createdAt = createdAt,
            kind = NostrKind.DM_RELAY_LIST,
            tags = tags,
            content = ""
        )
        return event.sign(senderIdentity.privateKeyHex)
    }

    /**
     * Parses valid public `wss://` relay URLs from a verified NIP-17 kind-10050 event.
     * Returns an empty list if kind or signature verification fails.
     */
    fun parseDmRelayList(event: NostrEvent): List<String> {
        if (event.kind != NostrKind.DM_RELAY_LIST || !event.isValidSignature()) {
            return emptyList()
        }
        val seen = LinkedHashSet<String>()
        for (tag in event.tags) {
            if (tag.size >= 2 && tag[0] == "relay") {
                val normalized = normalizeRelayUrl(tag[1]) ?: continue
                seen.add(normalized)
                if (seen.size >= MAX_DM_RELAYS) break
            }
        }
        return seen.toList()
    }
}
