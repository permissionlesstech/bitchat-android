package com.bitchat.android.wifiaware

import android.net.wifi.aware.PeerHandle
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** The peers seen by Aware discovery, and the handles by which each session can reach them. */
internal class WifiAwarePeerDirectory(
    private val myPeerID: String,
    private val onChanged: () -> Unit
) {
    private val handleToPeerId = ConcurrentHashMap<PeerHandle, String>() // discovery mapping
    private val discoveredTimestamps = ConcurrentHashMap<String, Long>() // peerID -> last seen time
    // Subscribe-session-scoped handles only. PeerHandles are session-scoped, so a handle obtained
    // from the publish session is NOT valid for subscribeSession.sendMessage(). Maintenance re-pings
    // (subscriber -> publisher) must use a handle that originated from the subscribe session.
    private val subscribeHandles = ConcurrentHashMap<String, PeerHandle>() // peerID -> latest subscribe handle
    private val publishHandles = ConcurrentHashMap<String, PeerHandle>() // peerID -> latest publish handle
    private val lastDiscoveryActivityAt = AtomicLong(0L)

    /** When discovery last found or heard a peer, or started. */
    val lastActivityAt: Long get() = lastDiscoveryActivityAt.get()

    fun onDiscoveryStarted(now: Long) = lastDiscoveryActivityAt.set(now)

    fun rememberDiscovered(peerId: String) {
        if (peerId.isBlank() || peerId == myPeerID) return
        val now = System.currentTimeMillis()
        discoveredTimestamps[peerId] = now
        lastDiscoveryActivityAt.set(now)
        onChanged()
    }

    /** Refreshes a peer without counting it as discovery activity. */
    fun touch(peerId: String) {
        discoveredTimestamps[peerId] = System.currentTimeMillis()
    }

    fun setPeerId(handle: PeerHandle, peerId: String) {
        handleToPeerId[handle] = peerId
    }

    fun peerIdOf(handle: PeerHandle): String? = handleToPeerId[handle]

    fun setSubscribeHandle(peerId: String, handle: PeerHandle) {
        subscribeHandles[peerId] = handle
    }

    fun subscribeHandleOf(peerId: String): PeerHandle? = subscribeHandles[peerId]

    fun setPublishHandle(peerId: String, handle: PeerHandle) {
        publishHandles[peerId] = handle
    }

    fun publishHandleOf(peerId: String): PeerHandle? = publishHandles[peerId]

    /** Moves everything known about a provisional peer to the ID it turned out to have. */
    fun rebind(provisionalPeerId: String, peerID: String) {
        handleToPeerId.forEach { (handle, peerId) ->
            if (peerId == provisionalPeerId) handleToPeerId[handle] = peerID
        }
        subscribeHandles.remove(provisionalPeerId)?.let { subscribeHandles[peerID] = it }
        publishHandles.remove(provisionalPeerId)?.let { publishHandles[peerID] = it }
        val discoveredAt = discoveredTimestamps.remove(provisionalPeerId) ?: System.currentTimeMillis()
        discoveredTimestamps[peerID] = discoveredAt
    }

    fun seenWithin(maxAgeMs: Long, now: Long): Set<String> =
        discoveredTimestamps.filter { (_, ts) -> (now - ts) < maxAgeMs }.keys

    /**
     * Prunes stale discovery entries. PeerHandles become invalid when the discovery sessions
     * restart, so we must not keep pinging old handles forever.
     */
    fun forgetStale(maxAgeMs: Long, now: Long, isConnected: (String) -> Boolean) {
        val staleIds = discoveredTimestamps.filter { (id, ts) ->
            (now - ts) >= maxAgeMs && !isConnected(id)
        }.keys.toSet()
        if (staleIds.isNotEmpty()) {
            staleIds.forEach { discoveredTimestamps.remove(it) }
            handleToPeerId.entries.removeIf { it.value in staleIds }
            staleIds.forEach { subscribeHandles.remove(it) }
            staleIds.forEach { publishHandles.remove(it) }
            onChanged()
        }
    }

    fun allPeerIds(): Set<String> =
        (handleToPeerId.values + discoveredTimestamps.keys).filter { it.isNotBlank() }.toSet()

    fun clear() {
        handleToPeerId.clear()
        subscribeHandles.clear()
        publishHandles.clear()
        discoveredTimestamps.clear()
    }
}
