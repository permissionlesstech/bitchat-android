package com.bitchat.android.bridge

import com.bitchat.android.nostr.relay.NostrRelayManager

/**
 * The relay manager as the bridge uses it. It is created on first use, which cleaning up must not
 * trigger.
 */
internal class BridgeRelays(private val relayManagerProvider: () -> NostrRelayManager) {
    @Volatile
    var managerAccessed = false
        private set

    val manager: NostrRelayManager by lazy {
        managerAccessed = true
        relayManagerProvider()
    }

    fun cancelPendingRelayPublications(vararg owners: String) {
        if (!managerAccessed) return
        owners.forEach(manager::cancelPendingEvents)
    }

    fun releaseEphemeralRelays(vararg owners: String) {
        if (!managerAccessed) return
        owners.forEach(manager::releaseEphemeralRelays)
    }

    companion object {
        const val OWNER_BRIDGE = "mesh-bridge"
        const val OWNER_BRIDGE_OUTBOUND = "mesh-bridge-outbound"
        const val GEOHASH_RELAY_COUNT = 5
    }
}
