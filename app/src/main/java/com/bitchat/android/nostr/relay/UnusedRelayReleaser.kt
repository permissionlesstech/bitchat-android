package com.bitchat.android.nostr.relay

import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionInfo

/** Disconnects relays once no route, lease or subscription needs them any more. */
internal class UnusedRelayReleaser(
    private val leases: RelayLeaseRegistry,
    private val sockets: RelaySockets,
    private val statuses: RelayStatusList,
    private val reconnects: RelayReconnectScheduler,
    private val activeSubscriptions: Map<String, SubscriptionInfo>
) {
    /**
     * Disconnect relays that nothing else needs: not a default relay, not routed for a geohash,
     * not leased/ephemeral, and not targeted by any remaining subscription.
     */
    fun releaseRelays(relayUrls: Collection<String>) {
        val releasable = unneeded(relayUrls)
        if (releasable.isEmpty()) return
        releasable.forEach { url ->
            disconnect(url)
            leases.nonLiveRelayUrls.remove(url)
        }
        finishRelease(releasable)
    }

    /** As [releaseRelays], but also keeps relays that are in use without location meaning. */
    fun releaseUnusedLeasedRelays(relayUrls: Collection<String>) {
        if (relayUrls.isEmpty()) return
        val releasable = unneeded(relayUrls) - leases.nonLiveRelayUrls
        if (releasable.isEmpty()) return
        releasable.forEach { url ->
            disconnect(url)
            leases.removeLiveLocationRelay(url)
        }
        finishRelease(releasable)
    }

    private fun unneeded(relayUrls: Collection<String>): Set<String> {
        val routed = leases.routedRelays()
        val targeted = buildSet {
            activeSubscriptions.values.forEach { info -> info.targetRelayUrls?.let { addAll(it) } }
        }
        val leased = leases.leasedRelays()
        val ephemeral = synchronized(leases.ephemeralUplinkRelays) { leases.ephemeralUplinkRelays.keys.toSet() }
        val dmExtras = synchronized(leases.directMessageExtraRelayUrls) {
            leases.directMessageExtraRelayUrls.keys.toSet()
        }
        return relayUrls.toSet() -
            DEFAULT_RELAYS.toSet() -
            routed -
            targeted -
            leased -
            ephemeral -
            dmExtras
    }

    private fun disconnect(relayUrl: String) {
        reconnects.cancel(relayUrl)
        sockets.connections.remove(relayUrl)?.close(1000, "Released")
        sockets.subscriptions.remove(relayUrl)
    }

    private fun finishRelease(relayUrls: Set<String>) {
        statuses.remove(relayUrls)
        statuses.updateRelaysList()
        statuses.updateConnectionStatus()
        reconnects.wakeDegradedBackgroundRelays()
    }
}
