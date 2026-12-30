package com.bitchat.android.nostr.relay

import com.bitchat.android.geohash.LiveLocationPrivacyGate
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.Job

/**
 * Remembers what each relay is used for, and decides from that whether it may be contacted.
 *
 * Relays chosen by proximity to the live location reveal that location, so they are only allowed
 * while the consent token they were chosen under is valid.
 */
internal class RelayLeaseRegistry {
    private data class OwnerRelayLease(
        val relayUrls: Set<String>,
        val liveLocationToken: Long?
    )

    data class EphemeralRelayEntry(
        val owners: MutableSet<String>,
        var liveLocationToken: Long?,
        var idleReleaseJob: Job? = null
    )

    // Per-geohash relay selection
    private val geohashToRelays = ConcurrentHashMap<String, Set<String>>() // geohash -> relay URLs
    private val liveGeohashTokens = ConcurrentHashMap<String, Long>()
    private val liveLocationRelayTokens = ConcurrentHashMap<String, Long>()
    val nonLiveRelayUrls: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val ownerRelayLeases = ConcurrentHashMap<String, OwnerRelayLease>()
    /**
     * Bounded LRU pool for ephemeral geo-relay uplinks (e.g. peer-deposited bridge/gateway events).
     * Never promotes live-location relays into [nonLiveRelayUrls]. Guarded by itself. Its size and
     * idle timers are up to [EphemeralRelayUplinks].
     */
    val ephemeralUplinkRelays = LinkedHashMap<String, EphemeralRelayEntry>(16, 0.75f, true)
    /**
     * Recipient kind-10050 inbox relays in least-recently-used order (access-ordered), capped by
     * [DirectMessageRelays]. Guarded by itself.
     */
    val directMessageExtraRelayUrls = LinkedHashMap<String, Unit>(16, 0.75f, true)

    // --- Geohash routes ---

    fun getRelaysForGeohash(geohash: String): List<String> {
        return geohashToRelays[geohash]?.toList() ?: emptyList()
    }

    fun routeGeohash(geohash: String, relayUrls: Set<String>, liveLocationToken: Long?) {
        geohashToRelays[geohash] = relayUrls
        if (liveLocationToken == null) {
            liveGeohashTokens.remove(geohash)
            nonLiveRelayUrls.addAll(relayUrls)
        } else {
            liveGeohashTokens[geohash] = liveLocationToken
            relayUrls.forEach { relayUrl ->
                if (relayUrl !in nonLiveRelayUrls) {
                    liveLocationRelayTokens[relayUrl] = liveLocationToken
                }
            }
        }
    }

    fun clearGeohashRoutes() {
        geohashToRelays.clear()
    }

    fun routedRelays(): Set<String> = buildSet { geohashToRelays.values.forEach { addAll(it) } }

    // --- Relays without location meaning ---

    /**
     * Allows [relayUrls] without a live-location token and returns those it could allow. A relay
     * held only for a live-location channel keeps its live gating.
     */
    fun addNonLiveRelays(relayUrls: Collection<String>): Set<String> {
        val connectable = relayUrls.filterTo(mutableSetOf()) {
            !liveLocationRelayTokens.containsKey(it) || it in nonLiveRelayUrls
        }
        nonLiveRelayUrls.addAll(connectable)
        return connectable
    }

    // --- Relays that depend on the live location ---

    fun isLiveLocationRelay(relayUrl: String): Boolean = liveLocationRelayTokens.containsKey(relayUrl)

    fun addLiveLocationRelay(relayUrl: String, liveLocationToken: Long) {
        liveLocationRelayTokens[relayUrl] = liveLocationToken
    }

    fun removeLiveLocationRelay(relayUrl: String) {
        liveLocationRelayTokens.remove(relayUrl)
    }

    fun clearLiveLocationRelays() {
        liveLocationRelayTokens.clear()
    }

    // --- Owner-scoped leases ---

    /** Returns the relays of the lease that this one replaces. */
    fun putOwnerLease(leaseKey: String, relayUrls: Set<String>, liveLocationToken: Long?): Set<String> {
        val previousUrls = ownerRelayLeases.put(
            leaseKey,
            OwnerRelayLease(relayUrls = relayUrls.toSet(), liveLocationToken = liveLocationToken)
        )?.relayUrls ?: emptySet()
        if (liveLocationToken != null) {
            relayUrls.forEach { relayUrl ->
                if (relayUrl !in nonLiveRelayUrls && !hasNonLiveLeaseExcluding(relayUrl, leaseKey)) {
                    liveLocationRelayTokens[relayUrl] = liveLocationToken
                }
            }
        }
        return previousUrls
    }

    fun removeOwnerLease(leaseKey: String): Set<String>? = ownerRelayLeases.remove(leaseKey)?.relayUrls

