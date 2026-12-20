package com.bitchat.android.services

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.OwnMessages
import com.bitchat.android.model.ReactionHistory

/** Whether an arriving private message deserves a notification, on the phone and the watch. */
object ReactionNotificationPolicy {
    /** Taking a reaction back is not news; everything else is. [appStateStore] holds the conversation. */
    fun shouldNotify(message: BitchatMessage, myPeerID: String, appStateStore: AppStateStore): Boolean {
        if (!MessageReactionCodec.isReaction(message)) return true
        val senderPeerID = message.senderPeerID ?: return true
        val conversation = appStateStore.privateThread(appStateStore.privateMessages.value, senderPeerID)
        val isOwn = OwnMessages.matcher(myPeerID, appStateStore.nickname.value)
        return !ReactionHistory.isRemoval(message, conversation, isOwn)
    }
}
