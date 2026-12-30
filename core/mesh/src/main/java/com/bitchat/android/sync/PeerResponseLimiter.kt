package com.bitchat.android.sync

import java.util.concurrent.ConcurrentHashMap

/**
 * Limits how many sync responses each requesting peer gets per
 * [GossipSyncManager.RESPONSE_RATE_LIMIT_WINDOW_MS], so one peer cannot starve others.
 */
internal class PeerResponseLimiter(private val monotonicClockMs: () -> Long) {
    private val peerResponseTimestamps = ConcurrentHashMap<String, ArrayDeque<Long>>()

    fun isRateLimited(peerID: String): Boolean {
        val key = peerID.lowercase()
        val timestamps = peerResponseTimestamps[key] ?: return false
        val cutoff = monotonicClockMs() - GossipSyncManager.RESPONSE_RATE_LIMIT_WINDOW_MS
        synchronized(timestamps) {
            while (timestamps.isNotEmpty() && timestamps.first() <= cutoff) {
                timestamps.removeFirst()
            }
            return timestamps.size >= GossipSyncManager.MAX_RESPONSES_PER_PEER_WINDOW
        }
    }

    fun tryConsume(peerID: String): Boolean {
        val now = monotonicClockMs()
        val cutoff = now - GossipSyncManager.RESPONSE_RATE_LIMIT_WINDOW_MS
        val key = peerID.lowercase()
        val timestamps = peerResponseTimestamps.getOrPut(key) { ArrayDeque() }
        synchronized(timestamps) {
            while (timestamps.isNotEmpty() && timestamps.first() <= cutoff) {
                timestamps.removeFirst()
            }
            if (timestamps.size >= GossipSyncManager.MAX_RESPONSES_PER_PEER_WINDOW) {
                return false
            }
            timestamps.addLast(now)
            return true
        }
    }

    /** Forgets peers whose whole window has passed. */
    fun removeExpired() {
        val rateCutoff = monotonicClockMs() - GossipSyncManager.RESPONSE_RATE_LIMIT_WINDOW_MS
        val rateIt = peerResponseTimestamps.entries.iterator()
        while (rateIt.hasNext()) {
            val entry = rateIt.next()
            synchronized(entry.value) {
                while (entry.value.isNotEmpty() && entry.value.first() <= rateCutoff) {
                    entry.value.removeFirst()
                }
                if (entry.value.isEmpty()) {
                    rateIt.remove()
                }
            }
        }
    }

    fun clear() {
        peerResponseTimestamps.clear()
    }
}
