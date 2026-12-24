package com.bitchat.android.ui.people

import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.TitledList
import com.bitchat.android.core.ui.rememberPressScale
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.onboarding.AccessPromptsViewModel
import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.groups.GroupInfoPage
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer

/** The avatar that opens an overview. */
internal val OverviewAvatarSize = 88.dp

/**
 * The overview behind the title of a private chat: the group with its members, or the person and
 * everything that can be decided about them.
 */
@Composable
internal fun ConversationInfoScreen(
    peerID: String,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    /** Called once this page has gone, whichever way. */
    onLeft: () -> Unit,
    onVerify: () -> Unit,
    /** Opens the chat with the person, or of a group. */
    onOpenChat: (conversationID: String) -> Unit,
    /** Opens the profile of a group member. */
    onOpenMember: (GroupMember) -> Unit,
    onOpenWalkieTalkie: (WalkieTarget) -> Unit,
    onShowSharedMedia: () -> Unit
) {
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(peerID) { onDispose { currentOnLeft() } }

    if (GroupIds.isGroup(peerID)) {
        val groups by viewModel.groups.collectAsStateWithLifecycle()
        val group = remember(peerID, groups) { groups.firstOrNull { it.peerID == peerID } }
        if (group != null) {
            GroupInfoPage(
                group = group,
                viewModel = viewModel,
                accessPrompts = accessPrompts,
                onDismiss = onDismiss,
                onOpenWalkieTalkie = onOpenWalkieTalkie,
                onOpenMember = onOpenMember,
                onShowSharedMedia = onShowSharedMedia
            )
        } else {
            // Groups are still loading, just after a restart.
            OverviewPage(title = R.string.group_info, onDismiss = onDismiss) {}
        }
    } else {
        PersonInfoPage(
            peerID = peerID,
            viewModel = viewModel,
            onDismiss = onDismiss,
            onVerify = onVerify,
            onOpenChat = onOpenChat,
            onOpenWalkieTalkie = onOpenWalkieTalkie,
            onShowSharedMedia = onShowSharedMedia
        )
    }
}

/** A full page with a way back, its title in the bar and [content] below. */
@Composable
internal fun OverviewPage(
    @StringRes title: Int,
    onDismiss: () -> Unit,
    content: LazyListScope.() -> Unit
) {
    BitchatScreenContainer(extendsBehindNavigationBar = true) {
        TitledList(title = title, onDismiss = onDismiss, content = content)
    }
}

/** Who or what an overview is about: a large avatar, the name, and a whispered line of state. */
@Composable
internal fun OverviewHero(
    name: String,
    caption: String?,
    modifier: Modifier = Modifier,
    avatar: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        avatar()
        Text(
            text = name,
            style = PaperType.title,
            color = palette.ink,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp)
        )
        if (caption != null) MonoLabel(text = caption)
    }
}

/** The round buttons under an [OverviewHero], centred however many there are. */
@Composable
internal fun OverviewActions(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.Center,
        content = content
    )
}

/** One thing to do with whom an overview is about: a round button over its [label]. */
@Composable
internal fun RowScope.OverviewAction(
    label: String,
    icon: ImageVector,
    onClick: () -> Unit
) {
    val interaction = remember { MutableInteractionSource() }
    OverviewActionButton(
        label = label,
        icon = icon,
        isOn = false,
        interaction = interaction,
        modifier = Modifier.clickable(
            interactionSource = interaction,
            indication = null,
            role = Role.Button,
            onClick = onClick
        )
    )
}

/** Mutes the notifications of a chat. Filled while they are muted. */
@Composable
internal fun RowScope.MuteAction(isMuted: Boolean, onToggle: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val label = stringResource(R.string.person_mute)
    OverviewActionButton(
        label = if (isMuted) stringResource(R.string.person_muted) else label,
        // The switch itself tells whether it is on.
        spokenLabel = label,
        icon = if (isMuted) PaperIcons.BellOff else PaperIcons.Bell,
        isOn = isMuted,
        interaction = interaction,
        modifier = Modifier.toggleable(
            value = isMuted,
            interactionSource = interaction,
            indication = null,
            role = Role.Switch,
            onValueChange = { onToggle() }
        )
    )
}

