package com.bitchat.android.nostr

data class GeoRelayRoute(val geohash: String, val primaryCount: Int = 5, val includeDefaults: Boolean = false)

/**
 * Thread-safe bounded queue of relay deliveries awaiting a usable WebSocket.
 *
 * Queue entries have a local ID rather than using the Nostr event ID: the same signed event may be
 * intentionally published more than once with different relay sets or privacy provenance.
 */
internal class NostrPendingEventQueue(
    private val capacity: Int,
    private val monotonicClockMs: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    init {
        require(capacity > 0)
    }

    data class Delivery(
        val queueId: Long,
        val event: NostrEvent,
        val liveLocationToken: Long?,
        val owner: String? = null,
        val deliveryGuard: (() -> Boolean)? = null
    )

    private data class Entry(
        val queueId: Long,
        val event: NostrEvent,
        val pendingRelayUrls: MutableSet<String>,
        val liveLocationToken: Long?,
        val owner: String? = null,
        val deliveryGuard: (() -> Boolean)? = null,
        val expiresAtMonoMs: Long? = null,
        val geoRoute: GeoRelayRoute? = null,
        val deliveredRelayUrls: MutableSet<String> = mutableSetOf()
    )

    private val lock = Any()
    private val entries = ArrayDeque<Entry>()
    private var nextQueueId = 1L

    fun enqueue(
        event: NostrEvent,
        relayUrls: Collection<String>,
        liveLocationToken: Long?,
        owner: String? = null,
        deliveryGuard: (() -> Boolean)? = null,
        expiresAtMonoMs: Long? = null,
        geoRoute: GeoRelayRoute? = null
    ): Long? {
        val pendingRelays = relayUrls.filterTo(linkedSetOf()) { it.isNotBlank() }
        if (pendingRelays.isEmpty() && geoRoute == null) return null

        return synchronized(lock) {
            val nowMono = monotonicClockMs()
            pruneExpiredLocked(nowMono)
            if (expiresAtMonoMs != null && expiresAtMonoMs <= nowMono) return null
            if (entries.size >= capacity) entries.removeFirst()
            val queueId = nextQueueId++
            entries.addLast(
                Entry(
                    queueId = queueId,
                    event = event,
                    pendingRelayUrls = pendingRelays,
                    liveLocationToken = liveLocationToken,
                    owner = owner,
                    deliveryGuard = deliveryGuard,
                    expiresAtMonoMs = expiresAtMonoMs,
                    geoRoute = geoRoute
                )
            )
            queueId
        }
    }

    fun pendingForRelay(relayUrl: String): List<Delivery> = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        entries
            .asSequence()
            .filter { relayUrl in it.pendingRelayUrls }
            .map {
                Delivery(
                    queueId = it.queueId,
                    event = it.event,
                    liveLocationToken = it.liveLocationToken,
                    owner = it.owner,
                    deliveryGuard = it.deliveryGuard
                )
            }
            .toList()
    }

    fun hasPendingFor(relayUrl: String): Boolean = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        entries.any { relayUrl in it.pendingRelayUrls }
    }

    fun isPending(queueId: Long, relayUrl: String): Boolean = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        entries.any { it.queueId == queueId && relayUrl in it.pendingRelayUrls }
    }

    fun markDelivered(queueId: Long, relayUrl: String) {
        synchronized(lock) {
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                if (entry.queueId != queueId) continue
                if (!entry.pendingRelayUrls.remove(relayUrl)) return
                entry.deliveredRelayUrls.add(relayUrl)
                if (entry.pendingRelayUrls.isEmpty()) iterator.remove()
                return
            }
        }
    }

    fun remove(queueId: Long) {
        synchronized(lock) {
            entries.removeAll { it.queueId == queueId }
        }
    }

    fun removeByOwner(owner: String) {
        synchronized(lock) {
            entries.removeAll { it.owner == owner }
        }
    }

    /** Removes [relayUrl] from pending deliveries owned by any owner in [owners]. */
    fun removeRelayForOwners(relayUrl: String, owners: Set<String>) {
        if (owners.isEmpty()) return
        synchronized(lock) {
            val iterator = entries.iterator()
            while (iterator.hasNext()) {
                val entry = iterator.next()
                val entryOwner = entry.owner ?: ""
                if (entryOwner in owners) {
                    entry.pendingRelayUrls.remove(relayUrl)
                    if (entry.pendingRelayUrls.isEmpty()) iterator.remove()
                }
            }
        }
    }

    /** Replace geographic destinations without replaying to already-written relays. */
    fun rerouteGeohashEvents(lookup: (GeoRelayRoute) -> Collection<String>): Set<String> = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        val targets = mutableSetOf<String>()
        val iterator = entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val route = entry.geoRoute ?: continue
            val selected = lookup(route).toSet()
            entry.pendingRelayUrls.clear()
            entry.pendingRelayUrls.addAll(selected - entry.deliveredRelayUrls)
            targets.addAll(entry.pendingRelayUrls)
            if (selected.isNotEmpty() && entry.pendingRelayUrls.isEmpty()) iterator.remove()
        }
        targets
    }

    fun pendingRelayUrls(): Set<String> = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        entries.flatMapTo(mutableSetOf()) { it.pendingRelayUrls }
    }

    fun pendingGeoRoutes(): List<Pair<GeoRelayRoute, Long?>> = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        entries.mapNotNull { entry -> entry.geoRoute?.let { it to entry.liveLocationToken } }
    }

    fun removeLiveLocationEvents() {
        synchronized(lock) {
            entries.removeAll { it.liveLocationToken != null }
        }
    }

    fun clear() {
        synchronized(lock) {
            entries.clear()
        }
    }

    internal fun size(): Int = synchronized(lock) {
        pruneExpiredLocked(monotonicClockMs())
        entries.size
    }

    private fun pruneExpiredLocked(nowMonoMs: Long) {
        entries.removeAll { entry ->
            val expiresAt = entry.expiresAtMonoMs
            expiresAt != null && expiresAt <= nowMonoMs
        }
    }
}
