package com.bitchat.android.mesh.peer

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.noise.NoisePeerIdentity
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.util.AppConstants
import com.bitchat.android.util.toHexString

/** Canonical, side-effect-free preflight for a self-signed mesh announcement. */
object AnnouncementIdentityValidator {
    /**
     * Clock skew tolerated on a signed announcement. Shared with [SecurityManager] so no packet
     * type is held to a stricter future bound than the announcement that admits the peer.
     */
    const val MAX_CLOCK_SKEW_MS = 10 * 60 * 1_000L

    /**
     * Historical key-bearing announcements carried over local sync (`TTL = 0`) or restored from
     * the local 6-hour public archive remain acceptable for the 6-hour message window plus one
     * stale-peer grace interval so a peer's final announcement never expires minutes before its
     * last public message.
     */
    const val HISTORICAL_MAX_AGE_MS =
        BroadcastPacketPolicy.PUBLIC_MESSAGE_MAX_AGE_MS + AppConstants.Mesh.STALE_PEER_TIMEOUT_MS

    fun verify(
        packet: BitchatPacket,
        claimedPeerID: String,
        nowMs: Long = System.currentTimeMillis(),
        allowHistorical: Boolean = false,
        verifyEd25519: (signature: ByteArray, data: ByteArray, publicKey: ByteArray) -> Boolean
    ): IdentityAnnouncement? {
        if (packet.type != MessageType.ANNOUNCE.value) return null
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return null
        val ts = packet.timestamp.toLong()
        if (ts > nowMs + MAX_CLOCK_SKEW_MS) return null
        val maxPastAgeMs = if (allowHistorical) HISTORICAL_MAX_AGE_MS else MAX_CLOCK_SKEW_MS
        if (ts < nowMs - maxPastAgeMs) return null
        val announcement = IdentityAnnouncement.decode(packet.payload) ?: return null
        if (announcement.signingPublicKey.size != 32) return null

        val derivedPeerID = NoisePeerIdentity.derivePeerID(announcement.noisePublicKey) ?: return null
        if (packet.senderID.toHexString() != derivedPeerID || claimedPeerID != derivedPeerID) return null

        val signature = packet.signature ?: return null
        val canonicalData = packet.toBinaryDataForSigning() ?: return null
        return if (verifyEd25519(signature, canonicalData, announcement.signingPublicKey)) {
            announcement
        } else {
            null
        }
    }
}
