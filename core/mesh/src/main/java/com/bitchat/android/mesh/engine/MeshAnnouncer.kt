package com.bitchat.android.mesh.engine

import android.util.Log
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.mesh.MeshBridgeTraffic
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.model.IdentityAnnouncement
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.meshgraph.GossipTLV
import com.bitchat.android.services.meshgraph.MeshGraphService

/** Tells other peers who this one is, which peers it reaches directly, and when it leaves. */
internal class MeshAnnouncer(
    private val myPeerID: String,
    private val transportID: String,
    private val localCapabilities: PeerCapabilities,
    private val encryptionService: EncryptionService,
    private val peerManager: PeerManager,
    private val directPeers: DirectPeers,
    private val packets: MeshPacketFactory,
    private val signer: MeshPacketSigner,
    private val dispatcher: MeshDispatcher,
    private val nickname: () -> String?,
    private val recordForGossip: (BitchatPacket) -> Unit
) {
    fun announce() {
        announcementPacket()?.let(::send)
    }

    /** Announces to [peerID] unless that already happened. */
    fun announceTo(peerID: String) {
        if (peerManager.hasAnnouncedToPeer(peerID)) return
        val packet = announcementPacket() ?: return
        send(packet) { peerManager.markPeerAsAnnouncedTo(peerID) }
    }

    fun leave(payload: ByteArray) {
        dispatcher.broadcast(RoutedPacket(signer.sign(packets.unaddressed(MessageType.LEAVE, payload))))
    }

    /** Tells the app which peers have a link on this transport right now. */
    fun publishDirectPeers(): Set<String> {
        val direct = directPeers.toPublish()
        try { AppStateStore.setTransportDirectPeers(transportID, direct) } catch (_: Exception) { }
        return direct
    }

    private fun send(packet: BitchatPacket, onSent: () -> Unit = {}) {
        val signed = signer.sign(packet)
        dispatcher.broadcast(RoutedPacket(signed))
        onSent()
        recordForGossip(signed)
    }

    private fun announcementPacket(): BitchatPacket? {
        val nickname = nickname() ?: myPeerID
        val staticKey = encryptionService.getStaticPublicKey() ?: run {
            Log.e(TAG, "No static public key available for announcement")
            return null
        }
        val signingKey = encryptionService.getSigningPublicKey() ?: run {
            Log.e(TAG, "No signing public key available for announcement")
            return null
        }
        val announcement = IdentityAnnouncement.forLocalPeer(
            nickname = nickname,
            noisePublicKey = staticKey,
            signingPublicKey = signingKey,
            capabilities = MeshBridgeTraffic.effectiveCapabilities(localCapabilities),
            bridgeGeohash = MeshBridgeTraffic.handler?.advertisedBridgeCell()
        )
        val payload = announcement.encode() ?: run {
            Log.e(TAG, "Failed to encode announcement as TLV")
            return null
        }
        return packets.unaddressed(MessageType.ANNOUNCE, withNeighbors(payload, nickname))
    }

    private fun withNeighbors(announcement: ByteArray, nickname: String): ByteArray {
        var payload = announcement
        try {
            val neighbors = neighbors()
            if (neighbors.isNotEmpty()) payload += GossipTLV.encodeNeighbors(neighbors)
            // Our own node in the mesh graph always shows the neighbor list we announced.
            MeshGraphService.getInstance()
                .updateFromAnnouncement(myPeerID, nickname, neighbors, System.currentTimeMillis().toULong())
        } catch (_: Exception) { }
        return payload
    }

    /**
     * Up to ten direct neighbors across every transport, so that a peer linked over several of
     * them advertises a complete list.
     */
    private fun neighbors(): List<String> {
        val direct = publishDirectPeers()
        val everyTransport = try {
            AppStateStore.getDirectPeers().ifEmpty { direct }
        } catch (_: Exception) {
            direct
        }
        return everyTransport.distinct().take(MAX_NEIGHBORS)
    }

    private companion object {
        const val TAG = "MeshAnnouncer"
        const val MAX_NEIGHBORS = 10
    }
}
