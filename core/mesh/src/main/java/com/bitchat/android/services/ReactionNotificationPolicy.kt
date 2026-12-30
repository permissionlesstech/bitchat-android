package com.bitchat.android.services

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.ChessControlCodec
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.ReactionHistory

/** Whether an arriving private message deserves a notification, on the phone and the watch. */
object ReactionNotificationPolicy {
    /** Taking a reaction back is not news; everything else is. */
    fun shouldNotify(message: BitchatMessage, myPeerID: String): Boolean {
        if (ChessControlCodec.isSilentChessPacket(message)) return false
        if (!MessageReactionCodec.isReaction(message)) return true
        val conversationID = message.senderPeerID
            ?.let(ContactDirectory::canonicalConversationId)
            ?: return true
        val conversation = AppStateStore.privateMessages.value[conversationID].orEmpty()
        return !ReactionHistory.isRemoval(message, conversation, isOwn = { it.isFromSelf(myPeerID) })
    }
}
