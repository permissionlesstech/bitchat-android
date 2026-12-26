package com.bitchat.android.mesh.peer

import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.protocol.BitchatPacket

/**
 * An announcement whose signature was checked, so that nobody has to check it again. Only [verify]
 * creates one: whoever holds it has the proof, and no other module can make one up.
 */
class VerifiedAnnouncement private constructor(
    internal val content: IdentityAnnouncement,
    private val peerID: String,
    packet: BitchatPacket
) {
    private val payload = packet.payload
    private val signature = packet.signature
    private val senderID = packet.senderID

    /** Compares the very arrays that were checked: a changed or rebuilt packet proves nothing. */
    internal fun covers(packet: BitchatPacket, peerID: String): Boolean =
        this.peerID == peerID &&
            payload === packet.payload &&
            signature === packet.signature &&
            senderID === packet.senderID

    internal companion object {
        /** Null unless [packet] is an acceptable announcement that [claimedPeerID] signed. */
        fun verify(
            packet: BitchatPacket,
            claimedPeerID: String,
            nowMs: Long,
            allowHistorical: Boolean,
            verifyEd25519: (signature: ByteArray, data: ByteArray, publicKey: ByteArray) -> Boolean
        ): VerifiedAnnouncement? =
            AnnouncementIdentityValidator.verify(packet, claimedPeerID, nowMs, allowHistorical, verifyEd25519)
                ?.let { VerifiedAnnouncement(it, claimedPeerID, packet) }
    }
}
