package com.bitchat.android.mesh.incoming

import android.util.Log
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.peer.AnnouncementIdentityValidator
import com.bitchat.android.model.PeerNickname
import com.bitchat.android.model.RoutedPacket

sealed class AnnounceHandlingResult {
    data class Accepted(val isFirst: Boolean) : AnnounceHandlingResult()
    object HistoricalAccepted : AnnounceHandlingResult()
    object Rejected : AnnounceHandlingResult()
}

/** Verifies identity announcements and records the peers they introduce. */
internal class AnnounceHandler(
    private val myPeerID: String,
    private val currentDelegate: () -> MessageHandlerDelegate?,
    private val clockMs: () -> Long
) {
    private val delegate: MessageHandlerDelegate? get() = currentDelegate()

    fun handle(routed: RoutedPacket): AnnounceHandlingResult {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"

        if (peerID == myPeerID) return AnnounceHandlingResult.Rejected

        // Peers use wall-clock packet timestamps; tolerate moderate device clock skew
        // during identity learning, or later signed messages cannot be verified.
        // Local sync responses (TTL = 0) may also carry historical key-bearing announcements
        // older than STALE_PEER_TIMEOUT_MS (up to 6 hours) so departed senders' public messages
        // can be verified without marking those peers online.
        if (packet.timestamp > Long.MAX_VALUE.toULong()) {
            return AnnounceHandlingResult.Rejected
        }
        val now = clockMs()
        val packetTs = packet.timestamp.toLong()
        val ageMs = now - packetTs
        val isHistoricalSyncAnnounce =
            packet.ttl == com.bitchat.android.util.AppConstants.SYNC_TTL_HOPS &&
                ageMs > com.bitchat.android.util.AppConstants.Mesh.STALE_PEER_TIMEOUT_MS &&
                ageMs <= AnnouncementIdentityValidator.HISTORICAL_MAX_AGE_MS
        if (!isHistoricalSyncAnnounce) {
            val clockSkewMs = kotlin.math.abs(ageMs)
            if (clockSkewMs > ANNOUNCE_CLOCK_SKEW_TOLERANCE_MS) {
                Log.w(TAG, "Ignoring ANNOUNCE from ${peerID.take(8)} with excessive clock skew (${clockSkewMs}ms > ${ANNOUNCE_CLOCK_SKEW_TOLERANCE_MS}ms)")
                return AnnounceHandlingResult.Rejected
            }
        }
        
        val cached = packet.cachedVerifiedAnnouncement
        val announcement = if (
            cached != null &&
            cached.peerID == peerID &&
            cached.payloadRef === packet.payload &&
            cached.signatureRef === packet.signature &&
            cached.senderIDRef === packet.senderID &&
            cached.announcement is com.bitchat.android.model.IdentityAnnouncement
        ) {
            cached.announcement
        } else {
            AnnouncementIdentityValidator.verify(
                packet = packet,
                claimedPeerID = peerID,
                nowMs = now,
                allowHistorical = isHistoricalSyncAnnounce
            ) { signature, data, key ->
                delegate?.verifyEd25519Signature(signature, data, key) ?: false
            }
        }
        if (announcement == null) {
            Log.w(TAG, "Rejecting malformed, unbound, or invalidly signed ANNOUNCE from ${peerID.take(8)}")
            return AnnounceHandlingResult.Rejected
        }

        val persistedSigningKey = delegate?.getAuthenticatedSigningKey(announcement.noisePublicKey)
        if (persistedSigningKey != null &&
            !persistedSigningKey.contentEquals(announcement.signingPublicKey)
        ) {
            Log.w(TAG, "Rejecting ANNOUNCE Ed key that conflicts with authenticated peer state")
            return AnnounceHandlingResult.Rejected
        }
        val matchesAuthenticatedSigningKey = persistedSigningKey != null &&
            persistedSigningKey.contentEquals(announcement.signingPublicKey)

        var verified = true

        // Check for existing peer with different noise public key
        // If existing peer has a different noise public key, do not consider this verified
        val existingPeer = delegate?.getPeerInfo(peerID)
            ?: delegate?.getHistoricalPeerInfo(peerID)
        
        if (existingPeer != null && existingPeer.noisePublicKey != null && !existingPeer.noisePublicKey!!.contentEquals(announcement.noisePublicKey)) {
            Log.w(TAG, "Announce key mismatch for ${peerID.take(8)} - keeping unverified")
            verified = false
        }

        if (
            !matchesAuthenticatedSigningKey &&
            existingPeer?.signingPublicKey != null &&
            !existingPeer.signingPublicKey!!.contentEquals(announcement.signingPublicKey)
        ) {
            Log.w(
                TAG,
                "Rejecting signing-key replacement for ${peerID.take(8)} without authenticated peer-state proof"
            )
            verified = false
        }

        // Require verified announce; ignore otherwise (no backward compatibility)
        if (!verified) {
            return AnnounceHandlingResult.Rejected
        }
        
        // Extract nickname and public keys from TLV data
        val nickname = PeerNickname.orAnonymous(announcement.nickname, peerID)
        val noisePublicKey = announcement.noisePublicKey
        val signingPublicKey = announcement.signingPublicKey

        if (isHistoricalSyncAnnounce) {
            val recorded = delegate?.recordHistoricalPeerFromVerifiedAnnouncement(
                peerID = peerID,
                nickname = nickname,
                noisePublicKey = noisePublicKey,
                signingPublicKey = signingPublicKey,
                announcedAtMs = packetTs,
                forceReplace = matchesAuthenticatedSigningKey
            ) ?: false
            if (!recorded) {
                return AnnounceHandlingResult.Rejected
            }
            Log.d(TAG, "Recorded historical signing key from sync announce for $peerID ($nickname)")
            return AnnounceHandlingResult.HistoricalAccepted
        }
        
        // Update peer info with verification status through new method
        val isFirstAnnounce = delegate?.updatePeerInfoFromVerifiedAnnouncement(
            peerID = peerID,
            nickname = nickname,
            noisePublicKey = noisePublicKey,
            signingPublicKey = signingPublicKey,
            isVerified = true,
            capabilities = announcement.capabilities,
            bridgeGeohash = announcement.bridgeGeohash,
            announcementAtMs = packetTs
        ) ?: false

        try {
            MeshBridgeTraffic.handler?.onVerifiedAnnouncement(peerID, announcement)
        } catch (_: Exception) { }

        // Update mesh graph from gossip neighbors (only if TLV present)
        try {
            val neighborsOrNull = com.bitchat.android.services.meshgraph.GossipTLV.decodeNeighborsFromAnnouncementPayload(packet.payload)
            com.bitchat.android.services.meshgraph.MeshGraphService.getInstance()
                .updateFromAnnouncement(peerID, nickname, neighborsOrNull, packet.timestamp)
        } catch (_: Exception) { }

        Log.d(TAG, "Verified announce from $peerID ($nickname)")
        return AnnounceHandlingResult.Accepted(isFirstAnnounce)
    }

    private companion object {
        const val TAG = "MessageHandler"
        const val ANNOUNCE_CLOCK_SKEW_TOLERANCE_MS = 10 * 60 * 1000L
    }
}