@Composable
private fun RowScope.OverviewActionButton(
    label: String,
    icon: ImageVector,
    isOn: Boolean,
    interaction: MutableInteractionSource,
    modifier: Modifier,
    spokenLabel: String = label
) {
    val palette = LocalPaperPalette.current
    val scale = rememberPressScale(interaction, pressedScale = 0.92f)
    Column(
        modifier = Modifier
            // Side by side at their full width, or narrower where that does not fit.
            .weight(1f, fill = false)
            .width(OverviewActionWidth * LocalDensity.current.fontScale.coerceAtLeast(1f))
            .then(modifier)
            .semantics { contentDescription = spokenLabel },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Box(
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                .size(52.dp)
                .paperCard(CircleShape, color = if (isOn) palette.action else null),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = if (isOn) palette.onAction else palette.ink,
                modifier = Modifier.size(22.dp)
            )
        }
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall.copy(
                // One long word, as in German, in large type.
                hyphens = Hyphens.Auto,
                lineBreak = LineBreak.Paragraph
            ),
            color = palette.inkMuted,
            textAlign = TextAlign.Center,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

private val OverviewActionWidth = 100.dp

@Composable
internal fun rememberIsMuted(conversationID: String, viewModel: ChatViewModel): Boolean {
    val mutedIDs by viewModel.mutedConversationIDs.collectAsStateWithLifecycle()
    return remember(conversationID, mutedIDs) { viewModel.isConversationMuted(conversationID) }
}

/** Whether live voice is on in the settings, which no page can change while it shows. */
@Composable
internal fun rememberIsLiveVoiceEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) { LiveVoicePreferences.isEnabled(context) }
}

/** The groups we share with someone, each of which opens its chat. */
@Composable
private fun CommonGroups(
    groups: List<BitchatGroup>,
    myFingerprint: String,
    onOpen: (BitchatGroup) -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperSectionHeader(stringResource(R.string.person_groups_in_common))
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        groups.forEachIndexed { index, group ->
            if (index > 0) PaperDivider(startInset = PaperSpacing.Card + PeerAvatarSize + 14.dp)
            PaperRow(
                title = group.name,
                subtitle = pluralStringResource(
                    R.plurals.group_member_count, group.members.size, group.members.size
                ),
                leading = {
                    Box(
                        modifier = Modifier.size(PeerAvatarSize).clearAndSetSemantics { },
                        contentAlignment = Alignment.Center
                    ) {
                        GroupAvatar(
                            name = group.name,
                            color = colorForPeer(PeerIdentity.mesh(group.peerID), palette),
                            members = remember(group.members, myFingerprint, palette) {
                                groupAvatarMembers(group.members, myFingerprint, palette)
                            }
                        )
                    }
                },
                trailing = { RowChevron() },
                onClick = { onOpen(group) }
            )
        }
    }
}

