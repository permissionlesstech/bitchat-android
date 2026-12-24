package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.OwnMessages
import com.bitchat.android.service.notifications.ChannelAttention
import com.bitchat.android.service.notifications.ChannelNotificationMatcher

/** How much a public chat gives the user to come back for. */
internal enum class PublicChatInterest {
    NONE,

    /** Other people are talking. */
    ACTIVE,

    /** Someone mentioned the user or replied to them: exactly what would notify them. */
    ADDRESSED
}

private const val ACTIVE_FROM_MESSAGES = 3
private const val RECENT_MESSAGES = 100

internal fun publicChatInterest(
    messages: List<BitchatMessage>,
    myPeerID: String,
    nickname: String
): PublicChatInterest {
    // No nickname here: in a public chat anyone can take it.
    val isOwn = OwnMessages.matcher(myPeerID, nickname = null)
    val fromOthers = messages.takeLast(RECENT_MESSAGES).filter { it.isFromSomeoneElse(isOwn) }
    return when {
        fromOthers.any {
            ChannelNotificationMatcher.classify(it.content, nickname) != ChannelAttention.NONE
        } -> PublicChatInterest.ADDRESSED
        fromOthers.size >= ACTIVE_FROM_MESSAGES -> PublicChatInterest.ACTIVE
        else -> PublicChatInterest.NONE
    }
}

/** A message a person wrote, rather than a system line, a reaction or one of our own. */
internal fun BitchatMessage.isFromSomeoneElse(isOwn: (BitchatMessage) -> Boolean): Boolean =
    sender != MessageReactionCodec.SYSTEM_SENDER && !isOwn(this) && !MessageReactionCodec.isReaction(this)
