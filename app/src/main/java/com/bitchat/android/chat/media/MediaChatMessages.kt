package com.bitchat.android.chat.media

import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.notice
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import java.util.Date
import java.util.UUID

/** The messages that sending media adds to a chat: the sender's own copy, and what went wrong. */
internal class MediaChatMessages(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val retriedMessages: RetriedMediaMessages,
    private val getString: (Int) -> String,
    private val getMeshService: () -> MeshService
) {
    private companion object {
        const val TAG = "MediaChatMessages"
    }

    private val meshService: MeshService
        get() = getMeshService()

    /**
     * Says [text] in the conversation something could not be sent to. In a channel only while
     * [requiredMessageID], if given, is still there.
     */
    fun addNotice(
        toPeerIDOrNull: String?, channelOrNull: String?, text: String, requiredMessageID: String? = null
    ) {
        val notice = BitchatMessage.appNotice(text)
        when {
            toPeerIDOrNull != null -> messageManager.addPrivateMessageNoUnread(toPeerIDOrNull, notice)
            channelOrNull != null -> messageManager.addChannelMessage(channelOrNull, notice, requiredMessageID)
            else -> messageManager.addSystemMessage(text)
        }
    }

    fun addPrivateMediaSystemMessage(peerID: String, text: String) {
        messageManager.addPrivateMessageNoUnread(
            peerID,
            BitchatMessage.appNotice(
                content = text,
                isPrivate = true,
                senderPeerID = peerID
            )
        )
    }

    /**
     * Shows the sender's own recording of a live stream that is too large to resend reliably;
     * viewers keep the copy they reconstructed from the live packets.
     */
    fun addLocalVideoMessage(toPeerIDOrNull: String?, channelOrNull: String?, filePath: String) {
        val message = BitchatMessage(
            id = UUID.randomUUID().toString().uppercase(),
            sender = state.getNicknameValue() ?: meshService.myPeerID,
            content = filePath,
            type = BitchatMessageType.Video,
            timestamp = Date(),
            isRelay = false,
            isPrivate = toPeerIDOrNull != null,
            recipientNickname = toPeerIDOrNull?.let { peer ->
                runCatching { meshService.getPeerNicknames()[peer] }.getOrNull()
            },
            senderPeerID = meshService.myPeerID,
            channel = channelOrNull,
            author = MessageAuthor.Me
        )
        when {
            toPeerIDOrNull != null -> messageManager.addPrivateMessageNoUnread(toPeerIDOrNull, message)
            !channelOrNull.isNullOrBlank() -> channelManager.addChannelMessage(channelOrNull, message, meshService.myPeerID)
            else -> messageManager.addMessage(message)
        }
    }

    fun newMessageID(): String = UUID.randomUUID().toString().uppercase()

    /**
     * Adds the sender's own copy with progress at zero. Returns its ID, or null if it is not to be
     * sent: after reporting why, or because the failed message a retry replaces arrived after all
     * or was deleted in the meantime.
     */
    suspend fun addPrivateMediaEcho(
        conversationID: String,
        recipientNickname: String?,
        filePath: String,
        messageType: BitchatMessageType,
        id: String,
        wireMessageID: String? = null
    ): String? {
        val retried = retriedMessages.take(filePath)
        // Taken only now: a send can wait for the contact, and the failed message may have
        // arrived, been deleted or been retried by another tap meanwhile.
        if (retried != null && !messageManager.claimFailedPrivateMessage(retried.id)) return null
        if (retried?.id == id) {
            // The same ID, as a voice note's mesh send has, so it is sent again in its place.
            messageManager.updateMessageDeliveryStatus(id, DeliveryStatus.PartiallyDelivered(0, 100))
            return id
        }
        val message = BitchatMessage(
            id = id,
            sender = state.getNicknameValue(),
            content = filePath,
            type = messageType,
            timestamp = Date(),
            isRelay = false,
            isPrivate = true,
            recipientNickname = recipientNickname,
            senderPeerID = meshService.myPeerID,
            // Under way from the start, so its card first appears the way it looks while sending.
            deliveryStatus = DeliveryStatus.PartiallyDelivered(0, 100),
            wireMessageID = wireMessageID,
            author = MessageAuthor.Me
        )
        if (!messageManager.addPrivateMessageDurably(conversationID, message, forceRead = true)) {
            retried?.let {
                messageManager.updateMessageDeliveryStatus(it.id, DeliveryStatus.Failed("Not sent"))
            }
            Log.e(TAG, "Private-media message could not be persisted; send aborted")
            addPrivateMediaSystemMessage(
                conversationID,
                getString(R.string.media_not_sent)
            )
            return null
        }
        retried?.let { messageManager.removeMessageById(it.id) }
        return message.id
    }

    fun publicMessage(messageID: String): BitchatMessage? =
        (state.getChannelMessagesValue().values + listOf(state.getMessagesValue()))
            .firstNotNullOfOrNull { messages -> messages.find { it.id == messageID } }

    fun findMessagePathById(messageId: String): String? {
        // Search main timeline
        state.getMessagesValue().firstOrNull { it.id == messageId }?.content?.let { return it }
        // Search private chats
        state.getPrivateChatsValue().values.forEach { list ->
            list.firstOrNull { it.id == messageId }?.content?.let { return it }
        }
        // Search channel messages
        state.getChannelMessagesValue().values.forEach { list ->
            list.firstOrNull { it.id == messageId }?.content?.let { return it }
        }
        return null
    }
}
