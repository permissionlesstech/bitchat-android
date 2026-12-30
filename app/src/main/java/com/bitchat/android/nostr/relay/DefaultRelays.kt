package com.bitchat.android.nostr.relay

/**
 * Relays that carry private messages, the same set as iOS `builtInRelays`.
 *
 * A relay belongs here only if it returns the NIP-59 gift wraps (kind 1059) it accepts,
 * without NIP-42 AUTH, and works over Tor. An `OK` alone is not enough: relay.damus.io
 * acknowledges gift wraps and then never serves them.
 */
internal val DEFAULT_RELAYS = listOf(
    "wss://relay.primal.net",
    "wss://relay.ditto.pub",
    "wss://nostr.bitcoiner.social",
    "wss://nostr.data.haus"
)

/**
 * Default relay of v2.2.0 that still delivers private messages, though it refuses Tor.
 * Without it, location-channel DMs with that version share only relay.primal.net.
 * The other two defaults of v2.2.0 no longer deliver. Remove once v2.2.0 is rare.
 */
internal const val LEGACY_GEOHASH_DM_RELAY = "wss://offchain.pub"
