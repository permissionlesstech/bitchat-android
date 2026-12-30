package com.bitchat.android.services.meshgraph

import android.util.Log
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.hexPeerIdToByteArray
import com.bitchat.android.util.toHexString
import java.util.ArrayDeque

/**
 * Computes shortest paths on the current mesh graph snapshot using BFS
 * (optimal for unit edge weights without PriorityQueue / Pair boxing).
 */
object RoutePlanner {
    private const val TAG = "RoutePlanner"

    /**
     * Return full path [src, ..., dst] if reachable within at most [maxRelays]
     * intermediate relay nodes (at most maxRelays + 1 links), else null.
     */
    fun shortestPath(
        src: String,
        dst: String,
        maxRelays: Int = AppConstants.MESSAGE_TTL_HOPS.toInt()
    ): List<String>? {
        if (maxRelays < 0) return null
        if (src == dst) return listOf(src)
        val maxEdges = maxRelays.toLong() + 1L
        val snapshot = MeshGraphService.getInstance().graphState.value
        val neighbors = HashMap<String, MutableList<String>>(snapshot.nodes.size.coerceAtLeast(4))

        // Only consider confirmed edges for routing
        for (e in snapshot.edges) {
            if (!e.isConfirmed) continue
            neighbors.getOrPut(e.a) { ArrayList(4) }.add(e.b)
            neighbors.getOrPut(e.b) { ArrayList(4) }.add(e.a)
        }

        if (!neighbors.containsKey(src) || !neighbors.containsKey(dst)) return null

        val prev = HashMap<String, String?>()
        val queue = ArrayDeque<String>()
        prev[src] = null
        queue.addLast(src)

        var found = false
        var edges = 0L
        while (queue.isNotEmpty() && edges < maxEdges) {
            val nextEdges = edges + 1L
            val expandNextLevel = nextEdges < maxEdges
            val levelSize = queue.size
            for (i in 0 until levelSize) {
                val u = queue.removeFirst()
                val adj = neighbors[u] ?: continue
                for (v in adj) {
                    if (!prev.containsKey(v)) {
                        prev[v] = u
                        if (v == dst) {
                            found = true
                            break
                        }
                        if (expandNextLevel) {
                            queue.addLast(v)
                        }
                    }
                }
                if (found) break
            }
            edges = nextEdges
            if (found) break
        }

        if (!found) return null

        val path = ArrayList<String>()
        var cur: String? = dst
        while (cur != null) {
            path.add(cur)
            cur = prev[cur]
        }
        path.reverse()
        Log.d(TAG, "Computed path $path")
        return path
    }

    /**
     * Attach a TTL-bounded source route for addressed packets, clearing any
     * stale route when TTL is 0 or no multi-hop path fits within bounds.
     */
    fun applyRoute(srcPeerID: String, packet: BitchatPacket): BitchatPacket = try {
        val recipient = packet.recipientID
        if (recipient == null || recipient.contentEquals(SpecialRecipients.BROADCAST)) {
            packet
        } else {
            val maxRelays = minOf(packet.ttl.toInt(), AppConstants.MESSAGE_TTL_HOPS.toInt())
            val path = if (maxRelays > 0) {
                shortestPath(srcPeerID, recipient.toHexString(), maxRelays = maxRelays)
            } else {
                null
            }
            if (path != null && path.size >= 3) {
                packet.copy(
                    route = path.subList(1, path.size - 1).map(::hexPeerIdToByteArray),
                    version = 2u
                )
            } else if (packet.route != null) {
                packet.copy(route = null)
            } else {
                packet
            }
        }
    } catch (_: Exception) {
        packet
    }
}
