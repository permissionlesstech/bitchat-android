package com.bitchat.watch.ui.chat

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.watch.groups.WearGroupRuntime
import com.bitchat.watch.mesh.WearMeshService
import java.io.File
import java.util.Date
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal fun sendPublicMessage(mesh: WearMeshService, content: String) {
    // Every device derives the message's ID from its timestamp, so both must carry the same one.
    val timestamp = Date()
    mesh.sendMessage(content, timestampMs = timestamp.time)
    AppStateStore.addPublicMessage(
        BitchatMessage(
            sender = mesh.nickname,
            content = content,
            timestamp = timestamp,
            senderPeerID = mesh.myPeerID,
            deliveryStatus = DeliveryStatus.Sent,
            author = MessageAuthor.Me
        )
    )
}

/**
 * DM send with honest delivery state. MeshCore drops pre-handshake content (it only kicks
 * off the Noise handshake), so when no session exists we must not echo "Sent": the echo
 * stays "Sending" while a retry loop waits for the session and completes the send.
 *
 * The retry loop runs in the mesh service's scope because the caller's screen usually closes
 * right after sending; it ends with the 15 s deadline or when the mesh stops.
 */
internal fun sendPrivateMessage(
    mesh: WearMeshService,
    peerID: String,
    recipientNickname: String,
    content: String,
    nowMs: () -> Long = System::currentTimeMillis
) {
    val established = mesh.hasEstablishedSession(peerID)
    val messageID = java.util.UUID.randomUUID().toString()
    if (established) {
        mesh.sendPrivateMessageWithId(content, peerID, recipientNickname, messageID)
    } else {
        mesh.initiateNoiseHandshake(peerID)
    }
    // Store the echo before the retry loop starts: the loop can finish on another thread at
    // once, and a status update for a message that is not stored yet is lost.
    AppStateStore.addPrivateMessage(
        peerID,
        BitchatMessage(
            id = messageID,
            sender = mesh.nickname,
            content = content,
            timestamp = Date(),
            isPrivate = true,
            recipientNickname = recipientNickname,
            senderPeerID = mesh.myPeerID,
            deliveryStatus = if (established) DeliveryStatus.Sent else DeliveryStatus.Sending,
            author = MessageAuthor.Me
        )
    )
    if (established) return
    mesh.serviceScope.launch {
        val deadline = nowMs() + 15_000
        while (mesh.isRunning() && nowMs() < deadline) {
            if (mesh.hasEstablishedSession(peerID)) {
                mesh.sendPrivateMessageWithId(content, peerID, recipientNickname, messageID)
                AppStateStore.updatePrivateMessageStatus(messageID, DeliveryStatus.Sent)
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
 * private file transfer. The local echo (content = local path, type = Audio) shows at once.
 *
 * A DM echo stays "Sending" until the transfer goes out. It then takes the ID the recipient
 * knows the note by, so receipts and reactions find it, or turns "Failed" if it never does.
 */
internal fun sendVoiceNote(mesh: WearMeshService, peerID: String?, path: String) {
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
        sender = mesh.nickname,
        content = path,
        type = BitchatMessageType.Audio,
        timestamp = Date(),
        isPrivate = peerID != null,
        senderPeerID = mesh.myPeerID,
        deliveryStatus = if (peerID == null) DeliveryStatus.Sent else DeliveryStatus.Sending,
        author = MessageAuthor.Me
    )
    if (peerID == null) {
        mesh.sendFileBroadcast(packet)
        AppStateStore.addPublicMessage(echo)
        return
    }
    // Stored before the send starts: the outcome can arrive on another thread at once.
    AppStateStore.addPrivateMessage(peerID, echo)
    mesh.sendFilePrivateEncrypted(
        recipientPeerID = peerID,
        file = packet,
        onSent = { messageID ->
            AppStateStore.replacePrivateMessage(
                peerID = peerID,
                oldID = echo.id,
                replacement = echo.copy(
                    id = messageID ?: echo.id,
                    deliveryStatus = DeliveryStatus.Sent
                )
            )
        },
        onFailed = {
            AppStateStore.updatePrivateMessageStatus(
                echo.id,
                DeliveryStatus.Failed("transfer could not be sent")
            )
        }
    )
}

/**
 * Puts a voice message that the group heard live into its chat. Without internet the watch cannot
 * send a voice note to a group, so one that nobody was there to hear is reported and dropped.
 */
internal fun sendGroupVoice(
    mesh: WearMeshService,
    runtime: WearGroupRuntime,
    conversationID: String,
    path: String,
    isHeard: Boolean
) {
    val file = File(path)
    if (!isHeard) {
        file.delete()
        runtime.reportVoiceNotHeard(conversationID)
        return
    }
    if (!runtime.isMember(conversationID)) {
        // Left or removed while it was recorded.
        file.delete()
        return
    }
    if (!file.isFile) return
    AppStateStore.addPrivateMessage(
        conversationID,
        BitchatMessage(
            id = java.util.UUID.randomUUID().toString().uppercase(),
            sender = mesh.nickname,
            content = path,
            type = BitchatMessageType.Audio,
            timestamp = Date(),
            isPrivate = true,
            senderPeerID = mesh.myPeerID,
            deliveryStatus = DeliveryStatus.Sent,
            author = MessageAuthor.Me
        )
    )
}
