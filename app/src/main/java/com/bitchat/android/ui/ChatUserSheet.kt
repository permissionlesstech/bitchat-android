package com.bitchat.android.ui

import com.bitchat.android.model.MessageReplyCodec
import com.bitchat.android.ui.replies.QuotedReplies
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Email
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.polished.BitchatAvatar
import com.bitchat.android.core.ui.component.polished.BitchatTonalButton
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedRowDividerInsetWithIcon
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.SectionGap
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.reactions.MessageMenuAction
import com.bitchat.android.model.BitchatMessageType

/**
 * Action sheet for one person (and optionally one of their messages): who they are at the top,
 * then grouped actions, with the destructive one set apart in red.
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

    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val userActions = MessageUserActions(viewModel, targetNickname, selectedMessage)

    if (isPresented) {
        BitchatBottomSheet(
            onDismissRequest = onDismiss,
            modifier = modifier
        ) {
            val peerFingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
            val (baseName, claimedSuffix) = remember(targetNickname) { splitSuffix(targetNickname) }
            // Same colour this person has in the transcript: the message's identity when there is
            // one, otherwise their mesh peer, otherwise their name.
            val meshPeerID = remember(targetNickname, selectedMessage) {
                selectedMessage?.senderPeerID
                    ?.takeUnless { it.startsWith("nostr", ignoreCase = true) || it.startsWith("bridge:") }
                    ?: if (
                        selectedMessage == null &&
                        viewModel.selectedLocationChannel.value !is ChannelID.Location
                    ) {
                        viewModel.getPeerIDForNickname(targetNickname)
                    } else {
                        null
                    }
            }
            val identity = remember(targetNickname, selectedMessage, meshPeerID) {
                when {
                    selectedMessage != null -> peerIdentityForMessage(selectedMessage)
                    meshPeerID != null -> viewModel.peerIdentityForMeshPeer(meshPeerID)
                    else -> PeerIdentity.nickname(targetNickname)
                }
            }
            val avatarColor = colorForPeer(identity, palette)
            val identityLine = userSheetIdentityLine(
                fingerprint = meshPeerID?.let(peerFingerprints::get),
                meshPeerID = meshPeerID,
                nostrPubkey = selectedMessage?.senderNostrPubkey,
                claimedSuffix = claimedSuffix
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = 16.dp)
            ) {
                // Header: who this sheet is about.
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 24.dp)
                        .padding(top = 12.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    BitchatAvatar(name = baseName, color = avatarColor, size = 72.dp)
                    Spacer(Modifier.height(12.dp))
                    Text(
                        text = stringResource(R.string.at_nickname, baseName),
                        style = MaterialTheme.typography.titleLarge,
                        color = colorScheme.onSurface,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() }
                    )
                    if (identityLine != null) {
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = identityLine,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = BitchatMonoFontFamily,
                            color = palette.textTertiary,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(
                        text = if (selectedMessage != null) {
                            stringResource(R.string.choose_action_message_or_user)
                        } else {
                            stringResource(R.string.choose_action_user)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center
                    )
                }

                // Copy message action. Media messages hold a file path or, until they are
                // downloaded, the key to the file, neither of which belongs on the clipboard.
                val copyableMessage = selectedMessage?.takeIf { it.type == BitchatMessageType.Message }
                // Only show user actions for other users' messages or when no message is selected
                val isOwnMessage = selectedMessage?.isFromSelf(
                    viewModel.nickname.value,
                    viewModel.myPeerID
                ) == true
                // Send private message action (unavailable for ephemeral bridged authors)
                val showPrivateMessage = !isOwnMessage && userActions.canSendPrivateMessage

                if (copyableMessage != null || showPrivateMessage) {
                    GroupedSection {
                        if (copyableMessage != null) {
                            GroupedRow(
                                title = stringResource(R.string.action_copy_message_title),
                                subtitle = stringResource(R.string.action_copy_message_subtitle),
                                leading = {
                                    IconTile(
                                        icon = Icons.Outlined.ContentCopy,
                                        color = palette.textTertiary
                                    )
                                },
                                onClick = {
                                    // Copy the message content to clipboard
                                    clipboardManager.setText(AnnotatedString(copyableMessage.content))
                                    onDismiss()
                                }
                            )
                        }
                        if (copyableMessage != null && showPrivateMessage) {
                            GroupedDivider(startInset = GroupedRowDividerInsetWithIcon)
                        }
                        if (showPrivateMessage) {
                            GroupedRow(
                                title = stringResource(R.string.action_private_message_title, targetNickname),
                                subtitle = stringResource(R.string.action_private_message_subtitle),
                                leading = {
                                    IconTile(icon = Icons.Outlined.Email, color = palette.accentPurple)
                                },
                                onClick = {
                                    userActions.sendPrivateMessage()
                                    onDismiss()
                                }
                            )
                        }
                    }
                    SectionGap(height = 16.dp)
                }

                // Block action, set apart because it is destructive.
                if (!isOwnMessage) {
                    GroupedSection {
                        GroupedRow(
                            title = stringResource(R.string.action_block_title, targetNickname),
                            subtitle = stringResource(R.string.action_block_subtitle),
                            titleColor = colorScheme.error,
                            leading = {
                                IconTile(icon = Icons.Outlined.Block, color = colorScheme.error)
                            },
                            onClick = {
                                userActions.block()
                                onDismiss()
                            }
                        )
                    }
                    SectionGap(height = 16.dp)
                }

                val dismiss = LocalSheetDismiss.current
                BitchatTonalButton(
                    text = stringResource(R.string.cancel_lower),
                    onClick = { dismiss?.invoke() ?: onDismiss() },
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp)
                )
            }
        }
    }
}

/**
 * The mono identity line under the name: a verified-style fingerprint when we have one, else the
 * short `#abcd` disambiguator the transcript uses for this kind of peer.
 */
private fun userSheetIdentityLine(
    fingerprint: String?,
    meshPeerID: String?,
    nostrPubkey: String?,
    claimedSuffix: String
): String? {
    fingerprint?.takeIf { it.length >= 16 }?.let { fp ->
        return fp.take(16).lowercase().chunked(4).joinToString(" ") + " …"
    }
    nostrPubkey?.trim()?.takeIf { it.length >= 4 }?.let { return "#${it.takeLast(4).lowercase()}" }
    meshPeerID?.takeIf { it.length >= 4 }?.let { return meshPeerSuffix(it) }
    return claimedSuffix.takeIf { it.isNotEmpty() }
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
