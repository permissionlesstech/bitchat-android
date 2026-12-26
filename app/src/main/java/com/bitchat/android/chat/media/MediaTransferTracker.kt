package com.bitchat.android.chat.media

import com.bitchat.android.chat.MessageManager
import com.bitchat.android.features.media.remote.InternetMediaSender
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.TransferProgressEvent
import com.bitchat.android.model.DeliveryStatus
import java.io.File
import java.util.Date

/** Knows which message each mesh transfer belongs to, shows its progress there, and cancels it. */
internal class MediaTransferTracker(
    private val messageManager: MessageManager,
    private val messages: MediaChatMessages,
    private val internetMedia: InternetMediaSender,
    private val getMeshService: () -> MeshService
) {
    private val meshService: MeshService
        get() = getMeshService()

    // Track in-flight transfer progress: transferId -> messageId and reverse
    private val transferMessageMap = mutableMapOf<String, String>()
    private val messageTransferMap = mutableMapOf<String, String>()

    fun track(transferId: String, messageID: String) {
        synchronized(transferMessageMap) {
            transferMessageMap[transferId] = messageID
            messageTransferMap[messageID] = transferId
        }
    }

    fun forget(transferId: String, messageID: String) {
        synchronized(transferMessageMap) {
            transferMessageMap.remove(transferId)
            messageTransferMap.remove(messageID)
        }
    }

    /**
     * Cancel a media transfer by message ID
     */
    fun cancelMediaSend(messageId: String) {
        val transferId = synchronized(transferMessageMap) { messageTransferMap[messageId] }
        val cancelled = if (transferId != null) {
            meshService.cancelFileTransfer(transferId)
        } else {
            internetMedia.cancel(messageId)
        }
        if (!cancelled) return

        // Try to remove cached local file for this message (if any)
        runCatching { messages.findMessagePathById(messageId)?.let { File(it).delete() } }

        // Remove the message from chat upon explicit cancel
        messageManager.removeMessageById(messageId)
        if (transferId != null) {
            forget(transferId, messageId)
        }
    }

    /**
     * Handle transfer progress events
     */
    fun handleTransferProgressEvent(evt: TransferProgressEvent) {
        val msgId = synchronized(transferMessageMap) { transferMessageMap[evt.transferId] }
        if (msgId != null) {
            if (evt.failed) {
                messageManager.updateMessageDeliveryStatus(
                    msgId,
                    DeliveryStatus.Failed("transfer could not be sent")
                )
                synchronized(transferMessageMap) {
                    val msgIdRemoved = transferMessageMap.remove(evt.transferId)
                    if (msgIdRemoved != null) messageTransferMap.remove(msgIdRemoved)
                }
            } else if (evt.completed) {
                messageManager.updateMessageDeliveryStatus(
                    msgId,
                    DeliveryStatus.Delivered(to = "mesh", at = Date())
                )
                synchronized(transferMessageMap) {
                    val msgIdRemoved = transferMessageMap.remove(evt.transferId)
                    if (msgIdRemoved != null) messageTransferMap.remove(msgIdRemoved)
                }
            } else if (evt.unsent) {
                // The mesh keeps what is public for whoever comes near, as it does with text. The
                // transfer stays known, as another transport may still be sending it.
                if (messages.publicMessage(msgId) != null) {
                    messageManager.updateMessageDeliveryStatus(
                        msgId, DeliveryStatus.Sent
                    )
                }
            } else {
                messageManager.updateMessageDeliveryStatus(
                    msgId,
                    DeliveryStatus.PartiallyDelivered(evt.sent, evt.total)
                )
            }
        }
    }
}
