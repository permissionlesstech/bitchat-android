package com.bitchat.watch.ui

import com.bitchat.android.mesh.MeshMessaging
import com.bitchat.android.mesh.MeshPeers
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.services.AppStateStore
import java.io.File
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun <M> sendPublicMessage(
    appStateStore: AppStateStore,
    mesh: M,
    nickname: String,
    content: String
) where M : MeshMessaging, M : MeshPeers {
    // Every device derives the message's ID from its timestamp, so both must carry the same one.
    val timestamp = Date()
    mesh.sendMessage(content, emptyList(), null, timestamp.time)
    appStateStore.addPublicMessage(
        BitchatMessage(
            sender = nickname,
            content = content,
            timestamp = timestamp,
            senderPeerID = mesh.myPeerID,
            deliveryStatus = DeliveryStatus.Sent
        )
    )
}

/**
 * DM send with honest delivery state. MeshCore drops pre-handshake content (it only kicks
 * off the Noise handshake), so when no session exists we must not echo "Sent": the echo
 * stays "Sending" while a retry loop waits for the session and completes the send.
 *
 * The retry loop runs in [scope], which callers pass as the mesh service's scope because the
 * caller's screen usually closes right after sending; it ends with the 15 s deadline or when
 * [isRunning] turns false.
 */
internal fun <M> sendPrivateMessage(
    appStateStore: AppStateStore,
    mesh: M,
    nickname: String,
    peerID: String,
    recipientNickname: String,
    content: String,
    scope: CoroutineScope,
    isRunning: () -> Boolean = { true },
    nowMs: () -> Long = System::currentTimeMillis
) where M : MeshMessaging, M : MeshPeers {
    val established = mesh.hasEstablishedSession(peerID)
    val messageID = java.util.UUID.randomUUID().toString()
    if (established) {
        mesh.sendPrivateMessage(content, peerID, recipientNickname, messageID)
    } else {
        mesh.initiateNoiseHandshake(peerID)
    }
    // Store the echo before the retry loop starts: the loop can finish on another thread at
    // once, and a status update for a message that is not stored yet is lost.
    appStateStore.addPrivateMessage(
        peerID,
        BitchatMessage(
            id = messageID,
            sender = nickname,
            content = content,
            timestamp = Date(),
            isPrivate = true,
            recipientNickname = recipientNickname,
            senderPeerID = mesh.myPeerID,
            deliveryStatus = if (established) DeliveryStatus.Sent else DeliveryStatus.Sending
        )
    )
    if (established) return
    scope.launch {
        val deadline = nowMs() + 15_000
        while (isRunning() && nowMs() < deadline) {
            if (mesh.hasEstablishedSession(peerID)) {
                mesh.sendPrivateMessage(content, peerID, recipientNickname, messageID)
                appStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Sent)
                return@launch
            }
            delay(400)
        }
        // Session never came up: the echo honestly stays "Sending" (AppStateStore
        // refuses status downgrades, so it cannot be marked Failed from here).
    }
}

/**
 * Send a recorded voice note. Global chat: broadcast file packet. DM thread: Noise-encrypted
 * private file transfer ([sendFilePrivateEncrypted], which only the watch has). The local echo
 * (content = local path, type = Audio) shows at once.
 *
 * A DM echo stays "Sending" until the transfer goes out. It then takes the ID the recipient
 * knows the note by, so receipts and reactions find it, or turns "Failed" if it never does.
 */
internal fun <M> sendVoiceNote(
    appStateStore: AppStateStore,
    mesh: M,
    nickname: String,
    peerID: String?,
    path: String,
    sendFilePrivateEncrypted: (
        recipientPeerID: String,
        file: BitchatFilePacket,
        onSent: (messageID: String?) -> Unit,
        onFailed: () -> Unit
    ) -> Unit
) where M : MeshMessaging, M : MeshPeers {
    val file = File(path)
    if (!file.isFile) return
    val packet = BitchatFilePacket(
        fileName = LiveVoiceManager.outgoingVoiceNoteName(file.name),
        fileSize = file.length(),
        mimeType = "audio/mp4",
        content = file.readBytes()
    )
    val echo = BitchatMessage(
        id = java.util.UUID.randomUUID().toString().uppercase(),
        sender = nickname,
        content = path,
        type = BitchatMessageType.Audio,
        timestamp = Date(),
        isPrivate = peerID != null,
        senderPeerID = mesh.myPeerID,
        deliveryStatus = if (peerID == null) DeliveryStatus.Sent else DeliveryStatus.Sending
    )
    if (peerID == null) {
        mesh.sendFileBroadcast(packet)
        appStateStore.addPublicMessage(echo)
        return
    }
    // Stored before the send starts: the outcome can arrive on another thread at once.
    appStateStore.addPrivateMessage(peerID, echo)
    sendFilePrivateEncrypted(
        peerID,
        packet,
        { messageID ->
            appStateStore.replacePrivateMessage(
                peerID = peerID,
                oldID = echo.id,
                replacement = echo.copy(
                    id = messageID ?: echo.id,
                    deliveryStatus = DeliveryStatus.Sent
                )
            )
        },
        {
            appStateStore.updatePrivateMessageStatus(
                echo.id,
                DeliveryStatus.Failed("transfer could not be sent")
            )
        }
    )
}
