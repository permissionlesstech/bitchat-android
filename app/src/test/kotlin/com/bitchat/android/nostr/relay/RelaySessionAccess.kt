package com.bitchat.android.nostr.relay

/** The parts behind [NostrRelayManager], for tests that set up or inspect its inner state. */
internal fun NostrRelayManager.relaySession(): RelaySession =
    NostrRelayManager::class.java.getDeclaredField("session")
        .apply { isAccessible = true }
        .get(this) as RelaySession