@Composable
private fun PersonInfoPage(
    peerID: String,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onVerify: () -> Unit,
    onOpenChat: (conversationID: String) -> Unit,
    onOpenWalkieTalkie: (WalkieTarget) -> Unit,
    onShowSharedMedia: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val person = rememberConversationPerson(peerID, viewModel)
    val isMuted = rememberIsMuted(peerID, viewModel)
    val isBlocked = rememberIsBlocked(peerID, viewModel)
    val isLiveVoiceEnabled = rememberIsLiveVoiceEnabled()
    val media = rememberSharedMedia(peerID, viewModel).orEmpty()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val commonGroups = remember(groups, person.fingerprint) {
        person.fingerprint?.let { fingerprint -> groups.filter { it.isMember(fingerprint) } }.orEmpty()
    }
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    // False for people whose app does not know BitChat's favorites, or whom we know only by a Nostr key.
    val canFavorite = !person.isStandardNostrContact && viewModel.canFavorite(peerID)
    var asksToBlock by remember { mutableStateOf(false) }

    OverviewPage(title = R.string.profile_title, onDismiss = onDismiss) {
        item {
            OverviewHero(
                name = person.title,
                caption = person.reachability
            ) {
                ConversationPersonAvatar(
                    person = person,
                    size = OverviewAvatarSize,
                    // The caption and the rows below say all of it.
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        }
        // Nobody we blocked can be written to, or make a sound.
        if (!isBlocked) item {
            OverviewActions {
                OverviewAction(
                    label = stringResource(R.string.person_message),
                    icon = PaperIcons.MessageCircle,
                    onClick = { onOpenChat(peerID) }
                )
                // Live voice does not run over Nostr.
                if (isLiveVoiceEnabled && person.isConnected && !person.isReachedOverNostr) {
                    OverviewAction(
                        label = stringResource(R.string.walkie_title),
                        icon = PaperIcons.Radio,
                        onClick = {
                            onOpenWalkieTalkie(
                                WalkieTarget.Direct(
                                    peerID = peerID,
                                    meshPeerID = person.meshPeerID ?: peerID,
                                    displayName = person.name
                                )
                            )
                        }
                    )
                }
                MuteAction(isMuted, onToggle = { viewModel.toggleConversationMuted(peerID) })
            }
        }
        // Someone met in a location channel has neither to offer.
        if (!person.isNostrPeer || canFavorite) item {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                // Only people with a mesh identity have a fingerprint to compare.
                if (!person.isNostrPeer) {
                    PaperRow(
                        title = stringResource(R.string.verify_title),
                        subtitle = if (person.isVerified || person.hasFailedSession) {
                            stringResource(
                                conversationSecurityLabel(
                                    person.isVerified,
                                    person.sessionState.takeUnless { person.isReachedOverNostr }
                                )
                            )
                        } else {
                            null
                        },
                        leading = {
                            PaperRowIcon(
                                icon = when {
                                    person.hasFailedSession -> PaperIcons.TriangleAlert
                                    person.isVerified -> PaperIcons.BadgeCheck
                                    else -> PaperIcons.ShieldCheck
                                },
                                tint = when {
                                    person.hasFailedSession -> palette.accentRed
                                    person.isVerified -> palette.accentGreen
                                    else -> palette.ink
                                }
                            )
                        },
                        trailing = { RowChevron() },
                        onClick = onVerify
                    )
                }
                if (!person.isNostrPeer && canFavorite) PaperDivider(startInset = PaperRowIconInset)
                if (canFavorite) {
                    PaperToggleRow(
                        title = stringResource(R.string.cd_favorite),
                        icon = PaperIcons.Star,
                        checked = person.isFavorite,
                        onCheckedChange = { viewModel.toggleFavorite(peerID) }
                    )
                }
            }
        }
        if (media.isNotEmpty()) {
            item { SharedMediaStrip(media, onShowAll = onShowSharedMedia) }
        }
        if (commonGroups.isNotEmpty()) {
            item { CommonGroups(commonGroups, myFingerprint, onOpen = { onOpenChat(it.peerID) }) }
        }
        // Not while we know no identity to block.
        if (viewModel.canBlock(peerID)) item {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                val tint = if (isBlocked) palette.ink else palette.accentRed
                PaperRow(
                    title = stringResource(if (isBlocked) R.string.person_unblock else R.string.person_block),
                    titleColor = tint,
                    leading = { PaperRowIcon(icon = PaperIcons.Ban, tint = tint) },
                    onClick = {
                        if (isBlocked) viewModel.unblockConversation(peerID) else asksToBlock = true
                    }
                )
            }
        }
    }

    if (asksToBlock) {
        ConfirmationDialog(
            title = stringResource(R.string.person_block_title, person.title),
            text = stringResource(R.string.person_block_text),
            confirm = R.string.person_block,
            // Blocking closes the chat if it is open, and this page with it.
            onConfirm = { viewModel.blockConversation(peerID) },
            onDismiss = { asksToBlock = false }
        )
    }
}
