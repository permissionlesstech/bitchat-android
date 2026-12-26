package com.bitchat.android.nostr.geohash

import android.util.Log
import com.bitchat.android.nostr.relay.DEFAULT_RELAYS
import com.bitchat.android.nostr.relay.RelayConnector
import com.bitchat.android.nostr.relay.RelayLeaseRegistry
import com.bitchat.android.nostr.relay.UnusedRelayReleaser
import com.bitchat.android.nostr.relay.isNetworkActionAllowed
import com.bitchat.android.nostr.relay.runNetworkAction

/** Picks the relays closest to a geohash, and keeps them connected for a channel or a lease. */
internal class GeohashRelays(
    private val leases: RelayLeaseRegistry,
    private val connector: RelayConnector,
    private val releaser: UnusedRelayReleaser,
    private val closestRelaysForGeohash: (String, Int) -> List<String>
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    fun ensureGeohashRelaysConnected(
        geohash: String,
        nRelays: Int,
        includeDefaults: Boolean,
        liveLocationToken: Long?
    ) {
        if (!isNetworkActionAllowed(liveLocationToken)) return
        try {
            val nearest = closestRelaysForGeohash(geohash, nRelays)
            val selected = if (includeDefaults) {
                (nearest + DEFAULT_RELAYS).toSet()
            } else nearest.toSet()
            if (selected.isEmpty()) {
                Log.w(TAG, "No relays selected for a geohash")
                return
            }
            runNetworkAction(liveLocationToken) {
                leases.routeGeohash(geohash, selected, liveLocationToken)
                connector.ensureConnectionsFor(selected, liveLocationToken)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to ensure geohash relays")
        }
    }

    fun acquireGeohashRelayLease(
        leaseKey: String,
        geohashes: Collection<String>,
        nRelays: Int,
        includeDefaults: Boolean,
        liveLocationToken: Long?
    ): List<String> {
        if (leaseKey.isBlank() || geohashes.isEmpty()) return emptyList()
        if (!isNetworkActionAllowed(liveLocationToken)) return emptyList()
        val selected = linkedSetOf<String>()
        try {
            geohashes.forEach { geohash ->
                selected.addAll(closestRelaysForGeohash(geohash, nRelays))
            }
            if (includeDefaults) {
                selected.addAll(DEFAULT_RELAYS)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve leased geohash relays")
            return emptyList()
        }
        if (selected.isEmpty()) return emptyList()

        var previousUrls: Set<String> = emptySet()
        val allowed = runNetworkAction(liveLocationToken) {
            previousUrls = leases.putOwnerLease(leaseKey, selected, liveLocationToken)
            connector.ensureConnectionsFor(selected, liveLocationToken)
        }
        if (!allowed) return emptyList()
        val dropped = previousUrls - selected
        if (dropped.isNotEmpty()) {
            releaser.releaseUnusedLeasedRelays(dropped)
        }
        return selected.toList()
    }

    fun releaseRelayLease(leaseKey: String) {
        val removedRelayUrls = leases.removeOwnerLease(leaseKey) ?: return
        if (removedRelayUrls.isNotEmpty()) {
            releaser.releaseUnusedLeasedRelays(removedRelayUrls)
        }
    }
}
