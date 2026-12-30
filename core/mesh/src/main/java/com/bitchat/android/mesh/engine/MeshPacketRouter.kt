package com.bitchat.android.mesh.engine

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.mesh.FragmentManager
import com.bitchat.android.mesh.MeshHooks
import com.bitchat.android.mesh.PacketAdmission
import com.bitchat.android.mesh.PacketProcessorDelegate
import com.bitchat.android.mesh.SecurityManager
import com.bitchat.android.mesh.incoming.AnnounceHandlingResult
import com.bitchat.android.mesh.incoming.MessageHandler
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.mesh.peer.VerifiedAnnouncement
import com.bitchat.android.model.RequestSyncPacket
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.GossipSyncManager

/** Hands each incoming packet to its handler and keeps the public ones for gossip. */
internal class MeshPacketRouter(
    private val peerManager: PeerManager,
    private val securityManager: SecurityManager,
    private val messageHandler: MessageHandler,
    private val fragmentManager: FragmentManager,
    private val gossip: () -> GossipSyncManager,
    private val announcer: MeshAnnouncer,
    private val dispatcher: MeshDispatcher,
    private val hooks: MeshHooks,
    private val recordForGossip: (BitchatPacket) -> Unit
) : PacketProcessorDelegate {

    override fun admit(packet: BitchatPacket, peerID: String): PacketAdmission =
        securityManager.admit(packet, peerID)

    override fun updatePeerLastSeen(peerID: String) = peerManager.updatePeerLastSeen(peerID)

    override fun getPeerNickname(peerID: String): String? = peerManager.getPeerNickname(peerID)

    override fun getNetworkSize(): Int = peerManager.getActivePeerCount()

    override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST

    override suspend fun handleNoiseHandshake(routed: RoutedPacket): Boolean =
        securityManager.handleNoiseHandshake(routed)

    override suspend fun handleNoiseEncrypted(routed: RoutedPacket): Boolean =
        messageHandler.handleNoiseEncrypted(routed)

    override suspend fun handleAnnounce(routed: RoutedPacket, verified: VerifiedAnnouncement?): Boolean =
        when (val result = messageHandler.handleAnnounceWithResult(routed, verified)) {
            AnnounceHandlingResult.Rejected -> false
            AnnounceHandlingResult.HistoricalAccepted -> {
                // Gossip keeps the keys of a departed peer for later sync, but nobody shows it as
                // online or relays its stale announcement.
                recordForGossip(routed.packet)
                false
            }
            is AnnounceHandlingResult.Accepted -> {
                hooks.onAnnounceProcessed?.invoke(routed, result.isFirst)
                recordForGossip(routed.packet)
                true
            }
        }

    override suspend fun handleMessage(routed: RoutedPacket): Boolean {
        if (!messageHandler.handleMessage(routed)) return false
        val packet = routed.packet
        val isSynced = packet.type == MessageType.MESSAGE.value ||
            packet.type == MessageType.FILE_TRANSFER.value
        if (isSynced && BroadcastPacketPolicy.isBroadcast(packet)) recordForGossip(packet)
        return true
    }

    override suspend fun handleGroupMessage(routed: RoutedPacket): Boolean {
        if (!messageHandler.handleGroupMessage(routed)) return false
        recordForGossip(routed.packet)
        return true
    }

    override suspend fun handleNostrCarrier(routed: RoutedPacket, directedToUs: Boolean): Boolean =
        messageHandler.handleNostrCarrier(routed, directedToUs)

    override suspend fun handleNostrCarrierForRelay(routed: RoutedPacket): Boolean =
        messageHandler.handleNostrCarrierForRelay(routed)

    override fun handleVoiceFrame(routed: RoutedPacket): Boolean =
        messageHandler.handlePublicVoiceFrame(routed)

    override fun handleVideoFrame(routed: RoutedPacket): Boolean =
        messageHandler.handlePublicVideoFrame(routed)

    override suspend fun handleLeave(routed: RoutedPacket) {
        messageHandler.handleLeave(routed)
    }

    override fun handleFragment(packet: BitchatPacket): BitchatPacket? {
        if (packet.type == MessageType.FRAGMENT.value &&
            BroadcastPacketPolicy.isBroadcast(packet) &&
            BroadcastPacketPolicy.isFreshBroadcast(packet)
        ) {
            recordForGossip(packet)
        }
        return fragmentManager.handleFragment(packet)
    }

    override fun sendAnnouncementToPeer(peerID: String) = announcer.announceTo(peerID)

    override fun relayPacket(routed: RoutedPacket) {
        dispatcher.broadcast(routed)
    }

    override fun sendToPeer(peerID: String, routed: RoutedPacket): Boolean =
        dispatcher.sendToPeer(peerID, routed)

    override fun handleRequestSync(routed: RoutedPacket) {
        val fromPeer = routed.peerID ?: return
        val request = RequestSyncPacket.decode(routed.packet.payload) ?: return
        gossip().handleRequestSync(fromPeer, request)
    }
}
