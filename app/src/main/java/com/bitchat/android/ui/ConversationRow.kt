package com.bitchat.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSwipeToDismissBoxState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.launch

/** What the list can do with a conversation besides opening it. */
internal class ConversationActions(
    val onOpen: (ConversationSummary) -> Unit,
    val onTogglePinned: (ConversationSummary) -> Unit,
    val onToggleMuted: (ConversationSummary) -> Unit,
    val onSetRead: (ConversationSummary, Boolean) -> Unit,
    /** Deletes a direct conversation or leaves a group, after asking. */
    val onRemove: (ConversationSummary) -> Unit
)

/** How a person is connected right now. */
private data class ConversationPresence(val isDirect: Boolean, val isWifiAware: Boolean)

private data class ConversationMarks(
    val isVerified: Boolean = false,
    val isFavorite: Boolean = false,
    val theyFavoritedUs: Boolean = false
)

private class RowAction(
    val label: String,
    val icon: ImageVector,
    val isDestructive: Boolean = false,
    val run: () -> Unit
)

/**
 * A direct or group conversation. Swiping toward the end marks it read or unread, the other way
 * removes it, and a long press offers everything it can do.
 */
@Composable
internal fun ConversationItem(
    conversation: ConversationSummary,
    directPeerIDs: Set<String>,
    wifiAwarePeerIDs: Set<String>,
    viewModel: ChatViewModel,
    myFingerprint: String,
    actions: ConversationActions,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val dismissState = rememberSwipeToDismissBoxState()
    val isUnread = conversation.unreadCount > 0 || conversation.isNewGroup
    val canToggleRead = conversation.hasMessages || conversation.isNewGroup
    val readAction = RowAction(
        label = stringResource(if (isUnread) R.string.mark_read else R.string.mark_unread),
        icon = if (isUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread
    ) { actions.onSetRead(conversation, isUnread) }
    val removeAction = RowAction(
        label = stringResource(
            if (conversation.group != null) R.string.group_leave else R.string.delete
        ),
        icon = if (conversation.group != null) Icons.AutoMirrored.Outlined.Logout
        else Icons.Outlined.Delete,
        isDestructive = true
    ) { actions.onRemove(conversation) }
    val menu = buildList {
        add(
            RowAction(
                label = stringResource(
                    if (conversation.isPinned) R.string.unpin_conversation
                    else R.string.pin_conversation
                ),
                icon = Icons.Outlined.PushPin
            ) { actions.onTogglePinned(conversation) }
        )
        add(
            RowAction(
                label = stringResource(
                    if (conversation.isMuted) R.string.unmute_conversation
                    else R.string.mute_conversation
                ),
                icon = if (conversation.isMuted) Icons.Outlined.Notifications
                else Icons.Outlined.NotificationsOff
            ) { actions.onToggleMuted(conversation) }
        )
        if (canToggleRead) add(readAction)
        add(removeAction)
    }

    // Acts only once the swipe has settled at a dismissed anchor (finger lifted, fling done), then
    // springs the row back. Keying an effect on `currentValue` instead fires mid-drag as soon as
    // the row passes the halfway point; the reset animation then loses to the still active drag and
    // the row stays stuck in the dismissed position.
    // Remembered, because SwipeToDismissBox calls a new callback again while the row is still
    // dismissed: marking as read would change the row and so mark it as unread, and so on.
    val currentReadAction by rememberUpdatedState(readAction)
    val currentRemoveAction by rememberUpdatedState(removeAction)
    val onSwiped: (SwipeToDismissBoxValue) -> Unit = remember(dismissState, scope, haptics) {
        { direction ->
            if (direction != SwipeToDismissBoxValue.Settled) {
                haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                scope.launch {
                    if (direction == SwipeToDismissBoxValue.EndToStart) currentRemoveAction.run()
                    dismissState.reset()
                    // Afterwards, so that the label does not flip while it is still in view.
                    if (direction == SwipeToDismissBoxValue.StartToEnd) currentReadAction.run()
                }
            }
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier,
        enableDismissFromStartToEnd = canToggleRead,
        onDismiss = onSwiped,
        backgroundContent = {
            when (dismissState.dismissDirection) {
                SwipeToDismissBoxValue.StartToEnd -> SwipeBackground(readAction, Alignment.CenterStart)
                SwipeToDismissBoxValue.EndToStart -> SwipeBackground(removeAction, Alignment.CenterEnd)
                SwipeToDismissBoxValue.Settled -> Unit
            }
        }
    ) {
        ConversationRow(
            conversation = conversation,
            presence = rememberPresence(conversation, directPeerIDs, wifiAwarePeerIDs, viewModel),
            marks = rememberMarks(conversation, viewModel),
            color = conversationColor(conversation, viewModel),
            myFingerprint = myFingerprint,
            menu = menu,
            onClick = { actions.onOpen(conversation) }
        )
    }
}

@Composable
private fun SwipeBackground(action: RowAction, alignment: Alignment) {
    val colorScheme = MaterialTheme.colorScheme
    val content = if (action.isDestructive) colorScheme.onErrorContainer
    else colorScheme.onPrimaryContainer
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                if (action.isDestructive) colorScheme.errorContainer
                else colorScheme.primaryContainer
            )
            .padding(horizontal = 24.dp),
        contentAlignment = alignment
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(action.icon, contentDescription = null, tint = content)
            Text(
                text = action.label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.SemiBold,
                color = content
            )
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: ConversationSummary,
    presence: ConversationPresence,
    marks: ConversationMarks,
    color: Color,
    myFingerprint: String,
    menu: List<RowAction>,
    onClick: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val colorScheme = MaterialTheme.colorScheme
    var showsMenu by remember { mutableStateOf(false) }
    val group = conversation.group
    val isUnread = conversation.unreadCount > 0 || conversation.isNewGroup
    val draft = conversation.draft?.takeIf(String::isNotBlank)
    val (name, suffix) = if (group != null) conversation.displayName to ""
    else splitSuffix(conversation.displayName)
    val preview = conversationPreviewText(conversation)
    val time = if (conversation.latestMessageAt > 0) {
        conversationTimeLabel(conversation.latestMessageAt)
    } else {
        ""
    }
    val memberCount = group?.let {
        pluralStringResource(R.plurals.group_member_count, it.members.size, it.members.size)
    }
    val description = listOfNotNull(
        conversation.displayName,
        memberCount ?: reachabilityDescription(
            isConnected = conversation.isConnected,
            isReachableOverNostr = conversation.transport == DirectMessageTransport.NOSTR,
            isWifiAware = presence.isWifiAware,
            isDirect = presence.isDirect
        ),
        if (conversation.unreadCount > 0) {
            stringResource(R.string.conversation_unread_count, conversation.unreadCount)
        } else {
            stringResource(R.string.conversation_read).takeUnless { conversation.isNewGroup }
        },
        preview.takeUnless { it == memberCount },
        time,
        stringResource(R.string.cd_favorite).takeIf { marks.isFavorite },
        stringResource(R.string.cd_favorited_you)
            .takeIf { marks.theyFavoritedUs && !marks.isFavorite },
        stringResource(R.string.fingerprint_verified_label).takeIf { marks.isVerified }
    ).filter(String::isNotBlank).joinToString()

    Box {
        NetworkRow(
            avatar = {
                if (group != null) {
                    GroupAvatar(
                        name = name,
                        color = color,
                        members = remember(group.members, myFingerprint, palette) {
                            groupAvatarMembers(group.members, myFingerprint, palette)
                        }
                    )
                } else {
                    val isReachable = conversation.isConnected ||
                        conversation.transport == DirectMessageTransport.NOSTR
                    PeerAvatar(
                        name = name,
                        color = color,
                        size = ConversationAvatarSize,
                        badge = if (!isReachable) null else {
                            {
                                ReachabilityBadge(
                                    isConnected = conversation.isConnected,
                                    isWifiAware = presence.isWifiAware,
                                    isDirect = presence.isDirect
                                )
                            }
                        }
                    )
                }
            },
            modifier = Modifier
                // Opaque, so that swiping it reveals the action behind it.
                .background(colorScheme.background)
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    customActions = menu.map { action ->
                        CustomAccessibilityAction(action.label) {
                            action.run()
                            true
                        }
                    }
                },
            verticalPadding = 11.dp,
            onClick = onClick,
            onLongClick = { showsMenu = true },
            onLongClickLabel = stringResource(R.string.conversation_actions),
            details = {
                NetworkDetail(
                    text = preview,
                    color = when {
                        draft != null -> palette.accentOrange
                        isUnread -> colorScheme.onSurface
                        else -> colorScheme.onSurfaceVariant
                    }
                )
                if (conversation.isPinned) {
                    Icon(
                        imageVector = Icons.Filled.PushPin,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = palette.textTertiary
                    )
                }
                if (conversation.isNewGroup && conversation.unreadCount == 0) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .background(palette.accentOrange, CircleShape)
                    )
                }
                UnreadBadge(count = conversation.unreadCount, isQuiet = conversation.isMuted)
            }
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                NetworkName(
                    name = if (group != null) name else truncateNickname(name),
                    suffix = suffix,
                    isEmphasized = isUnread,
                    isVerified = marks.isVerified,
                    isFavorite = marks.isFavorite,
                    theyFavoritedUs = marks.theyFavoritedUs
                )
                if (conversation.isMuted) {
                    Icon(
                        imageVector = Icons.Outlined.NotificationsOff,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = palette.textTertiary
                    )
                }
            }
            Text(
                text = time,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Normal,
                color = if (isUnread && !conversation.isMuted) colorScheme.onSurface
                else palette.textTertiary,
                maxLines = 1
            )
        }

        // Anchored under the text, where the finger that opened it is not in the way.
        Box(modifier = Modifier.align(Alignment.BottomStart).padding(start = 78.dp)) {
            DropdownMenu(
                expanded = showsMenu,
                onDismissRequest = { showsMenu = false },
                shape = RoundedCornerShape(16.dp),
                containerColor = colorScheme.surfaceVariant
            ) {
                menu.forEach { action ->
                    val tint = if (action.isDestructive) colorScheme.error else colorScheme.onSurface
                    DropdownMenuItem(
                        text = { Text(action.label, color = tint) },
                        leadingIcon = {
                            Icon(action.icon, contentDescription = null, tint = tint)
                        },
                        onClick = {
                            showsMenu = false
                            action.run()
                        }
                    )
                }
            }
        }
    }
}

