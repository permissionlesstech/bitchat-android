package com.bitchat.android.mesh.peer

import com.bitchat.android.model.PeerCapabilities

/**
 * Peer information structure with verification status
 * Compatible with iOS PeerInfo structure
 */
data class PeerInfo(
    val id: String,
    var nickname: String,
    var isConnected: Boolean,
    var isDirectConnection: Boolean,
    var noisePublicKey: ByteArray?,
    var signingPublicKey: ByteArray?,      // NEW: Ed25519 public key for verification
    var isVerifiedNickname: Boolean,       // NEW: Verification status flag
    @Volatile var lastSeen: Long,  // Using Long instead of Date for simplicity
    var capabilities: PeerCapabilities? = null, // null means a signed old-client announce omitted TLV 0x05
    var hasVerifiedAnnouncement: Boolean = false,
    /** Noise key that the preserved capability state was actually signed alongside. */
    var verifiedAnnouncementNoisePublicKey: ByteArray? = null,
    /** Precision-6 mesh-bridge rendezvous geohash cell from signed announce TLV 0x06. */
    var bridgeGeohash: String? = null,
    /** Wall-clock timestamp when the latest verified announcement was applied for this peer. */
    var verifiedAnnouncementAtMs: Long = 0L
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (javaClass != other?.javaClass) return false
        
        other as PeerInfo
        
        if (id != other.id) return false
        if (nickname != other.nickname) return false
        if (isConnected != other.isConnected) return false
        if (isDirectConnection != other.isDirectConnection) return false
        if (noisePublicKey != null) {
            if (other.noisePublicKey == null) return false
            if (!noisePublicKey.contentEquals(other.noisePublicKey)) return false
        } else if (other.noisePublicKey != null) return false
        if (signingPublicKey != null) {
            if (other.signingPublicKey == null) return false
            if (!signingPublicKey.contentEquals(other.signingPublicKey)) return false
        } else if (other.signingPublicKey != null) return false
        if (isVerifiedNickname != other.isVerifiedNickname) return false
        if (lastSeen != other.lastSeen) return false
        if (capabilities != other.capabilities) return false
        if (hasVerifiedAnnouncement != other.hasVerifiedAnnouncement) return false
        val thisVerifiedAnnouncementKey = verifiedAnnouncementNoisePublicKey
        val otherVerifiedAnnouncementKey = other.verifiedAnnouncementNoisePublicKey
        if (thisVerifiedAnnouncementKey != null) {
            if (otherVerifiedAnnouncementKey == null) return false
            if (!thisVerifiedAnnouncementKey.contentEquals(otherVerifiedAnnouncementKey)) return false
        } else if (otherVerifiedAnnouncementKey != null) return false
        if (bridgeGeohash != other.bridgeGeohash) return false
        if (verifiedAnnouncementAtMs != other.verifiedAnnouncementAtMs) return false
        
        return true
    }
    
    override fun hashCode(): Int {
        var result = id.hashCode()
        result = 31 * result + nickname.hashCode()
        result = 31 * result + isConnected.hashCode()
        result = 31 * result + isDirectConnection.hashCode()
        result = 31 * result + (noisePublicKey?.contentHashCode() ?: 0)
        result = 31 * result + (signingPublicKey?.contentHashCode() ?: 0)
        result = 31 * result + isVerifiedNickname.hashCode()
        result = 31 * result + lastSeen.hashCode()
        result = 31 * result + (capabilities?.hashCode() ?: 0)
        result = 31 * result + hasVerifiedAnnouncement.hashCode()
        result = 31 * result + (verifiedAnnouncementNoisePublicKey?.contentHashCode() ?: 0)
        result = 31 * result + (bridgeGeohash?.hashCode() ?: 0)
        result = 31 * result + verifiedAnnouncementAtMs.hashCode()
        return result
    }
}
