package com.bitchat.android.services

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.OwnMessages
import com.bitchat.android.model.ReactionHistory

/** Whether an arriving private message deserves a notification, on the phone and the watch. */
object ReactionNotificationPolicy {
    /** Taking a reaction back is not news; everything else is. */
    fun shouldNotify(message: BitchatMessage, myPeerID: String): Boolean {
        if (!MessageReactionCodec.isReaction(message)) return true
        val conversationID = message.senderPeerID
            ?.let(ContactDirectory::canonicalConversationId)
            ?: return true
        val conversation = AppStateStore.privateMessages.value[conversationID].orEmpty()
        val isOwn = OwnMessages.matcher(myPeerID, AppStateStore.nickname.value)
        return !ReactionHistory.isRemoval(message, conversation, isOwn)
    }
}
