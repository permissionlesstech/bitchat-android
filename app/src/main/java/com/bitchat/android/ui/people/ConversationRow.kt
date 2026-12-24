package com.bitchat.android.ui.people

import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.chat.DirectMessageTransport
import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.chat.truncateNickname
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.graphics.compositeOver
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.crew.crewAlertText
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.launch

/** Two lines of text beside the avatar. */
private val ConversationRowMinHeight = 68.dp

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
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier
) {
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    val dismissState = rememberSwipeToDismissBoxState()
    val isUnread = conversation.unreadCount > 0 || conversation.isNewGroup
    val canToggleRead = conversation.hasMessages || conversation.isNewGroup
    val readAction = RowAction(
        label = stringResource(if (isUnread) R.string.mark_read else R.string.mark_unread),
        icon = if (isUnread) PaperIcons.MailOpen else PaperIcons.Mail
    ) { actions.onSetRead(conversation, isUnread) }
    val removeAction = RowAction(
        label = stringResource(
            if (conversation.group != null) R.string.group_leave else R.string.delete
        ),
        icon = if (conversation.group != null) PaperIcons.LogOut else PaperIcons.Trash,
        isDestructive = true
    ) { actions.onRemove(conversation) }
    val menu = buildList {
        add(
            RowAction(
                label = stringResource(
                    if (conversation.isPinned) R.string.unpin_conversation
                    else R.string.pin_conversation
                ),
                icon = PaperIcons.Pin
            ) { actions.onTogglePinned(conversation) }
        )
        add(
            RowAction(
                label = stringResource(
                    if (conversation.isMuted) R.string.unmute_conversation
                    else R.string.mute_conversation
                ),
                icon = if (conversation.isMuted) PaperIcons.Bell else PaperIcons.BellOff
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

    NetworkCardRow(isFirst = isFirst, isLast = isLast, modifier = modifier) {
        SwipeToDismissBox(
            state = dismissState,
            enableDismissFromStartToEnd = canToggleRead,
            onDismiss = onSwiped,
            backgroundContent = {
                // Nothing behind the row at rest: a coloured layer there bleeds through the card's
                // anti-aliased corners as a faint rim.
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
}

/**
 * What a swipe is about to do. Reading is ordinary and reversible: ink on the sunken well. Removing
 * is destructive: warm red.
 */
@Composable
private fun SwipeBackground(action: RowAction, alignment: Alignment) {
    val palette = LocalPaperPalette.current
    val content = if (action.isDestructive) palette.onAccentRed else palette.ink
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(if (action.isDestructive) palette.accentRed else palette.sunken)
            .padding(horizontal = 24.dp),
        contentAlignment = alignment
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = action.icon,
                contentDescription = null,
                modifier = Modifier.size(20.dp),
                tint = content
            )
            Text(
                text = action.label,
                style = MaterialTheme.typography.labelLarge,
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
    val palette = LocalPaperPalette.current
    var showsMenu by remember { mutableStateOf(false) }
    val group = conversation.group
    val isUnread = conversation.unreadCount > 0 || conversation.isNewGroup
    val hasDraft = !conversation.draft.isNullOrBlank()
    val (name, suffix) = if (group != null) conversation.displayName to ""
    else splitSuffix(conversation.displayName)
    // People out of range read as inactive at a glance.
    val isOffline = group == null && !conversation.isConnected
    // Someone asking for help comes before every message, and before a draft, until it ends.
    val alerts = conversation.crewAlerts
    val isAlert = alerts.isNotEmpty()
    val preview = if (isAlert) crewAlertText(alerts) else conversationPreviewText(conversation)
    val shownAt = alerts.firstOrNull()?.checkIn?.sentAtMs ?: conversation.latestMessageAt
    val time = if (shownAt > 0) conversationTimeLabel(shownAt) else ""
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

    val rowColor by animatePaperColorAsState(
        if (isAlert) alertRowColor(palette) else palette.card,
        tween(BitchatMotion.STANDARD_MS),
        "conversationRow"
    )
    val previewColor by animatePaperColorAsState(
        when {
            isAlert -> palette.accentRed
            hasDraft -> palette.accentOrange
            isUnread -> palette.ink
            else -> palette.inkMuted
        },
        tween(BitchatMotion.STANDARD_MS),
        "conversationPreview"
    )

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
                        isFavorite = marks.isFavorite,
                        theyFavoritedUs = marks.theyFavoritedUs,
                        isVerified = marks.isVerified,
                        isOffline = isOffline,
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
                .background(rowColor)
                .semantics(mergeDescendants = true) {
                    contentDescription = description
                    customActions = menu.map { action ->
                        CustomAccessibilityAction(action.label) {
                            action.run()
                            true
                        }
                    }
                },
            minHeight = ConversationRowMinHeight,
            onClick = onClick,
            onLongClick = { showsMenu = true },
            onLongClickLabel = stringResource(R.string.conversation_actions),
            details = {
                PaperReveal(visible = isAlert, style = PaperRevealStyle.Inline) {
                    Icon(
                        imageVector = PaperIcons.Siren,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 8.dp).size(16.dp),
                        tint = palette.accentRed
                    )
                }
                Text(
                    text = preview,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = when {
                            isAlert -> FontWeight.SemiBold
                            hasDraft -> FontWeight.Medium
                            else -> FontWeight.Normal
                        }
                    ),
                    color = previewColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                PaperReveal(
                    visible = conversation.isNewGroup && conversation.unreadCount == 0,
                    style = PaperRevealStyle.Inline
                ) {
                    PaperDot(
                        color = palette.accentOrange,
                        modifier = Modifier.padding(start = 8.dp),
                        size = 10.dp
                    )
                }
                PeerUnreadBadge(
                    count = conversation.unreadCount,
                    isQuiet = conversation.isMuted,
                    gap = 8.dp
                )
            }
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically
            ) {
                NetworkName(
                    name = if (group != null) name else truncateNickname(name),
                    suffix = suffix,
                    isEmphasized = isUnread || isAlert,
                    color = if (isOffline && !isUnread) palette.inkMuted else palette.ink
                )
                StateGlyph(PaperIcons.Pin, isShown = conversation.isPinned)
                StateGlyph(PaperIcons.BellOff, isShown = conversation.isMuted)
            }
            MonoLabel(
                text = time,
                color = when {
                    isAlert -> palette.accentRed
                    isUnread && !conversation.isMuted -> palette.accentOrange
                    else -> palette.inkFaint
                }
            )
        }

        // Anchored under the text, where the finger that opened it is not in the way.
        Box(modifier = Modifier.align(Alignment.BottomStart).padding(start = NetworkRowDividerInset)) {
            PaperDropdownMenu(
                expanded = showsMenu,
                onDismissRequest = { showsMenu = false },
                actions = menu.map { PaperMenuAction(it.label, it.icon, it.isDestructive, onClick = it.run) }
            )
        }
    }
}

/** A red wash, as on the radar's rows. Opaque, because a swipe action lies behind the row. */
private fun alertRowColor(palette: PaperPalette): Color =
    palette.accentRed.copy(alpha = if (palette.isDark) 0.14f else 0.08f).compositeOver(palette.card)

/** Pinned or muted. The row's description and menu say the same in words. */
@Composable
private fun StateGlyph(icon: ImageVector, isShown: Boolean) {
    PaperReveal(visible = isShown, style = PaperRevealStyle.Inline) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            modifier = Modifier.padding(start = 6.dp).size(13.dp),
            tint = LocalPaperPalette.current.inkFaint
        )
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
    if (conversation.latestReaction != null && conversation.latestMessageIsOutgoing) {
        return stringResource(R.string.conversation_you_reacted, conversation.latestReaction)
    }
    val text = when {
        conversation.latestReaction != null ->
            stringResource(R.string.reaction_preview, conversation.latestReaction)
        conversation.latestMessageType == BitchatMessageType.Image ->
            stringResource(R.string.reply_preview_photo)
        conversation.latestMessageType == BitchatMessageType.Audio ->
            stringResource(R.string.reply_preview_voice)
        conversation.latestMessageType == BitchatMessageType.Video ->
            stringResource(R.string.reply_preview_video)
        conversation.latestMessageType == BitchatMessageType.File ->
            conversation.latestMessagePreview.ifBlank { stringResource(R.string.reply_preview_file) }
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
    val palette = LocalPaperPalette.current
    return when {
        conversation.group != null ->
            colorForPeer(PeerIdentity.mesh(conversation.conversationID), palette)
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
