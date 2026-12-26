package com.bitchat.android.wifiaware

import android.net.wifi.aware.PeerHandle
import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Decides which side serves the data path to each peer. The lower peer ID serves, unless
 * connecting to it kept failing and the two agreed to swap. Swaps outlive a session restart.
 */
internal class WifiAwarePeerRoles(
    private val myPeerID: String,
    private val sessions: WifiAwareSessions,
    private val directory: WifiAwarePeerDirectory
) {
    private val forcedServerPeers = ConcurrentHashMap.newKeySet<String>()
    private val forcedClientPeers = ConcurrentHashMap.newKeySet<String>()
    private val clientSocketFailures = ConcurrentHashMap<String, AtomicInteger>()

    /**
     * Determines whether this device should act as the server in a given peer relationship.
     */
    fun amIServerFor(peerId: String): Boolean = when {
        forcedClientPeers.contains(peerId) -> false
        forcedServerPeers.contains(peerId) -> true
        else -> myPeerID < peerId
    }

    /** Tells a publisher that we are here and waiting for it to offer a data path. */
    fun sendSubscribePing(peerId: String, peerHandle: PeerHandle, reason: String) {
        if (peerId.isBlank()) return
        val msgId = WifiAwareDiscoveryMessages.nextMessageId()
        try {
            sessions.subscribe?.sendMessage(peerHandle, msgId, myPeerID.toByteArray())
        } catch (e: Exception) {
            Log.d(TAG, "Failed to send $reason ping to ${peerId.take(8)}: ${e.message}")
        }
    }

    fun onClientConnected(peerId: String) {
        clientSocketFailures.remove(peerId)
    }

    fun onClientFailed(peerId: String) {
        if (shouldRequestRoleReversalAfterClientFailure(peerId)) {
            requestRoleReversal(peerId)
        }
    }

    private fun shouldRequestRoleReversalAfterClientFailure(peerId: String): Boolean {
        val failures = clientSocketFailures
            .computeIfAbsent(peerId) { AtomicInteger(0) }
            .incrementAndGet()
        val shouldReverse = failures >= CLIENT_ROLE_REVERSAL_FAILURES
        if (shouldReverse) {
            clientSocketFailures.remove(peerId)
            Log.d(TAG, "CLIENT: ${peerId.take(8)} failed $failures client socket attempts; requesting role reversal")
        }
        return shouldReverse
    }

    private fun requestRoleReversal(peerId: String) {
        if (peerId.isBlank()) return
        forcedServerPeers.add(peerId)
        forcedClientPeers.remove(peerId)

        val handle = directory.subscribeHandleOf(peerId)
        if (handle == null) {
            Log.d(TAG, "CLIENT: role reversal queued for ${peerId.take(8)} until subscribe handle is available")
            return
        }

        val msgId = WifiAwareDiscoveryMessages.nextMessageId()
        val payload = WifiAwareDiscoveryMessages.roleReversal(myPeerID)
        try {
            sessions.subscribe?.sendMessage(handle, msgId, payload)
            Log.d(TAG, "CLIENT: requested role reversal with ${peerId.take(8)}")
        } catch (e: Exception) {
            Log.w(TAG, "CLIENT: failed to request role reversal with ${peerId.take(8)}: ${e.message}")
        }
    }

    fun handleRoleReversalRequest(peerHandle: PeerHandle, requesterId: String) {
        if (requesterId.isBlank() || requesterId == myPeerID) return
        directory.setPeerId(peerHandle, requesterId)
        directory.touch(requesterId)
        forcedClientPeers.add(requesterId)
        forcedServerPeers.remove(requesterId)
        Log.i(TAG, "Role reversal requested by ${requesterId.take(8)}; switching to client role")

        directory.subscribeHandleOf(requesterId)?.let { handle ->
            sendSubscribePing(requesterId, handle, "role-reversal")
        }
    }

    private companion object {
        const val TAG = "WifiAwarePeerRoles"
        const val CLIENT_ROLE_REVERSAL_FAILURES = 3
    }
}