    fun leasedRelays(): Set<String> = buildSet { ownerRelayLeases.values.forEach { addAll(it.relayUrls) } }

    fun hasOwnerLeaseFor(relayUrl: String): Boolean =
        ownerRelayLeases.values.any { relayUrl in it.relayUrls }

    private fun hasNonLiveLeaseExcluding(relayUrl: String, excludedLeaseKey: String): Boolean {
        if (ownerRelayLeases.any { (key, lease) ->
                key != excludedLeaseKey && lease.liveLocationToken == null && relayUrl in lease.relayUrls
            }
        ) {
            return true
        }
        return synchronized(ephemeralUplinkRelays) {
            ephemeralUplinkRelays[relayUrl]?.let { it.liveLocationToken == null } == true
        }
    }

    fun hasNonLiveLeaseFor(relayUrl: String): Boolean {
        if (ownerRelayLeases.values.any { it.liveLocationToken == null && relayUrl in it.relayUrls }) {
            return true
        }
        return synchronized(ephemeralUplinkRelays) {
            ephemeralUplinkRelays[relayUrl]?.let { it.liveLocationToken == null } == true
        }
    }

    /**
     * Fail-closed relay connection authorization:
     * - Relays in [nonLiveRelayUrls] (defaults, teleported geohashes, globe sweeps) connect
     *   without a live-location token.
     * - Any relay tracked in [liveLocationRelayTokens] MUST carry an active, currently-tracked
     *   token accepted by [LiveLocationPrivacyGate]; live gating always takes precedence over
     *   ephemeral/bridge leases.
     * - Non-live owner-scoped or ephemeral bridge leases connect without a live-location token
     *   while their lease remains active.
     * - Any other relay fails closed.
     */
    fun authorizeRelayConnection(
        relayUrl: String,
        explicitToken: Long? = null
    ): Pair<Boolean, Long?> {
        if (relayUrl in nonLiveRelayUrls) return true to null
        val trackedToken = liveLocationRelayTokens[relayUrl]
        if (trackedToken != null) {
            val token = explicitToken ?: trackedToken
            return if (token == trackedToken && LiveLocationPrivacyGate.accepts(token)) {
                true to token
            } else {
                false to null
            }
        }
        if (hasNonLiveLeaseFor(relayUrl)) return true to null
        return false to null
    }

    // --- Teardown ---

    /**
     * Drops the routes and leases that depend on the live location and returns the relays that were
     * used for nothing else. The caller disconnects those, then calls [clearLiveLocationRelays].
     */
    fun revokeLiveLocation(messageQueue: NostrPendingEventQueue): Set<String> {
        liveGeohashTokens.keys.forEach(geohashToRelays::remove)
        liveGeohashTokens.clear()

        val liveLeasedRelayUrls = mutableSetOf<String>()
        ownerRelayLeases.entries.removeIf { (_, lease) ->
            if (lease.liveLocationToken != null) {
                liveLeasedRelayUrls.addAll(lease.relayUrls)
                true
            } else {
                false
            }
        }
        synchronized(ephemeralUplinkRelays) {
            val iterator = ephemeralUplinkRelays.entries.iterator()
            while (iterator.hasNext()) {
                val (url, entry) = iterator.next()
                if (entry.liveLocationToken != null ||
                    (liveLocationRelayTokens.containsKey(url) && !messageQueue.hasPendingFor(url))
                ) {
                    entry.idleReleaseJob?.cancel()
                    iterator.remove()
                    liveLeasedRelayUrls.add(url)
                }
            }
        }
        val remainingNonLiveLeased = buildSet {
            ownerRelayLeases.values.forEach { if (it.liveLocationToken == null) addAll(it.relayUrls) }
            synchronized(ephemeralUplinkRelays) {
                ephemeralUplinkRelays.forEach { (url, entry) ->
                    if (entry.liveLocationToken == null) add(url)
                }
            }
        }

        return (liveLocationRelayTokens.keys + liveLeasedRelayUrls)
            .filterNotTo(mutableSetOf()) { it in nonLiveRelayUrls || it in remainingNonLiveLeased }
    }

    /** Forgets everything but the default relays. Geohash routes are cleared separately. */
    fun forgetSession() {
        liveGeohashTokens.clear()
        liveLocationRelayTokens.clear()
        ownerRelayLeases.clear()
        synchronized(ephemeralUplinkRelays) {
            ephemeralUplinkRelays.values.forEach { it.idleReleaseJob?.cancel() }
            ephemeralUplinkRelays.clear()
        }
        synchronized(directMessageExtraRelayUrls) { directMessageExtraRelayUrls.clear() }
        nonLiveRelayUrls.retainAll(DEFAULT_RELAYS.toSet())
    }
}
