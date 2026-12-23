package com.bitchat.android.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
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
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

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
    onDismiss: () -> Unit,
    /** Called once this page has gone, whichever way. */
    onLeft: () -> Unit,
    onVerify: () -> Unit
) {
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(peerID) { onDispose { currentOnLeft() } }

    if (GroupIds.isGroup(peerID)) {
        val groups by viewModel.groups.collectAsStateWithLifecycle()
        val group = remember(peerID, groups) { groups.firstOrNull { it.peerID == peerID } }
        if (group != null) {
            GroupInfoPage(group = group, viewModel = viewModel, onDismiss = onDismiss)
        } else {
            // Groups are still loading, just after a restart.
            OverviewPage(title = R.string.group_info, onDismiss = onDismiss) {}
        }
    } else {
        PersonInfoPage(peerID = peerID, viewModel = viewModel, onDismiss = onDismiss, onVerify = onVerify)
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

@Composable
private fun PersonInfoPage(
    peerID: String,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onVerify: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val person = rememberConversationPerson(peerID, viewModel)
    val mutedIDs by viewModel.mutedConversationIDs.collectAsStateWithLifecycle()
    val isMuted = remember(peerID, mutedIDs) { viewModel.isConversationMuted(peerID) }
    // False for people whose app does not know BitChat's favorites, or whom we know only by a Nostr key.
    val canFavorite = !person.isStandardNostrContact && viewModel.canFavorite(peerID)
    var asksToBlock by remember { mutableStateOf(false) }

    OverviewPage(title = R.string.profile_title, onDismiss = onDismiss) {
        item {
            OverviewHero(
                name = person.title,
                // Being off the mesh says nothing about someone who was never on it.
                caption = if (person.isNostrPeer) null else reachabilityDescription(
                    isConnected = person.isConnected,
                    isReachableOverNostr = person.isReachedOverNostr,
                    isWifiAware = person.isWifiAware,
                    isDirect = person.isDirect
                )
            ) {
                ConversationPersonAvatar(
                    person = person,
                    size = OverviewAvatarSize,
                    // The caption and the rows below say all of it.
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        }
        item {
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
                    PaperDivider(startInset = PaperRowIconInset)
                }
                if (canFavorite) {
                    PaperToggleRow(
                        title = stringResource(R.string.cd_favorite),
                        icon = PaperIcons.Star,
                        checked = person.isFavorite,
                        onCheckedChange = { viewModel.toggleFavorite(peerID) }
                    )
                    PaperDivider(startInset = PaperRowIconInset)
                }
                PaperToggleRow(
                    title = stringResource(R.string.person_mute),
                    icon = PaperIcons.BellOff,
                    checked = isMuted,
                    onCheckedChange = { viewModel.toggleConversationMuted(peerID) }
                )
            }
        }
        // Not while we know no identity to block.
        if (viewModel.canBlock(peerID)) item {
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                PaperRow(
                    title = stringResource(R.string.person_block),
                    titleColor = palette.accentRed,
                    leading = { PaperRowIcon(icon = PaperIcons.Ban, tint = palette.accentRed) },
                    onClick = { asksToBlock = true }
                )
            }
        }
    }

    if (asksToBlock) {
        ConfirmationDialog(
            title = stringResource(R.string.person_block_title, person.title),
            text = stringResource(R.string.person_block_text),
            confirm = R.string.person_block,
            // Blocking closes the chat, and this page with it.
            onConfirm = { viewModel.blockConversation(peerID) },
            onDismiss = { asksToBlock = false }
        )
    }
}
