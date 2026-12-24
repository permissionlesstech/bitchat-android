package com.bitchat.android.chat.media

import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.PrivateMediaPreparation
import com.bitchat.android.mesh.PrivateMediaRejection
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sends private files over the mesh, one at a time. A file waits here until the contact is ready
 * for it, and needs consent for exactly that send before it may go out unencrypted.
 */
internal class PrivateMeshMediaSender(
    private val scope: CoroutineScope,
    private val messageManager: MessageManager,
    private val messages: MediaChatMessages,
    private val transfers: MediaTransferTracker,
    private val internetRoute: InternetMediaRoute,
    private val getString: (Int) -> String,
    private val mediaWorkDispatcher: CoroutineDispatcher,
    private val returnToComposer: (peerID: String, filePath: String, type: BitchatMessageType) -> Unit,
    private val getMeshService: () -> MeshService
) {
    private companion object {
        const val TAG = "PrivateMeshMediaSender"
    }

    private val meshService: MeshService
        get() = getMeshService()

    private val pendingState = PendingPrivateMediaState()
    val legacyPrivateMediaConsent: StateFlow<LegacyPrivateMediaConsentRequest?> =
        pendingState.legacyPrivateMediaConsent
    val waitingConversationID: StateFlow<String?> = pendingState.waitingConversationID

    fun isOnMesh(meshPeerID: String?): Boolean = meshPeerID != null &&
        runCatching { meshService.getPeerInfo(meshPeerID)?.isConnected }.getOrNull() == true

    fun isWaitingToBeSent(filePath: String): Boolean = pendingState.isWaitingToBeSent(filePath)

    suspend fun send(
        recipient: PrivateMediaRecipient,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType
    ) {
        val payload = withContext(mediaWorkDispatcher) { filePacket.encode() }
            ?: run {
                Log.e(TAG, "Failed to encode file packet for private send")
                messages.addPrivateMediaSystemMessage(
                    recipient.conversationID, getString(R.string.media_not_sent)
                )
                return
            }

        val transferId = withContext(mediaWorkDispatcher) {
            MeshPacketUtils.sha256Hex(payload)
        }

        val pending = PendingAutomaticPrivateMedia(
            requestId = UUID.randomUUID().toString(),
            conversationID = recipient.conversationID,
            recipientMeshPeerID = recipient.meshPeerID,
            filePacket = filePacket,
            filePath = filePath,
            messageType = messageType,
            transferId = transferId,
            allowLegacyFallback = false
        )
        if (!pendingState.reserveAutomaticPending(pending)) {
            messages.addPrivateMediaSystemMessage(
                recipient.conversationID,
                getString(R.string.media_error_busy)
            )
            returnToComposer(recipient.conversationID, filePath, messageType)
            return
        }
        evaluateAutomaticPending(pending)
    }

    /**
     * A mesh send that has not started yet moves to the internet if the contact left the mesh in
     * the meantime. While they are still there, a failed mesh send stays failed.
     */
    private suspend fun fallBackToInternet(pending: PendingAutomaticPrivateMedia): Boolean =
        !isOnMesh(pending.recipientMeshPeerID) && internetRoute.sendOverInternet(
            pending.conversationID,
            pending.filePacket,
            pending.filePath,
            pending.messageType
        )

    /**
     * Consume consent exactly once, then re-run policy and final-packet
     * admission. A capability pin appearing while the dialog was open upgrades
     * this send to encrypted rather than forcing the legacy path.
     */
    fun approveLegacyPrivateMedia(requestId: String) {
        scope.launch {
            approveLegacyPrivateMediaAsync(requestId)
        }
    }

    private suspend fun approveLegacyPrivateMediaAsync(requestId: String) {
        val pending = pendingState.consumePendingConsent(requestId) ?: return
        val automatic = PendingAutomaticPrivateMedia(
            requestId = UUID.randomUUID().toString(),
            conversationID = pending.conversationID,
            recipientMeshPeerID = pending.recipientMeshPeerID,
            filePacket = pending.filePacket,
            filePath = pending.filePath,
            messageType = pending.messageType,
            transferId = pending.transferId,
            allowLegacyFallback = true
        )
        if (!pendingState.reserveAutomaticPending(automatic)) {
            messages.addPrivateMediaSystemMessage(
                pending.conversationID,
                getString(R.string.media_error_busy)
            )
            return
        }
        evaluateAutomaticPending(automatic)
    }

    fun cancelLegacyPrivateMedia(requestId: String) {
        pendingState.consumePendingConsent(requestId)?.let {
            returnToComposer(it.conversationID, it.filePath, it.messageType)
        }
    }

    fun clearPending() = pendingState.clear()

    /** Retry the exact first-send intent after peer-state proof or watchdog resolution. */
    fun retryPendingPrivateMedia(peerID: String) {
        scope.launch { retryPendingPrivateMediaOnScope(peerID) }
    }

    private suspend fun retryPendingPrivateMediaOnScope(peerID: String) {
        val pending = pendingState.automaticPendingFor(peerID) ?: return
        evaluateAutomaticPending(pending)
    }

    private suspend fun evaluateAutomaticPending(pending: PendingAutomaticPrivateMedia) {
        if (!pendingState.startEvaluation(pending)) return

        while (true) {
            val preparation = try {
                withContext(mediaWorkDispatcher) {
                    meshService.prepareFilePrivate(
                        recipientPeerID = pending.recipientMeshPeerID,
                        file = pending.filePacket,
                        transferId = pending.transferId,
                        allowLegacyFallback = pending.allowLegacyFallback
                    )
                }
            } catch (error: Exception) {
                PrivateMediaPreparation.Rejected(
                    error.message ?: "Secure private-media preparation failed"
                )
            }
            if (pendingState.isCurrent(pending)) handlePrivatePreparation(preparation, pending)

            if (!pendingState.finishEvaluation(pending)) return
        }
    }

    private suspend fun handlePrivatePreparation(
        preparation: PrivateMediaPreparation,
        pending: PendingAutomaticPrivateMedia
    ) {
        when (preparation) {
            is PrivateMediaPreparation.Ready -> {
                pendingState.clearAutomaticPending(pending.requestId)
                commitPreparedPrivateFile(
                    preparation,
                    pending.conversationID,
                    pending.recipientMeshPeerID,
                    pending.filePath,
                    pending.messageType,
                    pending.transferId
                )
            }

            is PrivateMediaPreparation.RequiresLegacyConsent -> {
                pendingState.clearAutomaticPending(pending.requestId)
                askForLegacyConsent(pending)
            }

            PrivateMediaPreparation.NeedsHandshake -> {
                ensureAutomaticPendingTimeout(pending)
                Log.d(TAG, "Private media needs a Noise handshake; retaining first-send intent")
                try {
                    meshService.initiateNoiseHandshake(pending.recipientMeshPeerID)
                } catch (e: Exception) {
                    Log.w(TAG, "Could not initiate private-media Noise handshake: ${e.message}")
                }
            }

            PrivateMediaPreparation.AwaitingPeerState -> {
                ensureAutomaticPendingTimeout(pending)
                Log.d(TAG, "Private media is waiting for authenticated peer state; first-send intent retained")
            }

            is PrivateMediaPreparation.Rejected -> {
                pendingState.clearAutomaticPending(pending.requestId)
                handleRejection(preparation, pending)
            }
        }
    }

    /** Holds the file back until the person agrees that this one goes out unencrypted. */
    private fun askForLegacyConsent(pending: PendingAutomaticPrivateMedia) {
        if (pending.allowLegacyFallback) {
            Log.w(TAG, "Legacy consent was consumed but policy still requested consent; send aborted")
            messages.addPrivateMediaSystemMessage(
                pending.conversationID,
                getString(R.string.media_not_sent)
            )
            return
        }
        val nickname = try {
            meshService.getPeerNicknames()[pending.recipientMeshPeerID]
        } catch (_: Exception) {
            null
        } ?: getString(R.string.unknown)
        val request = LegacyPrivateMediaConsentRequest(
            requestId = UUID.randomUUID().toString(),
            recipientNickname = nickname,
            fileName = pending.filePacket.fileName,
            warning = getString(R.string.private_media_legacy_warning)
        )
        pendingState.requestConsent(
            PendingPrivateMedia(
                request,
                pending.conversationID,
                pending.recipientMeshPeerID,
                pending.filePacket,
                pending.filePath,
                pending.messageType,
                pending.transferId
            )
        )
    }

    private suspend fun handleRejection(
        rejection: PrivateMediaPreparation.Rejected,
        pending: PendingAutomaticPrivateMedia
    ) {
        if (fallBackToInternet(pending)) return
        Log.w(TAG, "Private media not sent: ${rejection.reason}")
        messages.addPrivateMediaSystemMessage(
            pending.conversationID,
            getString(
                when (rejection.cause) {
                    PrivateMediaRejection.TOO_LARGE -> R.string.media_error_too_large_nearby
                    PrivateMediaRejection.NOT_ENCRYPTABLE -> R.string.media_error_not_encrypted
                    PrivateMediaRejection.OTHER -> R.string.media_not_sent
                }
            )
        )
        returnToComposer(pending.conversationID, pending.filePath, pending.messageType)
    }

    private fun ensureAutomaticPendingTimeout(pending: PendingAutomaticPrivateMedia) {
        if (!pendingState.startWaiting(pending)) return
        scope.launch {
            delay(MediaSendingManager.PENDING_PRIVATE_MEDIA_TIMEOUT_MS)
            if (pendingState.expire(pending) && !fallBackToInternet(pending)) {
                messages.addPrivateMediaSystemMessage(
                    pending.conversationID, getString(R.string.media_not_sent)
                )
                returnToComposer(pending.conversationID, pending.filePath, pending.messageType)
            }
        }
    }

    private suspend fun commitPreparedPrivateFile(
        preparation: PrivateMediaPreparation.Ready,
        conversationID: String,
        recipientMeshPeerID: String,
        filePath: String,
        messageType: BitchatMessageType,
        transferId: String
    ) {
        if (preparation.transfer.transferId != transferId) {
            Log.e(TAG, "Prepared private-media transfer ID changed; send aborted")
            return
        }

        val recipientNickname = try {
            meshService.getPeerNicknames()[recipientMeshPeerID]
        } catch (_: Exception) {
            null
        }
        // Preparation already built and admitted the exact final packet. Map
        // progress before commit so the first asynchronous event cannot race us.
        val messageID =
            messages.addPrivateMediaEcho(
                conversationID, recipientNickname, filePath, messageType,
                // The ID the recipient knows the file by, when it has one, so its delivery
                // receipt and reactions find this copy.
                id = preparation.transfer.messageID ?: messages.newMessageID()
            ) ?: return
        transfers.track(transferId, messageID)
        if (!preparation.transfer.commit()) {
            transfers.forget(transferId, messageID)
            messageManager.updateMessageDeliveryStatus(
                messageID,
                DeliveryStatus.Failed(
                    "Prepared transfer could not be committed"
                )
            )
            Log.w(TAG, "Prepared private-media commit failed; local echo marked failed")
            messages.addPrivateMediaSystemMessage(
                conversationID,
                getString(R.string.media_not_sent)
            )
            return
        }
    }
}
