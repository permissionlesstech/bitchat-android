package com.bitchat.android.mesh.engine

import android.util.Log
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.crypto.EncryptionService
import com.bitchat.android.favorites.FavoriteControlMessage
import com.bitchat.android.mesh.MeshDelegate
import com.bitchat.android.mesh.MeshGroupTraffic
import com.bitchat.android.mesh.MeshHooks
import com.bitchat.android.mesh.SecurityManager
import com.bitchat.android.mesh.TransportBridgeService
import com.bitchat.android.mesh.incoming.MessageHandlerDelegate
import com.bitchat.android.mesh.peer.AuthenticatedPeerStateCoordinator
import com.bitchat.android.mesh.peer.PeerManager
import com.bitchat.android.model.AuthenticatedPeerState
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.model.PeerInfo
import com.bitchat.android.model.RoutedPacket
import com.bitchat.android.noise.AuthenticatedNoiseSession
import com.bitchat.android.noise.NoiseDecryptionResult
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.SpecialRecipients
import com.bitchat.android.sync.GossipSyncManager
import java.util.Date

/** What the message handler needs from the engine, and where decoded messages go. */
internal class MeshMessageEvents(
    private val transportID: String,
    private val peerManager: PeerManager,
    private val securityManager: SecurityManager,
    private val encryptionService: EncryptionService,
    private val peerState: () -> AuthenticatedPeerStateCoordinator,
    private val gossip: () -> GossipSyncManager,
    private val signer: MeshPacketSigner,
    private val dispatcher: MeshDispatcher,
    private val handshakes: MeshHandshakes,
    private val hooks: MeshHooks,
    private val delegate: () -> MeshDelegate?
) : MessageHandlerDelegate {

    // Peers

    override fun addOrUpdatePeer(peerID: String, nickname: String): Boolean =
        peerManager.addOrUpdatePeer(peerID, nickname)

    override fun removePeer(peerID: String) {
        peerManager.removePeer(peerID)
        gossip().removeGroupMessagesFrom(peerID)
    }

    override fun getPeerNickname(peerID: String): String? = peerManager.getPeerNickname(peerID)

    override fun getNetworkSize(): Int = peerManager.getActivePeerCount()

    override fun getMyNickname(): String? = delegate()?.getNickname()

    override fun getPeerInfo(peerID: String): PeerInfo? = peerManager.getPeerInfo(peerID)

    override fun getHistoricalPeerInfo(peerID: String): PeerInfo? =
        peerManager.getHistoricalPeerInfo(peerID)

    override fun recordHistoricalPeerFromVerifiedAnnouncement(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        announcedAtMs: Long,
        forceReplace: Boolean
    ): Boolean = peerManager.recordHistoricalPeerFromVerifiedAnnouncement(
        peerID = peerID,
        nickname = nickname,
        noisePublicKey = noisePublicKey,
        signingPublicKey = signingPublicKey,
        announcedAtMs = announcedAtMs,
        forceReplace = forceReplace
    )

    override fun updatePeerInfoFromVerifiedAnnouncement(
        peerID: String,
        nickname: String,
        noisePublicKey: ByteArray,
        signingPublicKey: ByteArray,
        isVerified: Boolean,
        capabilities: PeerCapabilities?,
        bridgeGeohash: String?,
        announcementAtMs: Long
    ): Boolean = peerManager.updatePeerInfoFromVerifiedAnnouncement(
        peerID,
        nickname,
        noisePublicKey,
        signingPublicKey,
        isVerified,
        capabilities,
        bridgeGeohash,
        announcementAtMs
    )

    // Packets

    override fun sendPacket(packet: BitchatPacket) {
        dispatcher.broadcast(RoutedPacket(signer.sign(packet)))
    }

    override fun relayPacket(routed: RoutedPacket) {
        dispatcher.broadcast(routed)
    }

    override fun getBroadcastRecipient(): ByteArray = SpecialRecipients.BROADCAST

    // Cryptography

    override fun verifySignature(packet: BitchatPacket, peerID: String): Boolean =
        securityManager.verifySignature(packet, peerID)

    override fun encryptForPeer(data: ByteArray, recipientPeerID: String): ByteArray? =
        securityManager.encryptForPeer(data, recipientPeerID)

    override fun decryptFromPeer(encryptedData: ByteArray, senderPeerID: String): NoiseDecryptionResult? =
        securityManager.decryptFromPeer(encryptedData, senderPeerID)

    override fun verifyEd25519Signature(signature: ByteArray, data: ByteArray, publicKey: ByteArray): Boolean =
        encryptionService.verifyEd25519Signature(signature, data, publicKey)

    override fun getAuthenticatedSigningKey(noisePublicKey: ByteArray): ByteArray? =
        peerState().persistedSigningKeyFor(noisePublicKey)

    override fun isPrivateMediaPinned(noisePublicKey: ByteArray): Boolean =
        peerState().isPrivateMediaPinned(noisePublicKey)

    // Noise sessions

    override fun hasNoiseSession(peerID: String): Boolean =
        encryptionService.hasEstablishedSession(peerID)

    override fun hasOtherTransportNoiseSession(peerID: String): Boolean =
        TransportBridgeService.hasOtherTransportSession(transportID, peerID)

    override fun removeNoiseSession(peerID: String) {
        hooks.onSessionRemoved?.invoke(peerID)
        try {
            encryptionService.removePeer(peerID)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to remove Noise session for $peerID: ${e.message}")
        }
    }

    override fun initiateNoiseHandshake(peerID: String) = handshakes.initiate(peerID)

    override fun onAuthenticatedPeerStateReceived(
        peerID: String,
        state: AuthenticatedPeerState,
        authenticatedSession: AuthenticatedNoiseSession
    ) {
        peerState().receive(peerID, state, authenticatedSession)
    }

    // Decoded messages

    override fun decryptChannelMessage(encryptedContent: ByteArray, channel: String): String? =
        delegate()?.decryptChannelMessage(encryptedContent, channel)

    override fun hasMessage(messageID: String): Boolean = AppStateStore.hasSeenMessage(messageID)

    /**
     * An admitted message goes to the screen, or is reported when there is none. Screens come and go
     * on another thread: one that leaves during the call may have missed the message, so that is
     * reported as well. One that comes during the call reads the message from the app state.
     */
    override fun onMessageReceived(message: BitchatMessage) {
        if (hooks.onMessageReceived?.invoke(message) == false) return
        val screen = delegate()
        screen?.didReceiveMessage(message)
        if (screen == null || delegate() == null) hooks.onMessageWithoutScreen?.invoke(message)
    }

    override fun onChannelLeave(channel: String, fromPeer: String) {
        delegate()?.didReceiveChannelLeave(channel, fromPeer)
    }

    override fun onDeliveryAckReceived(messageID: String, peerID: String) {
        try { hooks.onDeliveryAckReceived?.invoke(messageID, peerID) } catch (_: Exception) { }
        recordStatus(messageID, DeliveryStatus.Delivered(peerID, Date()))
        delegate()?.didReceiveDeliveryAck(messageID, peerID)
    }

    override fun onReadReceiptReceived(messageID: String, peerID: String) {
        try { hooks.onReadReceiptReceived?.invoke(messageID, peerID) } catch (_: Exception) { }
        recordStatus(messageID, DeliveryStatus.Read(peerID, Date()))
        delegate()?.didReceiveReadReceipt(messageID, peerID)
    }

    /** Kept even while no screen is attached, so that the next one shows the progress. */
    private fun recordStatus(messageID: String, status: DeliveryStatus) {
        try { AppStateStore.updatePrivateMessageStatus(messageID, status) } catch (_: Exception) { }
    }

    override fun onVerifyChallengeReceived(peerID: String, payload: ByteArray, timestampMs: Long) {
        delegate()?.didReceiveVerifyChallenge(peerID, payload, timestampMs)
    }

    override fun onVerifyResponseReceived(peerID: String, payload: ByteArray, timestampMs: Long) {
        delegate()?.didReceiveVerifyResponse(peerID, payload, timestampMs)
    }

    override fun onGroupInviteReceived(
        peerID: String,
        authenticatedRemoteStaticKey: ByteArray,
        payload: ByteArray
    ) {
        MeshGroupTraffic.handler?.onGroupInvite(authenticatedRemoteStaticKey, payload)
    }

    override fun onGroupKeyUpdateReceived(
        peerID: String,
        authenticatedRemoteStaticKey: ByteArray,
        payload: ByteArray
    ) {
        MeshGroupTraffic.handler?.onGroupKeyUpdate(authenticatedRemoteStaticKey, payload)
    }

    override fun onGroupMessageReceived(payload: ByteArray, timestampMs: Long) {
        MeshGroupTraffic.handler?.onGroupMessage(payload)
    }

    override fun favoriteNotice(
        control: FavoriteControlMessage,
        peerName: String,
        weFavoriteThem: Boolean
    ): String = hooks.favoriteNotice?.invoke(control, peerName, weFavoriteThem)
        ?: control.notice(peerName, weFavoriteThem)

    override fun onPeerFavoritedUs(conversationID: String, senderNickname: String, isMutual: Boolean) {
        try { hooks.onPeerFavoritedUs?.invoke(conversationID, senderNickname, isMutual) } catch (_: Exception) { }
    }

    private companion object {
        const val TAG = "MeshMessageEvents"
    }
}
