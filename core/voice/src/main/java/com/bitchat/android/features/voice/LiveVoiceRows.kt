package com.bitchat.android.features.voice

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.PrivateMediaMessageIdentity
import com.bitchat.android.model.mediaFileName
import java.io.File
import java.util.Date
import java.util.UUID

/**
 * The chat rows that stand for live bursts. Called with the lock of [LiveVoiceManager] held, which
 * is always taken before that of [AppStateStore].
 */
internal class LiveVoiceRows(private val audibility: VoiceAudibility) {

    /** Whether the user does not want this burst in the public chat. */
    fun refuses(key: VoiceBurstKey): Boolean = key.scope == LiveVoiceScope.PUBLIC_MESH &&
        AppStateStore.refusesPublicStream(key.peerID, BitchatMessageType.Audio, key.burstID)

    /** Adds the row of a burst that starts now, or turns the row of its [note] into one. */
    fun add(
        key: VoiceBurstKey,
        nickname: String,
        recipientNickname: String,
        timestampMs: Long,
        file: File,
        note: BitchatMessage?
    ): BitchatMessage {
        val conversationID = key.privateConversationID
        val message = note?.copy(content = file.absolutePath) ?: BitchatMessage(
            id = UUID.randomUUID().toString().uppercase(),
            sender = nickname,
            content = file.absolutePath,
            type = BitchatMessageType.Audio,
            timestamp = Date(timestampMs),
            isPrivate = conversationID != null,
            recipientNickname = recipientNickname.takeIf { conversationID != null },
            senderPeerID = key.peerID
        )
        if (conversationID != null) {
            val isRead = audibility.shouldMarkPrivateRead(key.scope, conversationID)
            if (note != null) AppStateStore.upsertPrivateMessage(conversationID, message, isRead)
            else AppStateStore.addPrivateMessage(conversationID, message, isRead)
        } else {
            AppStateStore.addPublicMessage(message, isLive = true)
        }
        return message
    }

    fun remove(assembly: VoiceBurstAssembly) {
        if (assembly.key.privateConversationID != null) {
            AppStateStore.removePrivateMessage(assembly.message.id)
        } else {
            AppStateStore.removePublicMessage(assembly.message.id)
        }
    }

    /** Points the row at the finished recording, which is deleted if the row is gone. */
    fun showRecording(assembly: VoiceBurstAssembly) {
        val finalizedMessage = assembly.message.copy(content = assembly.file.absolutePath)
        val conversationID = assembly.key.privateConversationID
        if (conversationID != null) {
            AppStateStore.upsertPrivateMessage(
                conversationID,
                finalizedMessage,
                audibility.shouldMarkPrivateRead(assembly.key.scope, conversationID)
            )
        } else {
            val isShown = AppStateStore.upsertPublicMessage(finalizedMessage)
            if (!isShown) assembly.file.delete()
        }
    }

    /** Whether the row still plays the recording this assembly is writing. */
    fun showsRecording(assembly: VoiceBurstAssembly): Boolean =
        groupRows(requireNotNull(assembly.key.groupConversationID))
            .any { it.id == assembly.message.id && it.content == assembly.message.content }

    /** Turns the row back into the note that can be fetched whole, unless that already happened. */
    fun showNote(assembly: VoiceBurstAssembly, note: BitchatMessage): BitchatMessage? {
        if (!showsRecording(assembly)) return null
        val conversationID = requireNotNull(assembly.key.groupConversationID)
        val restored = note.copy(timestamp = assembly.message.timestamp)
        AppStateStore.upsertPrivateMessage(
            conversationID,
            restored,
            audibility.shouldMarkPrivateRead(assembly.key.scope, conversationID)
        )
        return restored
    }

    /** Puts the finalized [note] of a direct or `#mesh` burst in the place of its live row. */
    fun replaceWithNote(finished: FinishedVoiceBurst, note: BitchatMessage) {
        val peerID = finished.key.peerID
        val isPrivate = finished.key.scope == LiveVoiceScope.DIRECT_MESSAGE
        // A private note that both ends know by the same ID takes that ID, as on iOS, so
        // reactions and receipts can find it. The live bubble it replaces goes.
        val sharedID = note.id.takeIf { isPrivate && PrivateMediaMessageIdentity.isStableID(it) }
        val replacement = note.copy(
            id = sharedID ?: finished.messageID,
            timestamp = finished.timestamp,
            sender = finished.nickname,
            senderPeerID = peerID,
            isPrivate = isPrivate
        )
        if (isPrivate) {
            AppStateStore.replacePrivateMessage(
                peerID = peerID,
                oldID = finished.messageID,
                replacement = replacement,
                forceRead = audibility.shouldMarkPrivateRead(LiveVoiceScope.DIRECT_MESSAGE, peerID)
            )
        } else {
            val isShown = AppStateStore.absorbPublicRecording(
                finished.messageID, replacement.copy(id = note.id)
            )
            if (!isShown) File(note.content).delete()
        }
    }

    fun replaceInGroup(conversationID: String, liveID: String, row: BitchatMessage) =
        AppStateStore.replacePrivateMessage(
            peerID = conversationID,
            oldID = liveID,
            replacement = row,
            forceRead = audibility.shouldMarkPrivateRead(LiveVoiceScope.GROUP, conversationID)
        )

    fun groupNoteBurstID(message: BitchatMessage): String? {
        if (message.type != BitchatMessageType.Audio) return null
        return VoiceBurstFileName.burstID(message.mediaFileName)
    }

    /** The finalized note of this group burst, if it got here before any of the stream did. */
    fun groupNote(key: VoiceBurstKey): BitchatMessage? {
        val conversationID = key.groupConversationID ?: return null
        return groupRows(conversationID).lastOrNull {
            it.wireMessageID != null && it.senderPeerID == key.peerID &&
                groupNoteBurstID(it) == key.burstID
        }
    }

    private fun groupRows(conversationID: String): List<BitchatMessage> =
        AppStateStore.privateMessages.value[conversationID].orEmpty()
}
