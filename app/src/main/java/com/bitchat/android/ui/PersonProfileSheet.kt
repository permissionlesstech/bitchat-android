package com.bitchat.android.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The other side of a private chat, and everything that can be decided about them. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PersonProfileSheet(
    peerID: String,
    name: String,
    viewModel: ChatViewModel,
    /** False for people whose app does not know BitChat's favorites, or whom we know only by a Nostr key. */
    canFavorite: Boolean,
    /** False while we know no identity to block. */
    canBlock: Boolean,
    isFavorite: Boolean,
    isVerified: Boolean,
    sessionState: String?,
    avatar: @Composable () -> Unit,
    /** Null for people without a mesh identity to compare. */
    onVerify: (() -> Unit)?,
    onDismiss: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val mutedIDs by viewModel.mutedConversationIDs.collectAsStateWithLifecycle()
    val hasFailedSession = isFailedSession(sessionState)
    val isMuted = remember(peerID, mutedIDs) { viewModel.isConversationMuted(peerID) }
    var asksToBlock by remember { mutableStateOf(false) }

    BitchatBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = PaperSpacing.Screen)
                .padding(top = 12.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                avatar()
                Text(
                    text = name,
                    style = MaterialTheme.typography.titleLarge,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                if (onVerify != null) {
                    PaperRow(
                        title = stringResource(R.string.verify_title),
                        subtitle = if (isVerified || hasFailedSession) {
                            stringResource(conversationSecurityLabel(isVerified, sessionState))
                        } else {
                            null
                        },
                        leading = {
                            PaperRowIcon(
                                icon = when {
                                    hasFailedSession -> PaperIcons.TriangleAlert
                                    isVerified -> PaperIcons.BadgeCheck
                                    else -> PaperIcons.ShieldCheck
                                },
                                tint = when {
                                    hasFailedSession -> palette.accentRed
                                    isVerified -> palette.accentGreen
                                    else -> palette.ink
                                }
                            )
                        },
                        trailing = { RowChevron() },
                        onClick = {
                            onDismiss()
                            onVerify()
                        }
                    )
                    PaperDivider(startInset = PaperRowIconInset)
                }
                if (canFavorite) {
                    PaperToggleRow(
                        title = stringResource(R.string.cd_favorite),
                        icon = PaperIcons.Star,
                        checked = isFavorite,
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
            if (canBlock) PaperCard(modifier = Modifier.fillMaxWidth()) {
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
            title = stringResource(R.string.person_block_title, name),
            text = stringResource(R.string.person_block_text),
            confirm = R.string.person_block,
            onConfirm = {
                onDismiss()
                viewModel.blockConversation(peerID)
            },
            onDismiss = { asksToBlock = false }
        )
    }
}
