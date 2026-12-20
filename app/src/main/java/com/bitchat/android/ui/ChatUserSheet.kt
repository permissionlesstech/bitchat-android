package com.bitchat.android.ui

import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.replies.QuotedReplies
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BASE_FONT_SIZE
import com.bitchat.android.ui.theme.LocalBitchatPalette
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.reactions.MessageMenuAction
import com.bitchat.android.model.BitchatMessageType

/**
 * User Action Sheet for selecting actions on a specific user (message, block)
 * Design language matches LocationChannelsSheet.kt for consistency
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
    val coroutineScope = rememberCoroutineScope()
    val clipboardManager = LocalClipboardManager.current
    
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val standardPurple = palette.accentPurple
    val standardRed = colorScheme.error
    val standardGrey = colorScheme.onSurfaceVariant
    val userActions = MessageUserActions(viewModel, targetNickname, selectedMessage)
    
    if (isPresented) {
        BitchatBottomSheet(
            onDismissRequest = onDismiss,
            modifier = modifier
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Header
                Text(
                    text = stringResource(R.string.at_nickname, targetNickname),
                    fontSize = 18.sp,
                    fontFamily = BitchatFontFamily,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onSurface
                )
                
                Text(
                    text = if (selectedMessage != null) stringResource(R.string.choose_action_message_or_user) else stringResource(R.string.choose_action_user),
                    fontSize = 12.sp,
                    fontFamily = BitchatFontFamily,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
                )
                
                // Action list (iOS-style plain list)
                LazyColumn(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    // Copy message action. Media messages hold a file path or, until they are
                    // downloaded, the key to the file, neither of which belongs on the clipboard.
                    selectedMessage?.takeIf { it.type == BitchatMessageType.Message }?.let { message ->
                        item {
                            UserActionRow(
                                title = stringResource(R.string.action_copy_message_title),
                                subtitle = stringResource(R.string.action_copy_message_subtitle),
                                titleColor = standardGrey,
                                onClick = {
                                    // Copy the message content to clipboard
                                    clipboardManager.setText(AnnotatedString(message.content))
                                    onDismiss()
                                }
                            )
                        }
                    }
                    
                    // Only show user actions for other users' messages or when no message is selected
                    val isOwnMessage = selectedMessage?.isFromSelf(
                        viewModel.nickname.value,
                        viewModel.myPeerID
                    ) == true
                    if (!isOwnMessage) {
                        // Send private message action (unavailable for ephemeral bridged authors)
                        if (userActions.canSendPrivateMessage) {
                            item {
                                UserActionRow(
                                    title = stringResource(R.string.action_private_message_title, targetNickname),
                                    subtitle = stringResource(R.string.action_private_message_subtitle),
                                    titleColor = standardPurple,
                                    onClick = {
                                        userActions.sendPrivateMessage()
                                        onDismiss()
                                    }
                                )
                            }
                        }

                        // Block action
                        item {
                            UserActionRow(
                                title = stringResource(R.string.action_block_title, targetNickname),
                                subtitle = stringResource(R.string.action_block_subtitle),
                                titleColor = standardRed,
                                onClick = {
                                    userActions.block()
                                    onDismiss()
                                }
                            )
                        }
                    }
                }
                
                // Cancel button (iOS-style)
                Button(
                    onClick = onDismiss,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.secondary.copy(alpha = 0.12f),
                        contentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = stringResource(R.string.cancel_lower),
                        fontSize = BASE_FONT_SIZE.sp,
                        fontFamily = BitchatFontFamily
                    )
                }
            }
        }
    }
}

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
                color = LocalBitchatPalette.current.accentPurple,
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
    title: String,
    subtitle: String,
    titleColor: Color,
    onClick: () -> Unit
) {
    // iOS-style list row (plain button, no card background)
    Surface(
        onClick = onClick,
        color = Color.Transparent,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = title,
                fontSize = BASE_FONT_SIZE.sp,
                fontFamily = BitchatFontFamily,
                fontWeight = FontWeight.Medium,
                color = titleColor
            )
            
            Text(
                text = subtitle,
                fontSize = 12.sp,
                fontFamily = BitchatFontFamily,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.6f)
            )
        }
    }
}
