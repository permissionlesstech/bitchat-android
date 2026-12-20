package com.bitchat.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.reactions.MessageMenuAction
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * Actions for a tapped user or message: copy, message privately, block.
 *
 * Soft Paper: a sans title for the person, a muted line of help, the actions grouped in one card
 * with glyph tiles, and a tonal pill to back out.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ChatUserSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    targetNickname: String,
    selectedMessage: BitchatMessage? = null,
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier
) {
    val clipboardManager = LocalClipboardManager.current
    val palette = LocalBitchatPalette.current
    val userActions = MessageUserActions(viewModel, targetNickname, selectedMessage)

    if (isPresented) {
        BitchatBottomSheet(
            onDismissRequest = onDismiss,
            modifier = modifier
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = PaperSpacing.Screen)
                    .padding(top = 12.dp, bottom = 20.dp),
                verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
            ) {
                // Header
                Column(
                    modifier = Modifier.padding(horizontal = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = stringResource(R.string.at_nickname, targetNickname),
                        style = PaperType.title,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (selectedMessage != null) {
                            stringResource(R.string.choose_action_message_or_user)
                        } else {
                            stringResource(R.string.choose_action_user)
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = palette.inkMuted
                    )
                }

                // Only show user actions for other users' messages or when no message is selected
                val isOwnMessage = selectedMessage?.isFromSelf(
                    viewModel.nickname.value,
                    viewModel.myPeerID
                ) == true
                // Copy is only offered for text: media messages hold a file path or, until they
                // are downloaded, the key to the file, neither of which belongs on the clipboard.
                val copyableMessage = selectedMessage?.takeIf { it.type == BitchatMessageType.Message }
                val rows = buildList<@Composable () -> Unit> {
                    copyableMessage?.let { message ->
                        add {
                            UserActionRow(
                                icon = Icons.Outlined.ContentCopy,
                                title = stringResource(R.string.action_copy_message_title),
                                subtitle = stringResource(R.string.action_copy_message_subtitle),
                                onClick = {
                                    // Copy the message content to clipboard
                                    clipboardManager.setText(AnnotatedString(message.content))
                                    onDismiss()
                                }
                            )
                        }
                    }
                    if (!isOwnMessage) {
                        // Send private message action (unavailable for ephemeral bridged authors)
                        if (userActions.canSendPrivateMessage) {
                            add {
                                UserActionRow(
                                    icon = Icons.Outlined.Email,
                                    title = stringResource(R.string.action_private_message_title, targetNickname),
                                    subtitle = stringResource(R.string.action_private_message_subtitle),
                                    onClick = {
                                        userActions.sendPrivateMessage()
                                        onDismiss()
                                    }
                                )
                            }
                        }
                        add {
                            UserActionRow(
                                icon = Icons.Outlined.Block,
                                title = stringResource(R.string.action_block_title, targetNickname),
                                subtitle = stringResource(R.string.action_block_subtitle),
                                destructive = true,
                                onClick = {
                                    userActions.block()
                                    onDismiss()
                                }
                            )
                        }
                    }
                }

                if (rows.isNotEmpty()) {
                    PaperCard(modifier = Modifier.fillMaxWidth()) {
                        rows.forEachIndexed { index, row ->
                            if (index > 0) PaperDivider(startInset = UserActionDividerInset)
                            row()
                        }
                    }
                }

                PaperButton(
                    text = stringResource(R.string.cancel_lower),
                    onClick = onDismiss,
                    style = PaperButtonStyle.Tonal,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

/** Rules inside the action card start under the row text, past the glyph tile. */
private val UserActionDividerInset = PaperSpacing.Card + 36.dp + 14.dp

/** What can be done about the author of [message], or about [nickname] when there is none. */
internal class MessageUserActions(
    private val viewModel: ChatViewModel,
    private val nickname: String,
    private val message: BitchatMessage?
) {
    val canSendPrivateMessage: Boolean
        get() = canSendPrivateMessageFor(message)

    fun sendPrivateMessage() {
        dispatchPrivateMessageAction(
            selectedChannel = viewModel.selectedLocationChannel.value,
            nickname = nickname,
            message = message,
            resolveMeshPeerId = viewModel::getPeerIDForNickname,
            onStartGeohashDm = viewModel::startGeohashDM,
            onStartGeohashDmByShortId = viewModel::startGeohashDMByShortId,
            onStartGeohashDmByNickname = viewModel::startGeohashDMByNickname,
            onShowMeshPrivateChat = viewModel::showPrivateChatSheet
        )
    }

    fun block() {
        dispatchBlockAction(
            selectedChannel = viewModel.selectedLocationChannel.value,
            nickname = nickname,
            message = message,
            onBlockBridged = viewModel::blockBridgedUser,
            onBlockGeohash = viewModel::blockUserInGeohash,
            onBlockMesh = { viewModel.sendMessage("/block $it") }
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
            onBlockMesh: (nickname: String) -> Unit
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
                    // Regular mesh blocking
                    onBlockMesh(nickname)
                }
            }
        }
    }
}

/**
 * The menu under the emoji bar. [aboutAuthor] adds the actions on other people, which a private
 * chat already offers elsewhere.
 */
@Composable
internal fun messageMenuActions(
    message: BitchatMessage,
    viewModel: ChatViewModel,
    aboutAuthor: Boolean,
    /** Starts a quoted reply to the message; null where replies are not offered. */
    onReply: ((BitchatMessage) -> Unit)? = null
): List<MessageMenuAction> {
    val colorScheme = MaterialTheme.colorScheme
    val clipboardManager = LocalClipboardManager.current
    val reply = if (onReply != null && QuotedReplies.canReply(message)) MessageMenuAction(
        title = stringResource(R.string.action_reply_title),
        color = colorScheme.onSurface,
        onClick = { onReply(message) },
        icon = Icons.AutoMirrored.Outlined.Reply
    ) else null
    // Only text: a media message holds a file path, or the key to a file still on a server.
    // A reply copies what its author wrote, without the quote.
    val copy = if (message.type == BitchatMessageType.Message) MessageMenuAction(
        title = stringResource(R.string.action_copy_message_title),
        color = colorScheme.onSurface,
        onClick = {
            clipboardManager.setText(AnnotatedString(MessageReplyCodec.bodyOf(message.content)))
        },
        icon = Icons.Outlined.ContentCopy
    ) else null
    val myNickname by viewModel.nickname.collectAsState()
    if (!aboutAuthor || message.sender == myNickname) return listOfNotNull(reply, copy)

    val (nickname, _) = splitSuffix(message.sender)
    val actions = MessageUserActions(viewModel, nickname, message)
    return listOfNotNull(
        reply,
        copy,
        if (actions.canSendPrivateMessage) {
            MessageMenuAction(
                title = stringResource(R.string.action_private_message_title, nickname),
                color = colorScheme.onSurface,
                onClick = actions::sendPrivateMessage,
                icon = Icons.Outlined.Email
            )
        } else {
            null
        },
        MessageMenuAction(
            title = stringResource(R.string.action_block_title, nickname),
            color = colorScheme.error,
            onClick = actions::block,
            icon = Icons.Outlined.Block
        )
    )
}

@Composable
private fun UserActionRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    destructive: Boolean = false
) {
    val palette = LocalBitchatPalette.current
    val tint = if (destructive) palette.accentRed else palette.ink
    PaperRow(
        title = title,
        subtitle = subtitle,
        titleColor = tint,
        leading = {
            PaperRowIcon(
                icon = icon,
                tint = tint,
                container = if (destructive) palette.accentRed.copy(alpha = 0.12f) else palette.sunken
            )
        },
        onClick = onClick
    )
}
