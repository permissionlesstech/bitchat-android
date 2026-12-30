package com.bitchat.android.chat.media

import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.mesh.MeshPacketUtils
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import java.io.File
import java.util.Date
import java.util.UUID
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Sends media over the mesh to `#mesh` or a channel, for everyone who is near. */
internal class PublicMediaSender(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val messages: MediaChatMessages,
    private val transfers: MediaTransferTracker,
    private val getString: (Int) -> String,
    private val mediaWorkDispatcher: CoroutineDispatcher,
    private val getMeshService: () -> MeshService
) {
    private companion object {
        const val TAG = "PublicMediaSender"
    }

    private val meshService: MeshService
        get() = getMeshService()

    /**
     * Send a file publicly (broadcast or channel)
     */
    suspend fun sendPublicFile(
        channelOrNull: String?,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        replacedMessageID: String?
    ) {
        if (!channelOrNull.isNullOrBlank()) {
            if (channelOrNull !in state.getJoinedChannelsValue()) {
                // Left while the file was being prepared, so it is for nobody any more.
                if (replacedMessageID == null) withContext(mediaWorkDispatcher) { File(filePath).delete() }
                return
            }
            if (channelManager.refuseSendIfPasswordProtected(channelOrNull, replacedMessageID)) return
        }

        val payload = withContext(mediaWorkDispatcher) { filePacket.encode() }
            ?: run {
                Log.e(TAG, "Failed to encode file packet for broadcast send")
                messages.addNotice(null, channelOrNull, getString(R.string.media_not_sent), replacedMessageID)
                return
            }

        val transferId = withContext(mediaWorkDispatcher) {
            MeshPacketUtils.sha256Hex(payload)
        }

        val message = BitchatMessage(
            id = UUID.randomUUID().toString().uppercase(), // Generate unique ID for each message
            sender = state.getNicknameValue() ?: meshService.myPeerID,
            content = filePath,
            type = messageType,
            timestamp = Date(),
            isRelay = false,
            senderPeerID = meshService.myPeerID,
            channel = channelOrNull,
            // Under way from the start, so its card first appears the way it looks while sending.
            deliveryStatus = DeliveryStatus.PartiallyDelivered(0, 100),
            author = MessageAuthor.Me
        )

        if (!channelOrNull.isNullOrBlank()) {
            if (replacedMessageID != null) {
                if (!AppStateStore.replaceFailedChannelMessage(channelOrNull, replacedMessageID, message)) return
                state.setChannelMessages(AppStateStore.channelMessages.value)
            } else {
                channelManager.addChannelMessage(channelOrNull, message, meshService.myPeerID)
            }
        } else {
            messageManager.addMessage(message)
            // Only now, as a file goes with the last message that uses it.
            replacedMessageID?.let(messageManager::removeMessageById)
        }

        transfers.track(transferId, message.id)

        withContext(mediaWorkDispatcher) {
            meshService.sendFileBroadcast(filePacket)
        }
    }
}