/** The latest message in one line, with its author where that is not obvious. */
@Composable
private fun conversationPreviewText(conversation: ConversationSummary): String {
    conversation.draft?.takeIf(String::isNotBlank)?.let {
        return stringResource(R.string.conversation_draft_preview, it)
    }
    val group = conversation.group
    if (group != null && !conversation.hasMessages) {
        return pluralStringResource(
            R.plurals.group_member_count, group.members.size, group.members.size
        )
    }
    val text = when {
        conversation.latestReaction != null ->
            stringResource(R.string.reaction_preview, conversation.latestReaction)
        conversation.latestMessageType == BitchatMessageType.Image ->
            stringResource(R.string.notification_sent_image)
        conversation.latestMessageType == BitchatMessageType.Audio ->
            stringResource(R.string.notification_sent_voice)
        conversation.latestMessageType == BitchatMessageType.File ->
            conversation.latestMessagePreview.takeIf(String::isNotBlank)?.let { "📎 $it" }
                ?: stringResource(R.string.notification_sent_file)
        else -> conversation.latestMessagePreview.ifBlank { "…" }
    }
    return when {
        conversation.latestMessageIsOutgoing ->
            stringResource(R.string.conversation_you_preview, text)
        conversation.latestSenderName != null ->
            stringResource(R.string.group_message_preview, conversation.latestSenderName, text)
        else -> text
    }
}

