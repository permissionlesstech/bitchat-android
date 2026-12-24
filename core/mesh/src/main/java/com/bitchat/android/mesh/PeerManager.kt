package com.bitchat.android.mesh

import android.util.Log
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.PeerCapabilities
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Manages active peers, nicknames, RSSI tracking, and peer fingerprints
 * Extracted from BluetoothMeshService for better separation of concerns
 * 
 * Now includes centralized peer fingerprint management via PeerFingerprintManager singleton
 * and support for signed announcement verification
 */
class PeerManager(
    cleanupDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    
    companion object {
        private const val TAG = "PeerManager"
        @androidx.annotation.VisibleForTesting
        const val MAX_HISTORICAL_PEERS = HistoricalPeerStore.MAX_HISTORICAL_PEERS
        @androidx.annotation.VisibleForTesting
        const val MAX_UNREFERENCED_HISTORICAL_PEERS = HistoricalPeerStore.MAX_UNREFERENCED_HISTORICAL_PEERS
        @androidx.annotation.VisibleForTesting
        const val UNREFERENCED_HISTORICAL_PEER_GRACE_MS =
            HistoricalPeerStore.UNREFERENCED_HISTORICAL_PEER_GRACE_MS
        @androidx.annotation.VisibleForTesting
        const val HISTORICAL_PEER_MAX_AGE_MS =
            HistoricalPeerStore.HISTORICAL_PEER_MAX_AGE_MS
    }

    // Injectable clocks for deterministic expiry and FIFO eviction tests
    @androidx.annotation.VisibleForTesting
    var clockMs: () -> Long = { System.currentTimeMillis() }
    @androidx.annotation.VisibleForTesting
    var monoClockMs: () -> Long = { System.nanoTime() / 1_000_000L }

    // Centralized timeout from AppConstants
    private val stalePeerTimeoutMs: Long = com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS
    
    // Peer tracking data - enhanced with verification status
    private val peers = ConcurrentHashMap<String, PeerInfo>() // peerID -> PeerInfo
    // Peers whose live Noise + Ed25519 identity was authenticated via Noise PEER_STATE (0x21).
    private val authenticatedPeers = ConcurrentHashMap.newKeySet<String>()
    private val peerRSSI = ConcurrentHashMap<String, Int>()
    private val announcedPeers = CopyOnWriteArrayList<String>()
    private val announcedToPeers = CopyOnWriteArrayList<String>()
    
    // Legacy fields removed: use PeerInfo map exclusively
    
    // Centralized fingerprint management
    private val fingerprintManager = PeerFingerprintManager.getInstance()
    
    // Delegate for callbacks
    var delegate: PeerManagerDelegate? = null
    
    // Callback to check if a peer is directly connected (injected by BluetoothMeshService)
    var isPeerDirectlyConnected: ((String) -> Boolean)? = null

    // Coroutines (initialize cleanupWakeup BEFORE init launches startPeriodicCleanup)
    private val managerScope = CoroutineScope(cleanupDispatcher + SupervisorJob())
    private val cleanupWakeup = Channel<Unit>(Channel.CONFLATED)

    private val historicalPeers = HistoricalPeerStore(
        clockMs = { clockMs() },
        monoClockMs = { monoClockMs() },
        livePeer = { peers[it] },
        onRecorded = { cleanupWakeup.trySend(Unit) }
    )

    init {
        startPeriodicCleanup()
    }

    // MARK: - New PeerInfo-based methods

    /**
     * Update peer information with verification data
     * Similar to iOS updatePeer method
     */
    fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean {
        val existing = peers[peerID]
        return updatePeerInfoInternal(
            peerID = peerID,
            nickname = nickname,
            noisePublicKey = noisePublicKey,
            signingPublicKey = signingPublicKey,
            isVerified = isVerified,
            capabilities = existing?.capabilities,
            hasVerifiedAnnouncement = existing?.hasVerifiedAnnouncement == true,
            verifiedAnnouncementNoisePublicKey = existing?.verifiedAnnouncementNoisePublicKey,
            bridgeGeohash = existing?.bridgeGeohash,
            verifiedAnnouncementAtMs = existing?.verifiedAnnouncementAtMs ?: 0L
        )
    }

    /**
     * Apply the exact capability state from a signature-verified announce.
     * A null value is meaningful: the peer signed an old-format announce that
     * omitted TLV 0x05. Normal peer refreshes use [updatePeerInfo] and retain
     * the last signed capability state instead of accidentally erasing it.
     */
    fun updatePeerInfoFromVerifiedAnnouncement(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean,
        capabilities: PeerCapabilities?,
        bridgeGeohash: String? = null,
        announcementAtMs: Long = System.currentTimeMillis()
    ): Boolean = updatePeerInfoInternal(
        peerID = peerID,
        nickname = nickname,
        noisePublicKey = noisePublicKey,
        signingPublicKey = signingPublicKey,
        isVerified = isVerified,
        capabilities = capabilities,
        hasVerifiedAnnouncement = true,
        verifiedAnnouncementNoisePublicKey = noisePublicKey.copyOf(),
        bridgeGeohash = bridgeGeohash,
        verifiedAnnouncementAtMs = announcementAtMs
    )

    /** Replace capability/Ed identity from Noise 0x21 in one peer-map mutation. */
    @Synchronized
    fun applyAuthenticatedPeerState(
        peerID: String,
        authenticatedNoisePublicKey: ByteArray,
        state: AuthenticatedPeerState
    ) {
        val existing = peers[peerID]
        val announcementMatchesAuthenticatedState = existing?.hasVerifiedAnnouncement == true &&
            existing.verifiedAnnouncementNoisePublicKey?.contentEquals(authenticatedNoisePublicKey) == true &&
            existing.signingPublicKey?.contentEquals(state.signingPublicKey) == true
        val effectiveCapabilities = if (announcementMatchesAuthenticatedState) {
            // Static capabilities come authoritatively from authenticated Noise PEER_STATE, while
            // dynamic runtime capabilities (GATEWAY | BRIDGE) already signed in a matching
            // verified ANNOUNCE are preserved when PEER_STATE omits them (e.g. cross-platform
            // peers or runtime toggles occurring around session establishment).
            state.capabilities.withDynamicRuntimeFrom(existing.capabilities)
        } else {
            state.capabilities
        }
        val replacement = PeerInfo(
            id = peerID,
            // A copied-static preannouncement cannot retain its attacker-chosen display name once
            // authenticated peer state proves a different Ed key.
            nickname = existing?.nickname?.takeIf { announcementMatchesAuthenticatedState } ?: peerID,
            isConnected = true,
            isDirectConnection = existing?.isDirectConnection ?: false,
            noisePublicKey = authenticatedNoisePublicKey.copyOf(),
            signingPublicKey = state.signingPublicKey.copyOf(),
            isVerifiedNickname = existing?.isVerifiedNickname == true && announcementMatchesAuthenticatedState,
            lastSeen = clockMs(),
            capabilities = effectiveCapabilities,
            hasVerifiedAnnouncement = announcementMatchesAuthenticatedState,
            verifiedAnnouncementNoisePublicKey = authenticatedNoisePublicKey.copyOf()
                .takeIf { announcementMatchesAuthenticatedState },
            bridgeGeohash = existing?.bridgeGeohash?.takeIf { announcementMatchesAuthenticatedState },
            verifiedAnnouncementAtMs = existing?.verifiedAnnouncementAtMs
                ?.takeIf { announcementMatchesAuthenticatedState } ?: 0L
        )
        peers[peerID] = replacement
        authenticatedPeers.add(peerID)
        // Purge any pre-existing historical entry (e.g. from a copied-static preannouncement) so
        // an unauthenticated Ed25519 key can never survive Noise XX + PEER_STATE authentication.
        historicalPeers.remove(peerID)
        cleanupWakeup.trySend(Unit)
        if (existing == null || existing != replacement) notifyPeerListUpdate()
    }

    @Synchronized
    private fun updatePeerInfoInternal(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean,
        capabilities: PeerCapabilities?,
        hasVerifiedAnnouncement: Boolean,
        verifiedAnnouncementNoisePublicKey: ByteArray?,
        bridgeGeohash: String? = null,
        verifiedAnnouncementAtMs: Long = 0L
    ): Boolean {
        if (peerID == "unknown") return false

        fun keysMatch(a: ByteArray?, b: ByteArray?): Boolean {
            if (a == null && b == null) return true
            if (a == null || b == null) return false
            return a.contentEquals(b)
        }
        
        val now = System.currentTimeMillis()
        val existingPeer = peers[peerID]
        val isNewPeer = existingPeer == null
        val wasVerified = existingPeer?.isVerifiedNickname == true
        val noiseKeyChanged = existingPeer != null && !keysMatch(existingPeer.noisePublicKey, noisePublicKey)
        val signingKeyChanged = existingPeer != null && !keysMatch(existingPeer.signingPublicKey, signingPublicKey)
        val isStaleVerifiedAnnouncement =
            hasVerifiedAnnouncement &&
                existingPeer?.hasVerifiedAnnouncement == true &&
                !noiseKeyChanged &&
                !signingKeyChanged &&
                verifiedAnnouncementAtMs > 0L &&
                verifiedAnnouncementAtMs < existingPeer.verifiedAnnouncementAtMs

        val effectiveNickname = if (isStaleVerifiedAnnouncement) existingPeer.nickname else nickname
        val effectiveCapabilities = if (isStaleVerifiedAnnouncement) existingPeer.capabilities else capabilities
        val effectiveBridgeGeohash = if (isStaleVerifiedAnnouncement) existingPeer.bridgeGeohash else bridgeGeohash
        val effectiveVerifiedAnnouncementAtMs = if (isStaleVerifiedAnnouncement) {
            existingPeer.verifiedAnnouncementAtMs
        } else {
            verifiedAnnouncementAtMs
        }

        val nicknameChanged = existingPeer != null && existingPeer.nickname != effectiveNickname
        val connectedChanged = existingPeer != null && existingPeer.isConnected != true
        val capabilitiesChanged = existingPeer != null && existingPeer.capabilities != effectiveCapabilities
        val announcementStateChanged = existingPeer != null &&
            existingPeer.hasVerifiedAnnouncement != hasVerifiedAnnouncement
        val bridgeCellChanged = existingPeer != null && existingPeer.bridgeGeohash != effectiveBridgeGeohash
        
        // Update or create peer info
        val peerInfo = PeerInfo(
            id = peerID,
            nickname = effectiveNickname,
            isConnected = true,
            isDirectConnection = existingPeer?.isDirectConnection ?: false,
            noisePublicKey = noisePublicKey,
            signingPublicKey = signingPublicKey,
            isVerifiedNickname = isVerified,
            lastSeen = now,
            capabilities = effectiveCapabilities,
            hasVerifiedAnnouncement = hasVerifiedAnnouncement,
            verifiedAnnouncementNoisePublicKey = verifiedAnnouncementNoisePublicKey?.copyOf(),
            bridgeGeohash = effectiveBridgeGeohash,
            verifiedAnnouncementAtMs = effectiveVerifiedAnnouncementAtMs
        )
        
        peers[peerID] = peerInfo
        if (hasVerifiedAnnouncement) {
            historicalPeers.removeIfKeysDiffer(peerID, noisePublicKey, signingPublicKey)
        }
        cleanupWakeup.trySend(Unit)
        
        // Update derived state only
        // No legacy maps; peers map is the single source of truth
        // Maintain announcedPeers for first-time announce semantics
        
        val shouldNotify = when {
            isNewPeer && isVerified -> true
            wasVerified != isVerified -> true
            nicknameChanged || noiseKeyChanged || signingKeyChanged || connectedChanged ||
                capabilitiesChanged || announcementStateChanged || bridgeCellChanged -> true
            else -> false
        }

        if (isNewPeer && isVerified) {
            announcedPeers.add(peerID)
            Log.d(TAG, "🆕 New verified peer: $nickname ($peerID)")
        } else if (isVerified) {
            Log.d(TAG, "🔄 Updated verified peer: $nickname ($peerID)")
        } else {
            Log.d(TAG, "⚠️ Unverified peer announcement from: $nickname ($peerID)")
        }

        if (shouldNotify) {
            notifyPeerListUpdate()
        }
        
        return isNewPeer && isVerified
    }

    /**
     * Records a verified identity from a historical sync announcement or local archive restore so
     * departed senders' 6-hour public messages can still be signature-verified without marking the
     * peer online or mutating the active peer list.
     *
     * Entries promoted from a verified live peer or verified message ([fromLivePeer] = true) are
     * protected from eviction by unreferenced TTL=0 sync announcements, which are capped separately
     * at [MAX_UNREFERENCED_HISTORICAL_PEERS].
     */
    @Synchronized
    fun recordHistoricalPeerFromVerifiedAnnouncement(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        announcedAtMs: Long,
        fromLivePeer: Boolean = false,
        forceReplace: Boolean = false
    ): Boolean = historicalPeers.recordLocked(
        peerID = peerID,
        nickname = nickname,
        noisePublicKey = noisePublicKey,
        signingPublicKey = signingPublicKey,
        announcedAtMs = announcedAtMs,
        fromLivePeer = fromLivePeer,
        forceReplace = forceReplace
    )

    /**
     * Promotes a sync-learned historical peer entry once a cryptographically verified message
     * arrives from them so unreferenced orphan announces can no longer evict them.
     */
    @Synchronized
    fun promoteHistoricalPeer(peerID: String) {
        historicalPeers.promoteLocked(peerID)
    }

    /**
     * Returns an offline verified [PeerInfo] for signature verification of 6-hour public messages
     * when the sender is no longer online, or null if absent/expired.
     */
    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = historicalPeers.get(peerID)

    /**
     * Get peer info with dynamic direct connection status
     */
    fun getPeerInfo(peerID: String): PeerInfo? {
        return peers[peerID]?.let { info ->
            // Dynamically check direct connection status from ConnectionManager
            val isDirect = isPeerDirectlyConnected?.invoke(peerID) ?: false
            if (info.isDirectConnection != isDirect) {
                info.copy(isDirectConnection = isDirect)
            } else {
                info
            }
        }
    }

    /**
     * Check if peer is verified
     */
    fun isPeerVerified(peerID: String): Boolean {
        return peers[peerID]?.isVerifiedNickname == true
    }

    /**
     * Get all verified peers with dynamic direct connection status
     */
    fun getVerifiedPeers(): Map<String, PeerInfo> {
        return peers.filterValues { it.isVerifiedNickname }.mapValues { (_, info) ->
            val isDirect = isPeerDirectlyConnected?.invoke(info.id) ?: false
            if (info.isDirectConnection != isDirect) info.copy(isDirectConnection = isDirect) else info
        }
    }

    // MARK: - Legacy Methods (maintained for compatibility)

    /**
     * Update peer last seen timestamp
     */
    fun updatePeerLastSeen(peerID: String) {
        if (peerID != "unknown") {
            peers[peerID]?.lastSeen = System.currentTimeMillis()
        }
    }
    
    /**
     * Add or update peer with nickname
     * Maintained for compatibility. Uses peers map exclusively now.
     */
    fun addOrUpdatePeer(peerID: String, nickname: String): Boolean {
        if (peerID == "unknown") return false
        
        // Clean up stale peer IDs with the same nickname (exact same logic as iOS)
        val now = System.currentTimeMillis()
        val stalePeerIDs = mutableListOf<String>()
        peers.forEach { (existingPeerID, info) ->
            if (info.nickname == nickname && existingPeerID != peerID) {
                val wasRecentlySeen = (now - info.lastSeen) < 10000
                if (!wasRecentlySeen) {
                    stalePeerIDs.add(existingPeerID)
                }
            }
        }
        
        // Remove stale peer IDs
        stalePeerIDs.forEach { stalePeerID ->
            removePeer(stalePeerID, notifyPeerList = false)
        }
        
        // Check if this is a new peer announcement
        val isFirstAnnounce = !announcedPeers.contains(peerID)
        
        // Update peer data
        val existing = peers[peerID]
        if (existing != null) {
            peers[peerID] = existing.copy(nickname = nickname, lastSeen = now, isConnected = true)
        } else {
            peers[peerID] = PeerInfo(
                id = peerID,
                nickname = nickname,
                isConnected = true,
                isDirectConnection = false,
                noisePublicKey = null,
                signingPublicKey = null,
                isVerifiedNickname = false,
                lastSeen = now
            )
            cleanupWakeup.trySend(Unit)
        }
        
        // Handle first announcement
        if (isFirstAnnounce) {
            announcedPeers.add(peerID)
            notifyPeerListUpdate()
            return true
        }
        Log.d(TAG, "Updated peer: $peerID ($nickname)")
        return false
    }
    
    /**
     * Remove peer
     */
    fun removePeer(peerID: String, notifyPeerList: Boolean = true) {
        val removed = synchronized(this) {
            val info = peers.remove(peerID)
            val wasAuthenticated = authenticatedPeers.remove(peerID)
            if (info != null) {
                val noiseKey = info.noisePublicKey
                val signingKey = info.signingPublicKey
                if ((info.isVerifiedNickname || wasAuthenticated) && noiseKey != null && signingKey != null) {
                    historicalPeers.recordLocked(
                        peerID = peerID,
                        nickname = info.nickname,
                        noisePublicKey = noiseKey,
                        signingPublicKey = signingKey,
                        announcedAtMs = minOf(info.lastSeen, clockMs()),
                        fromLivePeer = true,
                        forceReplace = wasAuthenticated
                    )
                }
            }
            info
        }
        peerRSSI.remove(peerID)
        announcedPeers.remove(peerID)
        announcedToPeers.remove(peerID)
        
        // Also remove fingerprint mappings
        fingerprintManager.removePeer(peerID)
        
        if (removed != null) {
            // Lifecycle cleanup must always run. Callers may suppress only the
            // intermediate peer-list update while atomically replacing a peer.
            try { delegate?.onPeerRemoved(peerID) } catch (_: Exception) {}
            if (notifyPeerList) {
                notifyPeerListUpdate()
            }
        }
    }
    
    /**
     * Update peer RSSI
     */
    fun updatePeerRSSI(peerID: String, rssi: Int) {
        if (peerID != "unknown") {
            peerRSSI[peerID] = rssi
        }
    }
    
    /**
     * Check if peer has been announced to
     */
    fun hasAnnouncedToPeer(peerID: String): Boolean {
        return announcedToPeers.contains(peerID)
    }
    
    /**
     * Mark peer as announced to
     */
    fun markPeerAsAnnouncedTo(peerID: String) {
        if (!announcedToPeers.contains(peerID)) {
            announcedToPeers.add(peerID)
        }
    }
    
    /**
     * Check if peer is active
     */
    fun isPeerActive(peerID: String): Boolean {
        val info = peers[peerID] ?: return false
        return info.isConnected
    }
    
    /**
     * Get peer nickname
     */
    fun getPeerNickname(peerID: String): String? {
        return peers[peerID]?.nickname
    }
    
    /**
     * Get all peer nicknames
     */
    fun getAllPeerNicknames(): Map<String, String> {
        return peers.mapValues { it.value.nickname }
    }
    
    /**
     * Get all peer RSSI values
     */
    fun getAllPeerRSSI(): Map<String, Int> {
        return peerRSSI.toMap()
    }
    
    /**
     * Get list of active peer IDs
     */
    fun getActivePeerIDs(): List<String> {
        return peers.filterValues { it.isConnected }
            .keys
            .toList()
            .sorted()
    }
    
    /**
     * Get active peer count
     */
    fun getActivePeerCount(): Int {
        return peers.values.count { it.isConnected }
    }
    
    /**
     * Clear all peer data
     */
    fun clearAllPeers() {
        synchronized(this) {
            peers.clear()
            authenticatedPeers.clear()
            historicalPeers.clear()
        }
        peerRSSI.clear()
        announcedPeers.clear()
        announcedToPeers.clear()
        
        // Also clear fingerprint mappings
        fingerprintManager.clearAllFingerprints()
        
        notifyPeerListUpdate()
    }
    
    /**
     * Get debug information
     */
    fun getDebugInfo(addressPeerMap: Map<String, String>? = null): String =
        debugReport().peers(addressPeerMap)

    /**
     * Get debug information with device addresses
     */
    fun getDebugInfoWithDeviceAddresses(addressPeerMap: Map<String, String>): String =
        debugReport().deviceAddressesAndPeers(addressPeerMap)

    private fun debugReport() = PeerDebugReport(
        peers = peers,
        activePeerIDs = ::getActivePeerIDs,
        isPeerDirectlyConnected = { isPeerDirectlyConnected?.invoke(it) ?: false },
        rssi = peerRSSI,
        announcedPeers = announcedPeers,
        announcedToPeers = announcedToPeers
    )

    /**
     * Notify delegate of peer list updates
     */
    private fun notifyPeerListUpdate() {
        val peerList = getActivePeerIDs()
        delegate?.onPeerListUpdated(peerList)
    }

    fun refreshPeerList() {
        notifyPeerListUpdate()
    }
    
    /**
     * Demand-driven cleanup of stale peers: sleeps with zero wakeups while no peers exist.
     */
    private fun startPeriodicCleanup() {
        managerScope.launch {
            while (isActive) {
                if (peers.isEmpty() && historicalPeers.isEmpty()) {
                    cleanupWakeup.receive()
                    continue
                }
                delay(com.bitchat.android.util.AppConstants.Mesh.PEER_CLEANUP_INTERVAL_MS)
                cleanupStalePeers()
            }
        }
    }
    
    /**
     * Clean up stale peers (same 3-minute threshold as iOS)
     */
    @androidx.annotation.VisibleForTesting
    fun cleanupStalePeers() {
        val now = clockMs()
        val monoNow = monoClockMs()
        
        val peersToRemove = peers.filterValues { (now - it.lastSeen) > stalePeerTimeoutMs }
            .keys
            .toList()
        
        peersToRemove.forEach { peerID ->
            Log.d(TAG, "Removing stale peer: $peerID")
            removePeer(peerID)
        }

        historicalPeers.removeExpired(now, monoNow)
        
        if (peersToRemove.isNotEmpty()) {
            Log.d(TAG, "Cleaned up ${peersToRemove.size} stale peers")
        }
    }
    
    // MARK: - Fingerprint Management (Centralized)
    
    /**
     * Store fingerprint for a peer after successful Noise handshake
     * This should only be called when a Noise session is established
     * 
     * @param peerID The peer's ID
     * @param publicKey The peer's static public key from Noise handshake
     */
    fun storeFingerprintForPeer(peerID: String, publicKey: ByteArray): String {
        return fingerprintManager.storeFingerprintForPeer(peerID, publicKey)
    }
    
    /**
     * Update peer ID mapping for peer ID rotation
     * 
     * @param oldPeerID The previous peer ID (nullable)
     * @param newPeerID The new peer ID
     * @param fingerprint The persistent fingerprint
     */
    fun updatePeerIDMapping(oldPeerID: String?, newPeerID: String, fingerprint: String) {
        fingerprintManager.updatePeerIDMapping(oldPeerID, newPeerID, fingerprint)
    }
    
    /**
     * Get fingerprint for a specific peer
     * 
     * @param peerID The peer ID to look up
     * @return The fingerprint if found, null otherwise
     */
    fun getFingerprintForPeer(peerID: String): String? {
        return fingerprintManager.getFingerprintForPeer(peerID)
    }
    
    /**
     * Get current peer ID for a specific fingerprint
     * 
     * @param fingerprint The fingerprint to look up
     * @return The current peer ID if found, null otherwise
     */
    fun getPeerIDForFingerprint(fingerprint: String): String? {
        return fingerprintManager.getPeerIDForFingerprint(fingerprint)
    }
    
    /**
     * Check if we have a fingerprint for a specific peer
     * 
     * @param peerID The peer ID to check
     * @return True if we have a fingerprint for this peer, false otherwise
     */
    fun hasFingerprintForPeer(peerID: String): Boolean {
        return fingerprintManager.hasFingerprintForPeer(peerID)
    }
    
    /**
     * Get all current peer ID to fingerprint mappings
     * 
     * @return Immutable copy of all mappings
     */
    fun getAllPeerFingerprints(): Map<String, String> {
        return fingerprintManager.getAllPeerFingerprints()
    }
    
    /**
     * Clear all fingerprint mappings (used for emergency clear)
     */
    fun clearAllFingerprints() {
        fingerprintManager.clearAllFingerprints()
    }
    
    /**
     * Get fingerprint manager debug info
     */
    fun getFingerprintDebugInfo(): String {
        return fingerprintManager.getDebugInfo()
    }
    
    /**
     * Shutdown the manager
     */
    fun shutdown() {
        managerScope.cancel()
        clearAllPeers()
    }
}
