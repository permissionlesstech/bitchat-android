package com.bitchat.android.conversations

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.io.File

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
    val arrivalOrder: List<String>,
    val deletedMessageIDs: Set<String>,
    val displayNames: Map<String, String> = emptyMap(),
    val receivedAtByMessageID: Map<String, Long> = emptyMap(),
    val arrivalSequenceByMessageID: Map<String, Long> = emptyMap(),
    val storedMessageIDs: Set<String> = emptySet()
)

/**
 * Whether this is the message [expected] describes, so that new content reaches no other one that
 * uses the same ID. With [allowLiveVoiceFallback] a live recording also matches while it is partial.
 */
internal fun BitchatMessage.matchesContentReplacementTarget(
    expected: BitchatMessage,
    allowLiveVoiceFallback: Boolean = false
): Boolean =
    id == expected.id &&
        type == expected.type &&
        sender == expected.sender &&
        senderPeerID == expected.senderPeerID &&
        senderNostrPubkey == expected.senderNostrPubkey &&
        (content == expected.content ||
            (allowLiveVoiceFallback &&
                type == BitchatMessageType.Audio &&
                wireMessageID != null &&
                wireMessageID == expected.wireMessageID &&
                File(content).name.startsWith("voice_live_")))
