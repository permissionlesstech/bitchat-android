package com.bitchat.android.nostr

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
        val deliveryGuard: (() -> Boolean)? = null,
        val priority: RelayPriority = RelayPriority.MESSAGE,
        val expiresAtMonoMs: Long? = null,
        /** Counts how often relays refused it for being too fast, starting at 1. */
        val attempt: Int = 1
    )

    private data class Entry(
        val queueId: Long,
        val event: NostrEvent,
        val pendingRelayUrls: MutableSet<String>,
        val liveLocationToken: Long?,
        val owner: String? = null,
        val deliveryGuard: (() -> Boolean)? = null,
        val expiresAtMonoMs: Long? = null,
        val priority: RelayPriority = RelayPriority.MESSAGE,
        val attempt: Int = 1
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
        priority: RelayPriority = RelayPriority.MESSAGE,
        attempt: Int = 1
    ): Long? {
        val pendingRelays = relayUrls.filterTo(linkedSetOf()) { it.isNotBlank() }
        if (pendingRelays.isEmpty()) return null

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
                    priority = priority,
                    attempt = attempt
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
                    deliveryGuard = it.deliveryGuard,
                    priority = it.priority,
                    expiresAtMonoMs = it.expiresAtMonoMs,
                    attempt = it.attempt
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
                entry.pendingRelayUrls.remove(relayUrl)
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
