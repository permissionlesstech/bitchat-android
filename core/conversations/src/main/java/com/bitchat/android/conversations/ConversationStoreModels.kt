package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType

/** Messages whose content is the path of a file. */
internal val MEDIA_MESSAGE_TYPES = setOf(
    BitchatMessageType.Audio,
    BitchatMessageType.Image,
    BitchatMessageType.File,
    BitchatMessageType.Video
)

/** What the overview of a chat lists as shared. Voice notes are speech, not something to look up. */
internal val SHARED_MEDIA_TYPES =
    setOf(BitchatMessageType.Image, BitchatMessageType.Video, BitchatMessageType.File)

sealed interface ConversationStoreState {
    data object Loading : ConversationStoreState
    data object Ready : ConversationStoreState
    data class Error(val message: String) : ConversationStoreState
}

internal data class ConversationReadResult(
    val success: Boolean,
    val affectedMessageID: String? = null
)

internal data class ConversationUpsertResult(
    val inserted: Boolean,
    val orphanedMediaPaths: Set<String>
)

internal data class ConversationContentReplacement(
    val replaced: Boolean,
    val orphanedMediaPaths: Set<String>
)

data class PersistedConversationSnapshot(
    val chats: Map<String, List<BitchatMessage>>,
    val readMessageIDs: Set<String>,
    val arrivalOrder: List<String>,
    val deletedMessageIDs: Set<String>,
    val displayNames: Map<String, String> = emptyMap(),
    val unreadCounts: Map<String, Int> = emptyMap(),
    val receivedAtByMessageID: Map<String, Long> = emptyMap(),
    val arrivalSequenceByMessageID: Map<String, Long> = emptyMap()
)
