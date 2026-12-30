package com.bitchat.android.chat.media

import com.bitchat.android.R
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.features.media.remote.InternetMediaSender
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessageType

/** Sends private media over the internet, to a contact away from the mesh or to a group. */
internal class InternetMediaRoute(
    private val internetMedia: InternetMediaSender,
    private val messages: MediaChatMessages,
    private val retriedMessages: RetriedMediaMessages,
    private val getString: (Int) -> String
) {
    /** Returns false if the internet is no route to this contact, so the caller has to report it. */
    suspend fun sendOverInternet(
        peerID: String,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        walkieOptions: WalkieMediaSendOptions? = null
    ): Boolean {
        if (!internetMedia.canReach(peerID)) return false
        val rejectionReason = internetMedia.rejectionReason(filePacket)
        if (rejectionReason != null) {
            messages.addPrivateMediaSystemMessage(peerID, getString(R.string.remote_media_not_sent).format(rejectionReason))
            return true
        }
        val recipientNickname = runCatching { ContactDirectory.resolve(peerID).displayName }.getOrNull()
        // Sent as an ordinary private message, so this ID is the one the recipient knows it by. A
        // retry of one sent this way keeps its ID, so a recipient who did get it sees it once.
        val messageID = retriedMessages[filePath]
            ?.takeIf { it.wireMessageID == it.id }
            ?.id
            ?: messages.newMessageID()
        messages.addPrivateMediaEcho(
            peerID, recipientNickname, filePath, messageType,
            id = messageID,
            wireMessageID = messageID
        ) ?: return true
        if (walkieOptions != null) {
            internetMedia.send(peerID, recipientNickname.orEmpty(), messageID, filePacket, walkieOptions)
        } else {
            internetMedia.send(peerID, recipientNickname.orEmpty(), messageID, filePacket)
        }
        return true
    }
}
