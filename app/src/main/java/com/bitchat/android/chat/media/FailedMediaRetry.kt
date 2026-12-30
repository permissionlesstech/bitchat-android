package com.bitchat.android.chat.media

import com.bitchat.android.R
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.WalkiePttPayload
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Sends media again that did not reach its chat. */
internal class FailedMediaRetry(
    private val scope: CoroutineScope,
    private val retriedMessages: RetriedMediaMessages,
    private val meshMedia: PrivateMeshMediaSender,
    private val fileSender: MediaFileSender,
    private val messages: MediaChatMessages,
    private val getString: (Int) -> String,
    private val mediaWorkDispatcher: CoroutineDispatcher
) {
    /**
     * Sends a failed private photo, voice note or file again, unless it arrived after all or is
     * already being sent. Over the internet it keeps its place and ID, so a recipient who did get
     * it does not see it twice. Over the mesh it goes out as a new message that replaces the
     * failed one, because there the ID belongs to the transfer.
     */
    fun retryFailed(message: BitchatMessage, conversationPeerID: String) {
        val filePath = message.content.trim()
        if (meshMedia.isWaitingToBeSent(filePath)) return
        if (!retriedMessages.start(filePath, message)) return
        scope.launch {
            try {
                if (!AppStateStore.isFailedPrivateMessage(message.id)) return@launch
                val exists = withContext(mediaWorkDispatcher) { File(filePath).isFile }
                if (!exists) {
                    messages.addPrivateMediaSystemMessage(
                        conversationPeerID, getString(R.string.media_retry_file_gone)
                    )
                    return@launch
                }
                val retryWalkieOptions = if (
                    GroupIds.isGroup(conversationPeerID) && message.type == BitchatMessageType.Audio
                ) {
                    val burstIDHex = LiveVoiceManager.burstIDFromVoiceFileName(File(filePath).name)
                    WalkieMediaSendOptions(
                        // Explicitly clear FLAG_AUTOPLAY_PTT on retry so stale retried walkie clips
                        // never fall back to filename heuristics and autoplay hours later.
                        walkiePtt = burstIDHex?.let {
                            WalkiePttPayload.fromBurstIdHex(it, flags = WalkiePttPayload.FLAG_IS_FINAL)
                        },
                        streamedLiveOverMesh = false
                    )
                } else {
                    null
                }
                fileSender.readAndSend(
                    conversationPeerID, null, filePath,
                    OutgoingMediaNames.nameAndTypeFor(message.type),
                    walkieOptions = retryWalkieOptions
                )
            } finally {
                val isWaiting = meshMedia.isWaitingToBeSent(filePath)
                retriedMessages.finish(filePath, isWaiting)
            }
        }
    }

    /**
     * Sends a failed photo, voice note or file from `#mesh` or a channel again, as a new message
     * in place of the failed one.
     */
    fun retryFailedPublic(message: BitchatMessage) {
        val filePath = message.content.trim()
        if (!retriedMessages.startPublic(filePath)) return
        scope.launch {
            try {
                if (!isFailedPublicMessage(message.id)) return@launch
                val exists = withContext(mediaWorkDispatcher) { File(filePath).isFile }
                if (!exists) {
                    messages.addNotice(
                        null, message.channel, getString(R.string.media_retry_file_gone), message.id
                    )
                    return@launch
                }
                fileSender.readAndSend(
                    null, message.channel, filePath, OutgoingMediaNames.nameAndTypeFor(message.type),
                    replacedMessageID = message.id
                )
            } finally {
                retriedMessages.finishPublic(filePath)
            }
        }
    }

    private fun isFailedPublicMessage(messageID: String): Boolean =
        messages.publicMessage(messageID)?.deliveryStatus is DeliveryStatus.Failed
}
