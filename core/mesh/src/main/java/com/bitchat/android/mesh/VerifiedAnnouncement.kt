package com.bitchat.android.mesh

import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.protocol.BitchatPacket

/** A successful signature check scoped to one incoming announcement. */
class VerifiedAnnouncement private constructor(
    internal val content: IdentityAnnouncement,
    private val peerID: String,
    private val original: BitchatPacket,
    private val signedBytes: ByteArray,
    private val signature: ByteArray,
    private val payload: ByteArray
) {
    // The wire representation can be cached separately from the decoded, mutable payload.
    internal fun covers(packet: BitchatPacket, peerID: String): Boolean =
        original === packet && this.peerID == peerID &&
            payload.contentEquals(packet.payload) &&
            signature.contentEquals(packet.signature) &&
            signedBytes.contentEquals(packet.toBinaryDataForSigning())

    internal companion object {
        /** Null unless [packet] is an acceptable announcement that [claimedPeerID] signed. */
        fun verify(
            packet: BitchatPacket,
            claimedPeerID: String,
            nowMs: Long,
            allowHistorical: Boolean,
            verifyEd25519: (signature: ByteArray, data: ByteArray, publicKey: ByteArray) -> Boolean
        ): VerifiedAnnouncement? {
            val payload = packet.payload.copyOf()
            val signature = packet.signature?.copyOf() ?: return null
            var signedBytes: ByteArray? = null
            val announcement = AnnouncementIdentityValidator.verify(
                packet, claimedPeerID, nowMs, allowHistorical
            ) { received, data, key ->
                signedBytes = data
                signature.contentEquals(received) && verifyEd25519(signature, data, key)
            } ?: return null
            return VerifiedAnnouncement(
                announcement, claimedPeerID, packet, signedBytes ?: return null, signature, payload
            )
        }
    }
}