@Composable
private fun conversationColor(conversation: ConversationSummary, viewModel: ChatViewModel): Color {
    val palette = LocalBitchatPalette.current
    return when {
        conversation.group != null ->
            colorForPeer(PeerIdentity.mesh(conversation.conversationID), palette)
        // People out of range lose their identity color, so they read as inactive at a glance.
        !conversation.isConnected -> palette.textTertiary
        else -> colorForPeer(
            conversation.nostrPubkey?.let(viewModel::peerIdentityForNostrPubkey)
                ?: viewModel.peerIdentityForMeshPeer(conversation.conversationID),
            palette
        )
    }
}

@Composable
private fun rememberPresence(
    conversation: ConversationSummary,
    directPeerIDs: Set<String>,
    wifiAwarePeerIDs: Set<String>,
    viewModel: ChatViewModel
): ConversationPresence {
    val connectedPeerID = conversation.connectedPeerID
        ?: return ConversationPresence(isDirect = false, isWifiAware = false)
    val liveIDs = conversation.identityAliases + connectedPeerID.lowercase()
    return ConversationPresence(
        isDirect = liveIDs.any(directPeerIDs::contains) || runCatching {
            viewModel.getMeshPeerInfo(connectedPeerID)?.isDirectConnection == true
        }.getOrDefault(false),
        isWifiAware = liveIDs.any(wifiAwarePeerIDs::contains)
    )
}

@Composable
private fun rememberMarks(
    conversation: ConversationSummary,
    viewModel: ChatViewModel
): ConversationMarks {
    if (conversation.group != null) return ConversationMarks()
    val favoritePeers by viewModel.favoritePeers.collectAsStateWithLifecycle()
    val peerFavoritedUs by viewModel.peerFavoritedUs.collectAsStateWithLifecycle()
    val peerFingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val relationship = remember(conversation.identityAliases, favoritePeers, peerFavoritedUs) {
        conversation.identityAliases.firstNotNullOfOrNull { alias ->
            runCatching { FavoritesPersistenceService.shared.getFavoriteStatus(alias) }.getOrNull()
        }
    }
    val fingerprint = conversation.connectedPeerID?.let(peerFingerprints::get)
        ?: conversation.identityAliases.firstNotNullOfOrNull(peerFingerprints::get)
        ?: ContactIdentityResolver.fingerprintFromContactConversationId(conversation.conversationID)
        ?: relationship?.peerNoisePublicKey?.let(ContactIdentityResolver::fingerprintHex)
    return ConversationMarks(
        isVerified = fingerprint != null && fingerprint in verifiedFingerprints,
        isFavorite = if (fingerprint != null) fingerprint in favoritePeers
        else viewModel.isFavorite(conversation.connectedPeerID ?: conversation.conversationID),
        theyFavoritedUs = (fingerprint != null && fingerprint in peerFavoritedUs) ||
            relationship?.theyFavoritedUs == true
    )
}
