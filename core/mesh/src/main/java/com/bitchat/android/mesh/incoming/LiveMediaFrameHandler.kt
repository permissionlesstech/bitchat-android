package com.bitchat.android.mesh.incoming

import android.content.Context
import com.bitchat.android.features.video.VideoBurstPacket
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.features.voice.VoiceBurstPacket
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.util.toHexString

/** Checks live voice and video frames and passes them to the players. */
internal class LiveMediaFrameHandler(
    private val myPeerID: String,
    private val appContext: Context,
    private val currentDelegate: () -> MessageHandlerDelegate?
) {
    private val delegate: MessageHandlerDelegate? get() = currentDelegate()

    /**
     * Ingest a push-to-talk frame from a Noise session. One that names a private group is played
     * there and nowhere else: without permission it is dropped, never shown as a direct message.
     */
    fun handlePrivateVoiceFrame(
        peerID: String,
        remoteStaticKey: ByteArray,
        payload: ByteArray,
        timestampMs: Long
    ): Boolean {
        val groupID = (VoiceBurstPacket.decode(payload) ?: return false).groupID
        if (groupID != null) {
            val route = MeshGroupTraffic.handler?.groupVoiceRoute(remoteStaticKey, groupID)
                ?: return true
            return LiveVoiceManager.getInstance(appContext)
                .handleGroupFrame(peerID, route, payload, timestampMs)
        }
        return LiveVoiceManager.getInstance(appContext).handleFrame(
            peerID = peerID,
            nickname = delegate?.getPeerNickname(peerID) ?: peerID,
            scope = LiveVoiceScope.DIRECT_MESSAGE,
            payload = payload,
            timestampMs = timestampMs
        )
    }

    /** Validate and ingest an ephemeral public push-to-talk frame. */
    fun handlePublicVoiceFrame(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return true
        val recipient = packet.recipientID
        if (recipient != null && !recipient.contentEquals(delegate?.getBroadcastRecipient())) return false
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val ageMs = System.currentTimeMillis() - packet.timestamp.toLong()
        if (ageMs !in -30_000L..30_000L) return false
        val peerInfo = delegate?.getPeerInfo(peerID)
        if (peerInfo == null || !peerInfo.isVerifiedNickname) return false
        return LiveVoiceManager.getInstance(appContext).handleFrame(
            peerID = peerID,
            nickname = delegate?.getPeerNickname(peerID) ?: peerID,
            scope = LiveVoiceScope.PUBLIC_MESH,
            payload = packet.payload,
            timestampMs = packet.timestamp.toLong()
        )
    }
    
    /** Validate and ingest an ephemeral public live video packet (same rules as live voice). */
    fun handlePublicVideoFrame(routed: RoutedPacket): Boolean {
        val packet = routed.packet
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return true
        val recipient = packet.recipientID
        val isBroadcast = recipient == null || recipient.contentEquals(delegate?.getBroadcastRecipient())
        // Media goes to everyone; a viewer's report goes to the streamer and nobody else.
        val isFeedback = VideoBurstPacket.isFeedback(packet.payload)
        if (isBroadcast == isFeedback) return false
        if (packet.timestamp > Long.MAX_VALUE.toULong()) return false
        val ageMs = System.currentTimeMillis() - packet.timestamp.toLong()
        if (ageMs !in -30_000L..30_000L) return false
        val peerInfo = delegate?.getPeerInfo(peerID)
        if (peerInfo == null || !peerInfo.isVerifiedNickname) return false
        if (isFeedback && recipient?.toHexString() != myPeerID) {
            // Someone else's report passing through: relay it if it is well formed, never read it.
            return VideoBurstPacket.decode(packet.payload) != null
        }
        val sink = LiveVideoIngress.sink
            // No local player: relay only structurally valid packets.
            ?: return VideoBurstPacket.decode(packet.payload) != null
        return sink.handleFrame(
            peerID = peerID,
            nickname = delegate?.getPeerNickname(peerID) ?: peerID,
            isPrivate = false,
            payload = packet.payload,
            timestampMs = packet.timestamp.toLong()
        )
    }
}
