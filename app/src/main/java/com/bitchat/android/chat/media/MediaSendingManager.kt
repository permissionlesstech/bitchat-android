package com.bitchat.android.chat.media

import com.bitchat.android.chat.AttachmentKind
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.chat.ComposerAttachments
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.attachmentChat
import com.bitchat.android.features.media.remote.InternetMediaSender
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.mesh.TransferProgressEvent
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.conversations.AppStateStore
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/**
 * Sends voice notes, photos, videos and files to the public chat, a channel, a contact or a group,
 * and keeps what is attached in each chat until it is sent.
 */
class MediaSendingManager(
    state: ChatState,
    messageManager: MessageManager,
    channelManager: ChannelManager,
    private val scope: CoroutineScope,
    internetMedia: InternetMediaSender,
    appStateStore: AppStateStore,
    /** Resolves localized notices shown in the conversation, e.g. `Context::getString`. */
    getString: (Int) -> String,
    mediaWorkDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Asked each time, as the mesh service may change after a panic clear. */
    getMeshService: () -> MeshService
) {
    companion object {
        internal const val PENDING_PRIVATE_MEDIA_TIMEOUT_MS = 15_000L
    }

    private val composerAttachments = ComposerAttachments()

    /** What waits to be sent in each chat, by [attachmentChat]. */
    val attachments: StateFlow<Map<String, ComposerAttachment>> = composerAttachments.waiting

    private val retriedMessages = RetriedMediaMessages()
    private val messages = MediaChatMessages(
        state, messageManager, channelManager, retriedMessages, getString, getMeshService
    )
    private val transfers =
        MediaTransferTracker(messageManager, messages, internetMedia, getMeshService)
    private val internetRoute =
        InternetMediaRoute(internetMedia, messages, retriedMessages, getString)
    private val meshMedia = PrivateMeshMediaSender(
        scope, messageManager, messages, transfers, internetRoute, getString, mediaWorkDispatcher,
        ::returnToComposer, getMeshService
    )
    private val privateMedia = PrivateMediaRouter(
        meshMedia, internetRoute, messages, getString, mediaWorkDispatcher, ::returnToComposer,
        getMeshService
    )
    private val publicMedia = PublicMediaSender(
        state, messageManager, channelManager, messages, transfers, getString, mediaWorkDispatcher,
        getMeshService
    )
    private val fileSender =
        MediaFileSender(privateMedia, publicMedia, messages, getString, mediaWorkDispatcher)
    private val failedRetry = FailedMediaRetry(
        scope, retriedMessages, meshMedia, fileSender, messages, getString, mediaWorkDispatcher,
        appStateStore
    )

    val legacyPrivateMediaConsent: StateFlow<LegacyPrivateMediaConsentRequest?> =
        meshMedia.legacyPrivateMediaConsent

    /** The private chat whose photo, voice note or file waits for a secure connection, if any. */
    val waitingConversationID: StateFlow<String?> = meshMedia.waitingConversationID

    fun attach(peerID: String?, channel: String?, attachment: ComposerAttachment) =
        composerAttachments.put(attachmentChat(peerID, channel), attachment)

    fun removeAttachment(peerID: String?, channel: String?) =
        composerAttachments.discard(attachmentChat(peerID, channel))

    /** Sends what waits in this chat. [onDone] runs once it is on screen, or cannot be sent. */
    fun sendAttachment(peerID: String?, channel: String?, onDone: () -> Unit) {
        val attachment = composerAttachments.take(attachmentChat(peerID, channel))
        if (attachment == null) onDone() else send(peerID, channel, attachment, onDone)
    }

    /**
     * Sends the recording of a live stream that has ended, which its viewers have seen already. It
     * can be too large to send again; then only this phone gets it, as its viewers keep the copy
     * they put together from the stream.
     */
    fun sendStreamRecording(
        peerID: String?, channel: String?, path: String, onDone: () -> Unit = {}
    ) {
        if (File(path).length() > LiveVideoLimits.MAX_VIDEO_FILE_BYTES) {
            messages.addLocalVideoMessage(peerID, channel, path)
            onDone()
        } else {
            sendVideoNote(peerID, channel, path, onDone)
        }
    }

    private fun send(peerID: String?, channel: String?, attachment: ComposerAttachment, onDone: () -> Unit) =
        when (attachment.kind) {
            AttachmentKind.Photo -> sendImageNote(peerID, channel, attachment.path, onDone)
            AttachmentKind.Video -> sendVideoNote(peerID, channel, attachment.path, onDone)
            AttachmentKind.File -> sendFileNote(peerID, channel, attachment.path, onDone)
        }

    /**
     * Puts a photo, video or file that did not reach the chat back above the field, so that one tap sends
     * it again. A message being retried still has its own place in the chat.
     */
    private fun returnToComposer(peerID: String, filePath: String, type: BitchatMessageType) {
        val kind = when (type) {
            BitchatMessageType.Image -> AttachmentKind.Photo
            BitchatMessageType.Video -> AttachmentKind.Video
            BitchatMessageType.File -> AttachmentKind.File
            else -> return
        }
        if (filePath in retriedMessages) return
        composerAttachments.putBack(attachmentChat(peerID, null), ComposerAttachment(filePath, kind))
    }

    // In all of these, onDone runs once the message is on screen, or it is clear that it will not be
    // for now.

    fun sendVoiceNote(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        filePath: String,
        walkieOptions: WalkieMediaSendOptions? = null,
        onDone: () -> Unit = {}
    ) = sendFile(
        toPeerIDOrNull, channelOrNull, filePath, OutgoingMediaNames::voiceNoteNameAndType, onDone, walkieOptions
    )

    fun sendImageNote(
        toPeerIDOrNull: String?, channelOrNull: String?, filePath: String, onDone: () -> Unit = {}
    ) = sendFile(toPeerIDOrNull, channelOrNull, filePath, OutgoingMediaNames::imageNameAndType, onDone)

    /** Sends an MP4 already sized to [LiveVideoLimits]. */
    fun sendVideoNote(
        toPeerIDOrNull: String?, channelOrNull: String?, filePath: String, onDone: () -> Unit = {}
    ) = sendFile(toPeerIDOrNull, channelOrNull, filePath, OutgoingMediaNames::videoNameAndType, onDone)

    fun sendFileNote(
        toPeerIDOrNull: String?, channelOrNull: String?, filePath: String, onDone: () -> Unit = {}
    ) = sendFile(toPeerIDOrNull, channelOrNull, filePath, OutgoingMediaNames::fileNameAndType, onDone)

    private fun sendFile(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        filePath: String,
        nameAndMimeType: (File) -> Pair<String, String>,
        onDone: () -> Unit,
        walkieOptions: WalkieMediaSendOptions? = null
    ) {
        scope.launch {
            try {
                fileSender.readAndSend(toPeerIDOrNull, channelOrNull, filePath, nameAndMimeType, walkieOptions)
            } finally {
                // Text that was typed along with a photo waits for this.
                onDone()
            }
        }
    }

    /** Whether a video can reach this conversation, a private one or, if null, a public one. */
    fun canSendVideo(toPeerIDOrNull: String?): Boolean = privateMedia.canSendVideo(toPeerIDOrNull)

    /** Sends a failed private photo, voice note or file again. */
    fun retryFailed(message: BitchatMessage, conversationPeerID: String) =
        failedRetry.retryFailed(message, conversationPeerID)

    /** Sends a failed photo, voice note or file from `#mesh` or a channel again. */
    fun retryFailedPublic(message: BitchatMessage) = failedRetry.retryFailedPublic(message)

    /** Lets the one file this request is about go out unencrypted. */
    fun approveLegacyPrivateMedia(requestId: String) = meshMedia.approveLegacyPrivateMedia(requestId)

    fun cancelLegacyPrivateMedia(requestId: String) = meshMedia.cancelLegacyPrivateMedia(requestId)

    /** Forgets all private media that waits, and what is attached in the chats. */
    fun clearPendingPrivateMediaConsent() {
        meshMedia.clearPending()
        retriedMessages.clear()
        composerAttachments.clear()
    }

    /** Continues the send that waits for this peer, if any. */
    fun retryPendingPrivateMedia(peerID: String) = meshMedia.retryPendingPrivateMedia(peerID)

    fun cancelMediaSend(messageId: String) = transfers.cancelMediaSend(messageId)

    fun handleTransferProgressEvent(evt: TransferProgressEvent) =
        transfers.handleTransferProgressEvent(evt)
}
