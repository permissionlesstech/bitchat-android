package com.bitchat.android.mesh.incoming

import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.PacketProcessor
import com.bitchat.android.mesh.peer.VerifiedAnnouncement
import com.bitchat.android.model.RoutedPacket
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.isActive

/**
 * Handles processing of different message types
 * Extracted from BluetoothMeshService for better separation of concerns
 */
class MessageHandler(private val myPeerID: String, appContext: android.content.Context) {

    // Delegate for callbacks
    var delegate: MessageHandlerDelegate? = null

    // Reference to PacketProcessor for recursive packet handling
    var packetProcessor: PacketProcessor? = null

    // Injectable wall clock for deterministic freshness tests
    var clockMs: () -> Long = { System.currentTimeMillis() }

    // Coroutines
    private val handlerScope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val announceHandler = AnnounceHandler(myPeerID, { delegate }, { clockMs() })
    private val contentHandler = IncomingContentHandler(myPeerID, appContext, { delegate }, { clockMs() })
    private val liveMedia = LiveMediaFrameHandler(myPeerID, appContext) { delegate }
    private val noisePayloadHandler = NoisePayloadHandler(myPeerID, appContext, liveMedia) { delegate }

    /**
     * Handle Noise encrypted transport message - SIMPLIFIED iOS-compatible version
     * Uses NoisePayloadType system exactly like iOS SimplifiedBluetoothService
     *
     * Returns false when the payload could not be decrypted, so callers can treat the
     * packet as not liveness-proving (no lastSeen refresh, no relay).
     */
    suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean = noisePayloadHandler.handle(routed)

    /** Returns false for packets that must be neither stored, relayed nor counted as liveness. */
    fun handleGroupMessage(
        routed: RoutedPacket,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val packet = routed.packet
        if (!GroupMessagePacketPolicy.isAcceptable(packet, nowMs)) return false
        delegate?.onGroupMessageReceived(packet.payload, packet.timestamp.toLong())
        return true
    }

    /**
     * Handle announce message with TLV decoding and signature verification - exactly like iOS
     */
    suspend fun handleAnnounce(routed: RoutedPacket): Boolean {
        return (handleAnnounceWithResult(routed) as? AnnounceHandlingResult.Accepted)?.isFirst ?: false
    }

    suspend fun handleAnnounceWithResult(
        routed: RoutedPacket,
        verified: VerifiedAnnouncement? = null
    ): AnnounceHandlingResult = announceHandler.handle(routed, verified)

    /** Validates and dispatches a `NOSTR_CARRIER` (0x28) payload to the bridge/gateway runtime. */
    suspend fun handleNostrCarrier(routed: RoutedPacket, directedToUs: Boolean): Boolean {
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return false
        val handler = MeshBridgeTraffic.handler
        // Builds without bridge/gateway (e.g. Wear OS) still relay valid broadcast carriers
        // after strict TLV framing, addressing-mode, and geohash checks.
        if (handler == null) {
            val carrier = com.bitchat.android.model.NostrCarrierPacket.decode(routed.packet.payload)
                ?: return false
            return !directedToUs && !carrier.direction.isDirected && carrier.hasValidGeohash()
        }
        return handler.onNostrCarrier(routed.packet.payload, peerID, directedToUs)
    }

    /**
     * Verifies a directed `NOSTR_CARRIER` (0x28) addressed to another peer before relaying.
     *
     * Phones run full structural, kind, geohash, freshness, tag-matching, and Schnorr signature
     * verification through the bounded runtime queue without depositing or injecting locally.
     * Builds without the Nostr/secp256k1 stack (Wear OS) fail closed on TLV framing, directed
     * addressing mode, and canonical geohash.
     */
    suspend fun handleNostrCarrierForRelay(routed: RoutedPacket): Boolean {
        val peerID = routed.peerID ?: return false
        if (peerID == myPeerID) return false
        val handler = MeshBridgeTraffic.handler
        if (handler == null) {
            val carrier = com.bitchat.android.model.NostrCarrierPacket.decode(routed.packet.payload)
                ?: return false
            return carrier.direction.isDirected && carrier.hasValidGeohash()
        }
        return handler.verifyDirectedNostrCarrierForRelay(routed.packet.payload, peerID)
    }

    /**
     * Handle broadcast or private message.
     * Returns false when the packet was rejected (e.g. stale/future broadcast or unverified sender).
     */
    suspend fun handleMessage(routed: RoutedPacket): Boolean = contentHandler.handle(routed)

    /** Validate and ingest an ephemeral public push-to-talk frame. */
    fun handlePublicVoiceFrame(routed: RoutedPacket): Boolean = liveMedia.handlePublicVoiceFrame(routed)

    /** Validate and ingest an ephemeral public live video packet (same rules as live voice). */
    fun handlePublicVideoFrame(routed: RoutedPacket): Boolean = liveMedia.handlePublicVideoFrame(routed)

    /**
     * Handle leave message
     */
    suspend fun handleLeave(routed: RoutedPacket) {
        val packet = routed.packet
        val peerID = routed.peerID ?: "unknown"
        val content = String(packet.payload, Charsets.UTF_8)
        
        if (content.startsWith("#")) {
            // Channel leave
            delegate?.onChannelLeave(content, peerID)
        } else {
            // Peer disconnect
            delegate?.removePeer(peerID)
        }
        
        // Leave message relay is now handled by centralized PacketRelayManager
    }
    
    /**
     * Get debug information
     */
    fun getDebugInfo(): String {
        return buildString {
            appendLine("=== Message Handler Debug Info ===")
            appendLine("Handler Scope Active: ${handlerScope.isActive}")
            appendLine("My Peer ID: $myPeerID")
        }
    }

    /**
     * Shutdown the handler
     */
    fun shutdown() {
        handlerScope.cancel()
    }
}
