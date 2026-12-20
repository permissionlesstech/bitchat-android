package com.bitchat.android.services.meshgraph

import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Maintains an internal graph of the mesh based on gossip.
 * Nodes are peers (peerID), edges are direct connections.
 */
class MeshGraphService internal constructor(
    private val clockMs: () -> Long = ::defaultMonotonicClockMs
) {
    data class GraphNode(val peerID: String, val nickname: String?)
    data class GraphEdge(val a: String, val b: String, val isConfirmed: Boolean, val confirmedBy: String? = null)
    data class GraphSnapshot(val nodes: List<GraphNode>, val edges: List<GraphEdge>)

    // Map peerID -> nickname (may be null if unknown)
    private val nicknames = ConcurrentHashMap<String, String?>()
    // Announcements: peerID -> set of neighbor peerIDs that *this* peer claims to see
    private val announcements = ConcurrentHashMap<String, Set<String>>()
    // Latest announcement timestamp per peer (ULong from packet)
    private val lastUpdate = ConcurrentHashMap<String, ULong>()
    // Local monotonic receipt time (ms) when each peer's latest accepted announcement arrived
    private val lastReceivedAtMs = ConcurrentHashMap<String, Long>()
    // Local device peer ID, pinned so announce floods cannot evict our own graph entry
    @Volatile
    private var localPeerID: String? = null

    /** Pins [peerID] as the local node so capacity eviction never removes our own entry. */
    fun setLocalPeerID(peerID: String) {
        synchronized(this) {
            localPeerID = peerID
        }
    }

    private val _graphState = MutableStateFlow(GraphSnapshot(emptyList(), emptyList()))
    val graphState: StateFlow<GraphSnapshot> = _graphState.asStateFlow()

    /**
     * Update graph from a verified announcement.
     * Replaces previous neighbors for origin if this is newer (by timestamp).
     */
    fun updateFromAnnouncement(originPeerID: String, originNickname: String?, neighborsOrNull: List<String>?, timestamp: ULong) {
        synchronized(this) {
            // Capture previous nickname before mutating so we can detect actual state changes.
            val prevNickname = nicknames[originPeerID]
            if (originNickname != null) nicknames[originPeerID] = originNickname

            // 1. Check timestamp first to ensure this is the latest word from the peer
            val prevTs = lastUpdate[originPeerID]
            if (prevTs != null && prevTs >= timestamp) {
                // Older or equal update: ignore (but publish if nickname actually changed)
                if (originNickname != null && prevNickname != originNickname) {
                    publishSnapshot()
                }
                return
            }
            lastUpdate[originPeerID] = timestamp
            lastReceivedAtMs[originPeerID] = clockMs()

            // 2. Latest announcement determines state.
            // If neighborsOrNull is null (TLV omitted), it means the peer is not reporting any neighbors (empty list).
            val neighbors = neighborsOrNull ?: emptyList()

            // Filter out self-loops just in case
            val newSet = neighbors.distinct().take(10).filter { it != originPeerID }.toSet()
            val prevNeighbors = announcements.put(originPeerID, newSet)
            val evicted = evictOldestIfOverCapacityLocked(keepPeerID = originPeerID)

            // Avoid rebuilding and sorting the entire graph snapshot on periodic unchanged announces.
            if (evicted || prevNeighbors == null || prevNeighbors != newSet || (originNickname != null && prevNickname != originNickname)) {
                publishSnapshot()
            }
        }
    }

    fun updateNickname(peerID: String, nickname: String?) {
        if (nickname == null) return
        synchronized(this) {
            val prev = nicknames.put(peerID, nickname)
            if (prev != nickname) {
                publishSnapshot()
            }
        }
    }

    /**
     * Returns true if [peerID] has an accepted announcement whose local monotonic age is within
     * [maxAgeMs].
     */
    fun isFreshAnnouncement(
        peerID: String,
        maxAgeMs: Long = DEFAULT_EDGE_MAX_AGE_MS
    ): Boolean = synchronized(this) {
        isFreshAtLocked(peerID, clockMs(), maxAgeMs)
    }

    /**
     * Returns true when both [peerA] and [peerB] have fresh accepted announcements within
     * [maxAgeMs] and mutually declare each other as direct 1-hop neighbors.
     */
    fun isFreshConfirmedNeighbor(
        peerA: String,
        peerB: String,
        maxAgeMs: Long = DEFAULT_EDGE_MAX_AGE_MS
    ): Boolean = synchronized(this) {
        isFreshConfirmedEdgeLocked(peerA, peerB, clockMs(), maxAgeMs)
    }

    /**
     * Immediately remove the direct edge between [peerA] and [peerB] from local graph state
     * (e.g., on link disconnect) without discarding unrelated edges.
     */
    fun removeDirectEdge(peerA: String, peerB: String) {
        if (peerA == peerB) return
        synchronized(this) {
            var changed = false
            announcements[peerA]?.let { neighbors ->
                if (peerB in neighbors) {
                    announcements[peerA] = neighbors - peerB
                    changed = true
                }
            }
            announcements[peerB]?.let { neighbors ->
                if (peerA in neighbors) {
                    announcements[peerB] = neighbors - peerA
                    changed = true
                }
            }
            if (changed) {
                publishSnapshot()
            }
        }
    }

    /**
     * Remove a peer from the graph completely (e.g. when stale/offline).
     */
    fun removePeer(peerID: String) {
        synchronized(this) {
            removePeerLocked(peerID)
            publishSnapshot()
        }
    }

    private fun removePeerLocked(peerID: String) {
        nicknames.remove(peerID)
        announcements.remove(peerID)
        lastUpdate.remove(peerID)
        lastReceivedAtMs.remove(peerID)
        announcements.keys.toList().forEach { originPeerID ->
            announcements.computeIfPresent(originPeerID) { _, neighbors ->
                neighbors - peerID
            }
        }
    }

    private fun evictOldestIfOverCapacityLocked(keepPeerID: String): Boolean {
        var evicted = false
        val pinnedLocal = localPeerID
        while (announcements.size > MAX_TRACKED_PEERS) {
            val oldestPeer = announcements.keys
                .asSequence()
                .filter { it != keepPeerID && it != pinnedLocal }
                .minByOrNull { lastReceivedAtMs[it] ?: Long.MIN_VALUE }
                ?: break
            removePeerLocked(oldestPeer)
            evicted = true
        }
        return evicted
    }

    private fun isFreshAtLocked(peerID: String, nowMs: Long, maxAgeMs: Long): Boolean {
        if (maxAgeMs < 0L) return false
        val receivedAt = lastReceivedAtMs[peerID] ?: return false
        val ageMs = nowMs - receivedAt
        return ageMs in 0L..maxAgeMs
    }

    private fun isFreshConfirmedEdgeLocked(
        a: String,
        b: String,
        nowMs: Long,
        maxAgeMs: Long
    ): Boolean {
        if (a == b) return false
        if (!isFreshAtLocked(a, nowMs, maxAgeMs) || !isFreshAtLocked(b, nowMs, maxAgeMs)) {
            return false
        }
        return announcements[a]?.contains(b) == true && announcements[b]?.contains(a) == true
    }

    private fun publishSnapshot() {
        // Collect all known nodes from nicknames and announcements
        val allNodes = mutableSetOf<String>()
        allNodes.addAll(nicknames.keys)
        announcements.forEach { (origin, neighbors) ->
            allNodes.add(origin)
            allNodes.addAll(neighbors)
        }

        val nodeList = allNodes.map { GraphNode(it, nicknames[it]) }.sortedBy { it.peerID }

        val edges = mutableListOf<GraphEdge>()
        val processedPairs = mutableSetOf<Pair<String, String>>()

        // We only care about connections that exist in at least one direction.
        // So iterating through all entries in `announcements` covers every declared edge.
        announcements.forEach { (source, targets) ->
            targets.forEach { target ->
                val pair = if (source <= target) source to target else target to source
                if (processedPairs.add(pair)) {
                    // This is a new pair we haven't evaluated yet
                    val (a, b) = pair
                    val aAnnouncesB = announcements[a]?.contains(b) == true
                    val bAnnouncesA = announcements[b]?.contains(a) == true

                    if (aAnnouncesB && bAnnouncesA) {
                        edges.add(GraphEdge(a, b, isConfirmed = true))
                    } else if (aAnnouncesB) {
                        edges.add(GraphEdge(a, b, isConfirmed = false, confirmedBy = a))
                    } else if (bAnnouncesA) {
                        edges.add(GraphEdge(a, b, isConfirmed = false, confirmedBy = b))
                    }
                }
            }
        }

        val sortedEdges = edges.sortedWith(compareBy({ it.a }, { it.b }))
        _graphState.value = GraphSnapshot(nodeList, sortedEdges)
    }

    companion object {
        /**
         * Default maximum local monotonic age for a peer's announcement to be treated as fresh
         * for broadcast neighbor pruning (4x the foreground 30s announce cadence and stricter than
         * the 180s stale-peer timeout).
         */
        const val DEFAULT_EDGE_MAX_AGE_MS: Long = 120_000L

        /**
         * Hard cap on tracked peers in the gossip graph so announce floods cannot grow memory
         * or snapshot rebuild work without bound.
         */
        const val MAX_TRACKED_PEERS: Int = 512

        @Volatile private var INSTANCE: MeshGraphService? = null
        @Volatile private var clockProviderForTests: () -> Long = ::defaultMonotonicClockMs

        internal fun defaultMonotonicClockMs(): Long = try {
            SystemClock.elapsedRealtime()
        } catch (_: Throwable) {
            System.nanoTime() / 1_000_000L
        }

        fun getInstance(): MeshGraphService = INSTANCE ?: synchronized(this) {
            INSTANCE ?: MeshGraphService(clockProviderForTests).also { INSTANCE = it }
        }

        @org.jetbrains.annotations.TestOnly
        fun resetForTesting(clockMs: () -> Long = ::defaultMonotonicClockMs) {
            synchronized(this) {
                clockProviderForTests = clockMs
                INSTANCE = null
            }
        }
    }
}
