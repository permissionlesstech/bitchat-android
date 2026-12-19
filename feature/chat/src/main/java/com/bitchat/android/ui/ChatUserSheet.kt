package com.bitchat.android.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BASE_FONT_SIZE
import com.bitchat.android.ui.theme.LocalBitchatPalette
import androidx.compose.ui.res.stringResource
import com.bitchat.android.feature.chat.R
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.reactions.MessageMenuAction
import com.bitchat.android.ui.replies.QuotedReplies
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Email

/**
 * User Action Sheet for selecting actions on a specific user (message, block)
 * Design language matches LocationChannelsSheet.kt for consistency
 *
 * The content of a sheet destination. [messageId] names the long-pressed
 * message; when it can no longer be found, only the user actions are offered.
 */
@Composable
fun ChatUserSheet(
    onDismiss: () -> Unit,
    targetNickname: String,
    messageId: String?,
    modifier: Modifier = Modifier
) {
    val viewModel = hiltViewModel<ChatUserViewModel, ChatUserViewModel.Factory>(
        creationCallback = { factory -> factory.create(targetNickname, messageId) }
    )
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val selectedMessage = uiState.message
    // Every action closes the sheet. Opening a private chat has already taken
    // its place by then, and the close pops by key, so it does nothing.
    val act: (ChatUserAction) -> Unit = { action ->
        viewModel.onAction(action)
        onDismiss()
    }
    val clipboardManager = LocalClipboardManager.current

    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val standardPurple = palette.accentPurple
    val standardRed = colorScheme.error
    val standardGrey = colorScheme.onSurfaceVariant

    Column(
        modifier = modifier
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
            if (uiState.showUserActions) {
                // Send private message action
                item {
                    UserActionRow(
                        title = stringResource(R.string.action_private_message_title, targetNickname),
                        subtitle = stringResource(R.string.action_private_message_subtitle),
                        titleColor = standardPurple,
                        onClick = { act(ChatUserAction.PrivateMessage) }
                    )
                }

                // Block action
                item {
                    UserActionRow(
                        title = stringResource(R.string.action_block_title, targetNickname),
                        subtitle = stringResource(R.string.action_block_subtitle),
                        titleColor = standardRed,
                        onClick = { act(ChatUserAction.Block) }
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

/**
 * The long-pressed message, from whichever timeline chat was showing: the mesh
 * timeline or a channel, geohash channels included. Message ids are UUIDs, so
 * no timeline needs naming.
 */
internal fun timelineMessage(
    messageId: String?,
    messages: List<BitchatMessage>,
    channelMessages: Map<String, List<BitchatMessage>>,
): BitchatMessage? {
    if (messageId == null) return null
    return messages.firstOrNull { it.id == messageId }
        ?: channelMessages.values.firstNotNullOfOrNull { channel ->
            channel.firstOrNull { it.id == messageId }
        }
}

/**
 * The menu under the emoji bar. [onPrivateMessage] and [onBlock] add the actions on the
 * message's author, which a private chat already offers elsewhere and so leaves null; they are
 * not offered on this user's own messages either.
 */
@Composable
internal fun messageMenuActions(
    message: BitchatMessage,
    myNickname: String,
    /** Starts a quoted reply to the message; null where replies are not offered. */
    onReply: ((BitchatMessage) -> Unit)? = null,
    onPrivateMessage: ((nickname: String, BitchatMessage) -> Unit)? = null,
    onBlock: ((nickname: String, BitchatMessage) -> Unit)? = null,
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
    if (message.sender == myNickname) return listOfNotNull(reply, copy)

    val (nickname, _) = splitSuffix(message.sender)
    return listOfNotNull(
        reply,
        copy,
        onPrivateMessage?.let {
            MessageMenuAction(
                title = stringResource(R.string.action_private_message_title, nickname),
                color = LocalBitchatPalette.current.accentPurple,
                onClick = { it(nickname, message) },
                icon = Icons.Outlined.Email
            )
        },
        onBlock?.let {
            MessageMenuAction(
                title = stringResource(R.string.action_block_title, nickname),
                color = colorScheme.error,
                onClick = { it(nickname, message) },
                icon = Icons.Outlined.Block
            )
        }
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
