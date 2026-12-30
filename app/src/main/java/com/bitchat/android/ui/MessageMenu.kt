package com.bitchat.android.ui

import com.bitchat.android.model.remoteMedia
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.model.miniAppInvite
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.ui.media.canSaveToDownloads
import com.bitchat.android.ui.media.isLiveVideo
import com.bitchat.android.ui.media.saveToDownloads
import com.bitchat.android.ui.replies.QuotedReplies

/** What can be done about the author of [message]. */
internal class MessageUserActions(
    private val viewModel: ChatViewModel,
    private val message: BitchatMessage
) {
    val nickname: String = splitSuffix(message.sender).first

    /** The chat [message] is from. Another one can be open by the time a question is answered. */
    private val channel: ChannelID? = viewModel.selectedLocationChannel.value

    val canSendPrivateMessage: Boolean
        get() = canSendPrivateMessageFor(message)

    fun sendPrivateMessage() {
        dispatchPrivateMessageAction(
            selectedChannel = channel,
            nickname = nickname,
            message = message,
            resolveMeshPeerId = viewModel::getPeerIDForNickname,
            onStartGeohashDm = viewModel::startGeohashDM,
            onStartGeohashDmByShortId = viewModel::startGeohashDMByShortId,
            onStartGeohashDmByNickname = viewModel::startGeohashDMByNickname,
            onShowMeshPrivateChat = { viewModel.showPrivateChatSheet(it) }
        )
    }

    /** Opens the page about the author; null for someone we have no way to reach. */
    fun profile(onOpen: (conversationID: String) -> Unit): (() -> Unit)? {
        if (!canSendPrivateMessage) return null
        return {
            dispatchPrivateMessageAction(
                selectedChannel = viewModel.selectedLocationChannel.value,
                nickname = nickname,
                message = message,
                resolveMeshPeerId = viewModel::getPeerIDForNickname,
                onStartGeohashDm = { viewModel.findGeohashPerson(it, onOpen) },
                onStartGeohashDmByShortId = { viewModel.findGeohashPersonByShortId(it, onOpen) },
                onStartGeohashDmByNickname = { viewModel.findGeohashPersonByNickname(it, onOpen) },
                onShowMeshPrivateChat = { onOpen(ContactDirectory.canonicalConversationId(it)) }
            )
        }
    }

    /** False while we know no identity that a block could hold on to. */
    val canBlock: Boolean
        get() = when {
            // Only our own messages in a location channel come without a key.
            message.isBridged || channel is ChannelID.Location -> !message.senderNostrPubkey.isNullOrBlank()
            else -> message.senderPeerID?.let(viewModel::canBlock) == true
        }

    fun block() {
        dispatchBlockAction(
            selectedChannel = channel,
            nickname = nickname,
            message = message,
            onBlockBridged = viewModel::blockBridgedUser,
            onBlockGeohash = viewModel::blockUserInGeohash,
            onBlockMesh = viewModel::blockMeshUser
        )
    }

    companion object {
        private const val BRIDGE_PEER_PREFIX = "bridge:"

        internal fun canSendPrivateMessageFor(message: BitchatMessage?): Boolean {
            if (message == null) return true
            if (message.isBridged) return false
            if (message.senderPeerID?.startsWith(BRIDGE_PEER_PREFIX) == true) return false
            return true
        }

        internal fun dispatchPrivateMessageAction(
            selectedChannel: ChannelID?,
            nickname: String,
            message: BitchatMessage?,
            resolveMeshPeerId: (nickname: String) -> String?,
            onStartGeohashDm: (pubkeyHex: String) -> Unit = {},
            onStartGeohashDmByShortId: (shortId: String) -> Unit,
            onStartGeohashDmByNickname: (nickname: String) -> Unit,
            onShowMeshPrivateChat: (peerId: String) -> Unit
        ) {
            if (!canSendPrivateMessageFor(message)) return
            if (selectedChannel is ChannelID.Location) {
                // Prefer the Nostr pubkey stamped on the message (#898).
                // Nickname / short-id fallbacks miss when presence has aged out.
                val nostrPubkey = message?.senderNostrPubkey?.trim()?.takeIf { it.isNotEmpty() }?.lowercase()
                val senderPeerID = message?.senderPeerID
                when {
                    nostrPubkey != null -> onStartGeohashDm(nostrPubkey)
                    senderPeerID?.startsWith("nostr:") == true -> onStartGeohashDmByShortId(senderPeerID.substring(6))
                    else -> onStartGeohashDmByNickname(nickname)
                }
            } else {
                // Mesh chat
                val peerID = message?.senderPeerID ?: resolveMeshPeerId(nickname)
                if (peerID != null && !peerID.startsWith(BRIDGE_PEER_PREFIX)) {
                    onShowMeshPrivateChat(peerID)
                }
            }
        }

        internal fun dispatchBlockAction(
            selectedChannel: ChannelID?,
            nickname: String,
            message: BitchatMessage?,
            onBlockBridged: (nickname: String, pubkeyHex: String) -> Unit,
            onBlockGeohash: (nickname: String, pubkeyHex: String?) -> Unit,
            onBlockMesh: (nickname: String, peerID: String) -> Unit
        ) {
            when {
                message?.isBridged == true -> {
                    val pubkey = message.senderNostrPubkey?.takeIf { it.isNotBlank() }
                    if (pubkey != null) {
                        onBlockBridged(nickname, pubkey)
                    }
                }
                selectedChannel is ChannelID.Location -> {
                    // Block the exact sender key; nicknames are not unique
                    onBlockGeohash(nickname, message?.senderNostrPubkey)
                }
                else -> {
                    // By their ID, which works after they left and tells people of one name apart.
                    message?.senderPeerID?.let { onBlockMesh(nickname, it) }
                }
            }
        }
    }
}

