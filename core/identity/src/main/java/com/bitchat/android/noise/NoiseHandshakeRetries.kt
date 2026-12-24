package com.bitchat.android.noise

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Keeps track of the one automatic retry a timed-out handshake may be owed. */
internal class NoiseHandshakeRetries {
    // Peers whose current ordinary handshake owns one automatic retry if it times out. The flag
    // follows the peer, so an initiator that yields to a crossed responder keeps its retry.
    private val retryOnTimeoutPeers = ConcurrentHashMap.newKeySet<String>()
    // At most one outstanding recovery request per peer, identified by its token.
    private val pendingRecoveries = ConcurrentHashMap<String, Long>()
    private val nextRecoveryToken = AtomicLong()

    fun clear(peerID: String) {
        retryOnTimeoutPeers.remove(peerID)
        pendingRecoveries.remove(peerID)
    }

    fun setRetryOnTimeout(peerID: String, retryOnTimeout: Boolean) {
        if (retryOnTimeout) retryOnTimeoutPeers.add(peerID) else retryOnTimeoutPeers.remove(peerID)
    }

    /** A newly started handshake supersedes any recovery still waiting to be prepared. */
    fun onHandshakeStarted(peerID: String, retryOnTimeout: Boolean) {
        pendingRecoveries.remove(peerID)
        setRetryOnTimeout(peerID, retryOnTimeout)
    }

    /** Uses up the retry of a timed-out handshake. Returns null when it did not own one. */
    fun requestRecoveryIfOwed(peerID: String): NoiseHandshakeRecoveryRequest? {
        if (!retryOnTimeoutPeers.remove(peerID)) return null
        val request = NoiseHandshakeRecoveryRequest(
            peerID,
            nextRecoveryToken.incrementAndGet()
        )
        pendingRecoveries[peerID] = request.token
        return request
    }

    /** Returns false when [request] is stale or was cancelled. */
    fun consume(request: NoiseHandshakeRecoveryRequest): Boolean =
        pendingRecoveries.remove(request.peerID, request.token)

    fun clearAll() {
        retryOnTimeoutPeers.clear()
        pendingRecoveries.clear()
    }
}
