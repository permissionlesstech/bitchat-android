package com.bitchat.android.chat.media

import com.bitchat.android.R
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatFilePacket
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.nostr.dm.AccountNostrConversations
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/** Chooses how a private file reaches a contact or a group: over the mesh or over the internet. */
internal class PrivateMediaRouter(
    private val meshMedia: PrivateMeshMediaSender,
    private val internetRoute: InternetMediaRoute,
    private val messages: MediaChatMessages,
    private val getString: (Int) -> String,
    private val mediaWorkDispatcher: CoroutineDispatcher,
    private val returnToComposer: (peerID: String, filePath: String, type: BitchatMessageType) -> Unit,
    private val getMeshService: () -> MeshService
) {
    private val meshService: MeshService
        get() = getMeshService()

    /**
     * Whether a video can reach this conversation. Only the mesh carries video: a group's media and
     * that of a contact out of range go over the internet, which takes photos and voice notes only.
     */
    fun canSendVideo(toPeerIDOrNull: String?): Boolean = when {
        toPeerIDOrNull == null -> true
        GroupIds.isGroup(toPeerIDOrNull) -> false
        else -> meshMedia.isOnMesh(PrivateMediaRecipientResolver.resolve(toPeerIDOrNull, meshService)?.meshPeerID)
    }

    /**
     * Send a file privately (encrypted): over the mesh if the contact is there, otherwise over the
     * internet if private messages reach them that way.
     */
    suspend fun sendPrivateFile(
        toPeerID: String,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        walkieOptions: WalkieMediaSendOptions? = null
    ) {
        if (GroupIds.isGroup(toPeerID)) {
            sendGroupFile(toPeerID, filePacket, filePath, messageType, walkieOptions)
            return
        }
        val recipient = PrivateMediaRecipientResolver.resolve(toPeerID, meshService)
        if (!meshMedia.isOnMesh(recipient?.meshPeerID) &&
            AccountNostrConversations.isStandardNip17Plaintext(toPeerID)
        ) {
            messages.addPrivateMediaSystemMessage(
                toPeerID,
                getString(R.string.private_media_unsupported_standard_nostr)
            )
            return
        }
        if (!meshMedia.isOnMesh(recipient?.meshPeerID) &&
            internetRoute.sendOverInternet(toPeerID, filePacket, filePath, messageType)
        ) return
        if (recipient == null) {
            messages.addPrivateMediaSystemMessage(
                toPeerID,
                getString(R.string.media_error_unreachable)
            )
            returnToComposer(toPeerID, filePath, messageType)
            return
        }

        meshMedia.send(recipient, filePacket, filePath, messageType)
    }

    /** Media in a group always goes over the internet; the group carries a reference to it. */
    private suspend fun sendGroupFile(
        conversationID: String,
        filePacket: BitchatFilePacket,
        filePath: String,
        messageType: BitchatMessageType,
        walkieOptions: WalkieMediaSendOptions? = null
    ) {
        if (!internetRoute.sendOverInternet(conversationID, filePacket, filePath, messageType, walkieOptions)) {
            // We left the group in the meantime, so what was recorded or picked is for nobody any more.
            withContext(mediaWorkDispatcher) { File(filePath).delete() }
        }
    }
}