/**
 * The menu of a message, under the emoji bar. [onBlock] adds the actions on its author, which a
 * private chat already offers elsewhere; it has to ask before it blocks. A status line of the app
 * has no author and can only be copied.
 */
@Composable
internal fun messageMenuActions(
    message: BitchatMessage,
    viewModel: ChatViewModel,
    onBlock: ((MessageUserActions) -> Unit)?,
    /** Starts a quoted reply to the message; null where replies are not offered. */
    onReply: ((BitchatMessage) -> Unit)? = null,
    /** What opens the profile of the author; null where there is none, or the chat already leads to it. */
    profileOf: (BitchatMessage) -> (() -> Unit)? = { null }
): List<PaperMenuAction> {
    val clipboardManager = LocalClipboardManager.current
    val reply = if (onReply != null && QuotedReplies.canReply(message)) PaperMenuAction(
        title = stringResource(R.string.action_reply_title),
        onClick = { onReply(message) },
        icon = PaperIcons.Reply
    ) else null
    // Only text: a media message holds a file path, or the key to a file still on a server.
    // A reply copies what its author wrote, without the quote.
    // The text of an invite only means something in the chat it was sent to.
    val copy = if (message.type == BitchatMessageType.Message && message.miniAppInvite == null) PaperMenuAction(
        title = stringResource(R.string.action_copy_message_title),
        onClick = {
            clipboardManager.setText(AnnotatedString(MessageReplyCodec.bodyOf(message.content)))
        },
        icon = PaperIcons.Copy
    ) else null
    val context = LocalContext.current
    val isFile = message.type == BitchatMessageType.File
    val isVideo = message.type == BitchatMessageType.Video
    // While a video is live there is no more than a part of it to save.
    val isLive = isVideo && isLiveVideo(message.id)
    val canSave = (isFile || isVideo || message.type == BitchatMessageType.Image) &&
        message.remoteMedia == null && !isLive && canSaveToDownloads
    val save = if (canSave) PaperMenuAction(
        title = stringResource(
            when {
                isFile -> R.string.action_save_file_title
                isVideo -> R.string.cd_save_video
                else -> R.string.action_save_photo_title
            }
        ),
        onClick = { saveToDownloads(context, message.content.trim()) },
        icon = PaperIcons.Download
    ) else null
    if (onBlock == null ||
        message.isAppNotice ||
        message.isFromSelf(viewModel.myPeerID)
    ) {
        return listOfNotNull(reply, copy, save)
    }
    val profile = profileOf(message)?.let { open ->
        PaperMenuAction(
            title = stringResource(R.string.action_view_profile),
            onClick = open,
            icon = PaperIcons.User
        )
    }
    if (onBlock == null) return listOfNotNull(reply, copy, save, profile)

    val actions = remember(message, viewModel) { MessageUserActions(viewModel, message) }
    val canBlock = remember(actions) { actions.canBlock }
    return listOfNotNull(
        reply,
        copy,
        save,
        profile,
        if (actions.canSendPrivateMessage) {
            PaperMenuAction(
                title = stringResource(R.string.action_private_message_title, actions.nickname),
                onClick = actions::sendPrivateMessage,
                icon = PaperIcons.Mail
            )
        } else {
            null
        },
        if (canBlock) {
            PaperMenuAction(
                title = stringResource(R.string.action_block_title, actions.nickname),
                isDestructive = true,
                onClick = { onBlock(actions) },
                icon = PaperIcons.Ban
            )
        } else {
            null
        }
    )
}
