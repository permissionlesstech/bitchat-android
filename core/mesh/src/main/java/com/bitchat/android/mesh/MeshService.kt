package com.bitchat.android.mesh

import com.bitchat.android.groups.GroupMesh
import com.bitchat.android.model.BitchatFilePacket

/**
 * Transport-agnostic mesh service API for UI and routing layers.
 */
interface MeshService : GroupMesh {
    var delegate: MeshDelegate?

    fun startServices()
    fun stopServices()

    /**
     * Broadcasts a public message. Pass the local echo's own time as [timestampMs]: receivers
     * derive the message's identity from it, so reactions only find the echo when the two agree.
     */
    fun sendMessage(
        content: String,
        mentions: List<String> = emptyList(),
        channel: String? = null,
        timestampMs: Long = System.currentTimeMillis()
    )
    fun sendPrivateMessage(content: String, recipientPeerID: String, recipientNickname: String, messageID: String? = null)
    fun sendReadReceipt(messageID: String, recipientPeerID: String, readerNickname: String)
    fun sendDeliveryAck(messageID: String, recipientPeerID: String) {}
    fun sendFavoriteNotification(peerID: String, isFavorite: Boolean) {}
    fun sendVerifyChallenge(peerID: String, noiseKeyHex: String, nonceA: ByteArray)
    fun sendVerifyResponse(peerID: String, noiseKeyHex: String, nonceA: ByteArray)
    /**
     * Keeps a signed notice, or the deletion of one, and broadcasts it. Returns whether it was
     * accepted; nobody has to be in range.
     */
    fun sendBoardPayload(payload: ByteArray): Boolean
    /** Sends a Cashu nearby payload (Noise payload types 0x30–0x34) over the peer's Noise session. */
    fun sendCashu(peerID: String, type: com.bitchat.android.model.NoisePayloadType, body: ByteArray) {}
    /** Broadcasts a signed Cashu payment request, or its cancel. Never replayed through gossip sync. */
    fun broadcastCashu(cancel: Boolean, payload: ByteArray) {}
    /** Remote static key and handshake hash of the peer's established Noise session. */
    fun getNoiseSession(peerID: String): com.bitchat.android.noise.AuthenticatedNoiseSession? = null
    /** Starts the handshake for the session that [getNoiseSession] reports, on the transport Cashu messages use. */
    fun startNoiseSession(peerID: String) = initiateNoiseHandshake(peerID)
    /** Drops the peer's Noise session, so the next handshake makes a new one. */
    fun resetNoiseSession(peerID: String) {}
    fun sendNostrCarrier(payload: ByteArray, recipientPeerID: String? = null): Boolean = false
    fun sendFileBroadcast(file: BitchatFilePacket)
    fun sendFilePrivate(recipientPeerID: String, file: BitchatFilePacket)
    /** Ephemeral live video packet; best-effort, never retransmitted. */
    fun sendVideoFrame(recipientPeerID: String?, payload: ByteArray) {}
    /**
     * A viewer's report about a live video stream, sent to the peer that streams it: inside the
     * Noise session for a private stream, as a signed packet addressed to the streamer otherwise.
     */
    fun sendVideoFeedback(streamerPeerID: String, isPrivate: Boolean, payload: ByteArray) {}
    /** Packets waiting in the busiest outbound link queue; live senders treat growth as congestion. */
    fun liveSendBacklog(): Int = 0
    /** Route-aware outbound backlog for [recipientPeerID] (null: public mesh). */
    fun liveSendBacklog(recipientPeerID: String?): Int = liveSendBacklog()
    /**
     * Live packets per second the route to [recipientPeerID] (null: public mesh) sustains without
     * queueing. Measured BLE links carry about two dozen 512-byte writes per second (higher on 2M PHY).
     */
    fun liveSendPacketBudget(recipientPeerID: String?): Int = 24
    fun prepareFilePrivate(
        recipientPeerID: String,
        file: BitchatFilePacket,
        transferId: String,
        allowLegacyFallback: Boolean
    ): PrivateMediaPreparation
    fun cancelFileTransfer(transferId: String): Boolean

    fun sendBroadcastAnnounce()
    fun sendAnnouncementToPeer(peerID: String)

    fun getPeerRSSI(): Map<String, Int>
    fun getActivePeerCount(): Int
    /** Someone who wrote in the public chat and is out of range by now. Kept for a few hours. */
    fun getHistoricalPeerInfo(peerID: String): PeerInfo? = null
    fun updatePeerInfo(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean
    ): Boolean
    fun getStaticNoisePublicKey(): ByteArray?
    fun shouldShowEncryptionIcon(peerID: String): Boolean
    fun getEncryptedPeers(): List<String>

    fun getDeviceAddressForPeer(peerID: String): String?
    fun getDeviceAddressToPeerMapping(): Map<String, String>
    fun printDeviceAddressesForPeers(): String
    fun getDebugStatus(): String

    fun clearAllInternalData()
    /** Returns true only when every transport's persistent identity was wiped from disk. */
    fun clearAllEncryptionData(): Boolean
}
