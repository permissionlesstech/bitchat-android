package com.bitchat.android.features.video

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import java.io.File
import java.util.Date

/** The chat rows that stand for live streams and their recordings. */
internal class LiveVideoRows(private val isDirectMessageVisible: (peerID: String) -> Boolean) {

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

    fun add(key: VideoStreamKey, message: BitchatMessage) {
        if (key.isPrivate) {
            AppStateStore.addPrivateMessage(key.peerID, message, isDirectMessageVisible(key.peerID))
        } else {
            AppStateStore.addPublicMessage(message)
        }
    }

    fun update(key: VideoStreamKey, message: BitchatMessage) {
        if (key.isPrivate) {
            AppStateStore.upsertPrivateMessage(key.peerID, message, isDirectMessageVisible(key.peerID))
        } else {
            AppStateStore.upsertPublicMessage(message)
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
}
