package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.nostr.relay.NostrRelayManager.Companion.MAX_EPHEMERAL_UPLINK_RELAYS
import com.bitchat.android.nostr.relay.NostrRelayManager.Companion.MAX_EPHEMERAL_UPLINK_RELAYS_WITH_PENDING
import com.bitchat.android.nostr.relay.RelayLeaseRegistry.EphemeralRelayEntry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Holds relays for one-shot bridge and gateway events: at most [MAX_EPHEMERAL_UPLINK_RELAYS],
 * released when idle. The entries live in [RelayLeaseRegistry] and are guarded by their map.
 */
internal class EphemeralRelayUplinks(
    private val scope: CoroutineScope,
    private val leases: RelayLeaseRegistry,
    private val messageQueue: NostrPendingEventQueue,
    private val statuses: RelayStatusList,
    private val connector: RelayConnector,
    private val releaser: UnusedRelayReleaser,
    private val closestRelaysForGeohash: (String, Int) -> List<String>,
    private val ephemeralUplinkIdleTimeoutMs: Long
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    private val ephemeralUplinkRelays = leases.ephemeralUplinkRelays

    fun acquireEphemeralGeohashRelays(
        geohash: String,
        nRelays: Int,
        includeDefaults: Boolean,
        liveLocationToken: Long?,
        owner: String?
    ): List<String> {
        if (!isNetworkActionAllowed(liveLocationToken)) return emptyList()
        val selected = try {
            val nearest = closestRelaysForGeohash(geohash, nRelays)
            if (includeDefaults) (nearest + DEFAULT_RELAYS).toSet() else nearest.toSet()
        } catch (e: Exception) {
            Log.e(TAG, "Failed to resolve ephemeral geohash relays")
            return emptyList()
        }
        if (selected.isEmpty()) return emptyList()

        val ownerKey = owner ?: ""
        val evicted = mutableListOf<String>()
        val allowed = runNetworkAction(liveLocationToken) {
            val needsEphemeralSlot = selected.filterNot { url ->
                url in DEFAULT_RELAYS ||
                    url in leases.nonLiveRelayUrls ||
                    leases.hasOwnerLeaseFor(url) ||
                    // A relay already held by a live-location channel keeps its live gating
                    // and is never promoted into a non-live ephemeral slot.
                    (liveLocationToken == null && leases.isLiveLocationRelay(url))
            }
            if (needsEphemeralSlot.isNotEmpty()) {
                synchronized(ephemeralUplinkRelays) {
                    needsEphemeralSlot.forEach { url ->
                        val existing = ephemeralUplinkRelays[url]
                        if (existing != null) {
                            existing.owners.add(ownerKey)
                            if (liveLocationToken != null && existing.liveLocationToken != null) {
                                existing.liveLocationToken = liveLocationToken
                            }
                            scheduleEphemeralIdleReleaseLocked(url, existing)
                        } else {
                            val entry = EphemeralRelayEntry(
                                owners = mutableSetOf(ownerKey),
                                liveLocationToken = liveLocationToken
                            )
                            ephemeralUplinkRelays[url] = entry
                            scheduleEphemeralIdleReleaseLocked(url, entry)
                        }
                        if (liveLocationToken != null &&
                            url !in leases.nonLiveRelayUrls &&
                            !leases.hasNonLiveLeaseFor(url)
                        ) {
                            leases.addLiveLocationRelay(url, liveLocationToken)
                        }
                    }
                    val requested = needsEphemeralSlot.toSet()
                    val iterator = ephemeralUplinkRelays.entries.iterator()
                    while (ephemeralUplinkRelays.size > MAX_EPHEMERAL_UPLINK_RELAYS && iterator.hasNext()) {
                        val (url, entry) = iterator.next()
                        if (url in requested) continue
                        if (ephemeralUplinkRelays.size <= MAX_EPHEMERAL_UPLINK_RELAYS_WITH_PENDING &&
                            messageQueue.hasPendingFor(url)
                        ) {
                            continue
                        }
                        entry.idleReleaseJob?.cancel()
                        messageQueue.removeRelayForOwners(url, entry.owners)
                        iterator.remove()
                        evicted += url
                    }
                }
            }
            connector.ensureConnectionsFor(selected, liveLocationToken)
        }
        if (evicted.isNotEmpty()) {
            releaser.releaseUnusedLeasedRelays(evicted)
        }
        return if (allowed) selected.toList() else emptyList()
    }

    private fun scheduleEphemeralIdleReleaseLocked(url: String, entry: EphemeralRelayEntry) {
        entry.idleReleaseJob?.cancel()
        val timeoutMs = ephemeralUplinkIdleTimeoutMs
        if (timeoutMs <= 0L) return
        entry.idleReleaseJob = scope.launch {
            delay(timeoutMs)
            val shouldRelease = synchronized(ephemeralUplinkRelays) {
                val current = ephemeralUplinkRelays[url]
                if (current !== entry) return@synchronized false
                val connected = statuses.isAnyRelayConnected(listOf(url))
                if (connected && messageQueue.hasPendingFor(url)) {
                    scheduleEphemeralIdleReleaseLocked(url, current)
                    return@synchronized false
                }
                messageQueue.removeRelayForOwners(url, current.owners)
                ephemeralUplinkRelays.remove(url)
                true
            }
            if (shouldRelease) {
                releaser.releaseUnusedLeasedRelays(listOf(url))
            }
        }
    }

    fun onEphemeralRelayDelivered(relayUrl: String) {
        synchronized(ephemeralUplinkRelays) {
            val entry = ephemeralUplinkRelays[relayUrl] ?: return
            if (!messageQueue.hasPendingFor(relayUrl)) {
                scheduleEphemeralIdleReleaseLocked(relayUrl, entry)
            }
        }
    }

    fun releaseEphemeralRelays(owner: String) {
        val toRelease = mutableListOf<String>()
        synchronized(ephemeralUplinkRelays) {
            val iterator = ephemeralUplinkRelays.entries.iterator()
            while (iterator.hasNext()) {
                val (url, entry) = iterator.next()
                entry.owners.remove(owner)
                if (entry.owners.isEmpty()) {
                    entry.idleReleaseJob?.cancel()
                    iterator.remove()
                    toRelease += url
                }
            }
        }
        if (toRelease.isNotEmpty()) {
            releaser.releaseUnusedLeasedRelays(toRelease)
        }
    }
}
