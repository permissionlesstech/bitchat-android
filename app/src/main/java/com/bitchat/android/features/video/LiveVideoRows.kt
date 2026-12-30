package com.bitchat.android.features.video

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.io.File
import java.util.Date

/** The chat rows that stand for live streams and their recordings. */
internal class LiveVideoRows {

    fun message(key: VideoStreamKey, id: String, nickname: String, file: File, timestamp: Date): BitchatMessage =
        BitchatMessage(
            id = id,
            sender = nickname,
            content = file.absolutePath,
            type = BitchatMessageType.Video,
            timestamp = timestamp,
            isPrivate = key.isPrivate,
            recipientNickname = AppStateStore.nickname.value.takeIf { key.isPrivate },
            senderPeerID = key.peerID
        )

    /** Whether the user does not want this stream in the public chat. */
    fun refuses(key: VideoStreamKey): Boolean = !key.isPrivate &&
        AppStateStore.refusesPublicStream(key.peerID, BitchatMessageType.Video, key.streamID)

    /** Shows a stream that runs from now on. */
    fun add(key: VideoStreamKey, message: BitchatMessage) {
        if (key.isPrivate) {
            AppStateStore.addPrivateMessage(key.peerID, message, isRead(key.peerID))
        } else {
            AppStateStore.addPublicMessage(message, isLive = true)
        }
    }

    /** Turns the row of a stream that was closed back into a running one. */
    fun reopen(key: VideoStreamKey, message: BitchatMessage) {
        if (key.isPrivate) {
            AppStateStore.upsertPrivateMessage(key.peerID, message, isRead(key.peerID))
        } else {
            AppStateStore.upsertPublicMessage(message, isLive = true)
        }
    }

    /** Points the row at the recording made here, which is deleted if the row is gone. */
    fun showRecording(key: VideoStreamKey, message: BitchatMessage) {
        if (key.isPrivate) {
            AppStateStore.upsertPrivateMessage(key.peerID, message, isRead(key.peerID))
        } else {
            val isShown = AppStateStore.upsertPublicMessage(message)
            if (!isShown) File(message.content).delete()
        }
    }

    /**
     * Puts the recording the sender finished, which arrived as [arrivedID], into the row of their
     * stream. It is deleted if the row is gone.
     */
    fun replaceWithFinal(key: VideoStreamKey, message: BitchatMessage, arrivedID: String) {
        if (key.isPrivate) {
            AppStateStore.upsertPrivateMessage(key.peerID, message, isRead(key.peerID))
        } else {
            val isShown = AppStateStore.absorbPublicRecording(message.id, message.copy(id = arrivedID))
            if (!isShown) File(message.content).delete()
        }
    }

    fun remove(key: VideoStreamKey, messageID: String) {
        if (messageID.isEmpty()) return
        if (key.isPrivate) {
            AppStateStore.removePrivateMessage(messageID)
        } else {
            AppStateStore.removePublicMessage(messageID)
        }
    }

    /** Video may keep playing on Info/Shared Media, while read state follows the visible chat. */
    private fun isRead(peerID: String): Boolean = AppStateStore.isViewingPrivateConversation(peerID)
}
