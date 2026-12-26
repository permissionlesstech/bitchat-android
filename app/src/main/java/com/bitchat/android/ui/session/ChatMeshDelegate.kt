package com.bitchat.android.ui.session

import com.bitchat.android.cashu.CashuPayments
import com.bitchat.android.mesh.BluetoothMeshDelegate
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.MediaSendingManager
import com.bitchat.android.ui.MeshDelegateHandler
import com.bitchat.android.ui.VerificationHandler
import dagger.hilt.android.scopes.ActivityRetainedScoped
import javax.inject.Inject

/**
 * Bridges [BluetoothMeshDelegate] callbacks from the mesh transport layer to the session's
 * message, verification, and media handlers without coupling transports to a ViewModel.
 */
@ActivityRetainedScoped
class ChatMeshDelegate @Inject constructor(
    private val meshDelegateHandler: MeshDelegateHandler,
    private val verificationHandler: VerificationHandler,
    private val mediaSendingManager: MediaSendingManager,
    private val cashuPayments: CashuPayments
) : BluetoothMeshDelegate {

    override fun didReceiveMessage(message: BitchatMessage) {
        meshDelegateHandler.didReceiveMessage(message)
    }

    override fun didUpdatePeerList(peers: List<String>) {
        cashuPayments.onPeers(peers)
        meshDelegateHandler.didUpdatePeerList(peers)
    }

    override fun didReceiveChannelLeave(channel: String, fromPeer: String) {
        meshDelegateHandler.didReceiveChannelLeave(channel, fromPeer)
    }

    override fun didReceiveDeliveryAck(messageID: String, recipientPeerID: String) {
        meshDelegateHandler.didReceiveDeliveryAck(messageID, recipientPeerID)
    }

    override fun didReceiveReadReceipt(messageID: String, recipientPeerID: String) {
        meshDelegateHandler.didReceiveReadReceipt(messageID, recipientPeerID)
    }

    override fun didReceiveVerifyChallenge(peerID: String, payload: ByteArray, timestampMs: Long) {
        verificationHandler.didReceiveVerifyChallenge(peerID, payload)
    }

    override fun didReceiveVerifyResponse(peerID: String, payload: ByteArray, timestampMs: Long) {
        verificationHandler.didReceiveVerifyResponse(peerID, payload)
    }

    override fun didReceiveCashu(
        peerID: String,
        type: com.bitchat.android.model.NoisePayloadType,
        body: ByteArray,
        session: com.bitchat.android.noise.AuthenticatedNoiseSession
    ) {
        cashuPayments.onMessage(peerID, type, body, session)
    }

    override fun didReceiveCashuBroadcast(peerID: String, cancel: Boolean, payload: ByteArray) {
        cashuPayments.onBroadcast(peerID, cancel, payload)
    }

    override fun didResolvePrivateMediaPolicy(peerID: String) {
        mediaSendingManager.retryPendingPrivateMedia(peerID)
    }

    override fun decryptChannelMessage(encryptedContent: ByteArray, channel: String): String? {
        return meshDelegateHandler.decryptChannelMessage(encryptedContent, channel)
    }

    override fun getNickname(): String? {
        return meshDelegateHandler.getNickname()
    }

    override fun isFavorite(peerID: String): Boolean {
        return meshDelegateHandler.isFavorite(peerID)
    }
}
