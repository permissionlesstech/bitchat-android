package com.bitchat.android.ui.invite

import com.bitchat.android.ui.groups.GroupSheet
import com.bitchat.android.ui.groups.SecondaryText
import com.bitchat.android.ui.verification.QrCard
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperEmptyIconSize
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.invite.GroupInvite
import com.bitchat.android.ui.placefeed.copyToClipboard
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay

/** An invite as it is shown and passed on. */
internal data class SharedInvite(
    /** Opens in the app of whoever scans it, without the internet. */
    val qrData: String,
    val link: String,
    /** The message around [link] for other apps. */
    val shareText: String
)

/** What an invite can be right now. */
internal sealed interface SharedInviteState {
    data object Loading : SharedInviteState

    /** Our keys are not there yet. */
    data object Unavailable : SharedInviteState
    data class Ready(val invite: SharedInvite) : SharedInviteState
}

/** The code of an invite and the ways to pass its link on. */
@Composable
internal fun InviteShareContent(
    state: SharedInviteState,
    explanation: String,
    /** Who or what the invite is for, under the code. */
    name: String,
    @StringRes qrTitle: Int,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Column(modifier = modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        SecondaryText(
            text = explanation,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(Modifier.height(PaperSpacing.Group))
        PaperSwap(state, alignment = Alignment.TopCenter) { shown ->
            when (shown) {
                is SharedInviteState.Ready -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    QrCard(data = shown.invite.qrData, nickname = name, titleRes = qrTitle)
                    Spacer(Modifier.height(20.dp))
                    Text(
                        text = name,
                        style = MaterialTheme.typography.headlineSmall,
                        color = palette.ink,
                        textAlign = TextAlign.Center
                    )
                    Spacer(Modifier.height(PaperSpacing.Group))
                    InviteActions(shown.invite)
                }
                else -> Column(
                    modifier = Modifier
                        .size(280.dp)
                        .background(palette.sunken, PaperShapes.Card)
                        .padding(horizontal = 24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    if (shown is SharedInviteState.Loading) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(20.dp),
                            color = palette.inkMuted,
                            trackColor = palette.sunken,
                            strokeWidth = 2.dp
                        )
                    } else {
                        PaperHeroIcon(PaperIcons.QrCode, tint = palette.inkFaint, size = PaperEmptyIconSize)
                        SecondaryText(
                            text = stringResource(R.string.friend_invite_error_identity_unavailable),
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InviteActions(invite: SharedInvite) {
    val context = LocalContext.current
    var isCopied by remember { mutableStateOf(false) }
    LaunchedEffect(isCopied) {
        if (isCopied) {
            delay(COPIED_MS)
            isCopied = false
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        PaperButton(
            text = stringResource(if (isCopied) R.string.place_feed_copied else R.string.friend_invite_copy),
            onClick = {
                copyToClipboard(context, "bitchat", invite.link)
                isCopied = true
            },
            style = PaperButtonStyle.Secondary,
            leadingIcon = if (isCopied) PaperIcons.Check else PaperIcons.Copy,
            modifier = Modifier.fillMaxWidth()
        )
        PaperButton(
            text = stringResource(R.string.friend_invite_share),
            onClick = { sharePlainText(context, invite.shareText) },
            leadingIcon = PaperIcons.Share,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** The invite to [group], from its page. */
@Composable
internal fun GroupInviteSheet(
    group: BitchatGroup,
    buildInvite: suspend (BitchatGroup) -> GroupInvite?,
    onDismiss: () -> Unit,
    /** False once we can add nobody, which is what the link would lead to. */
    isOpen: Boolean = true
) {
    val shareFormat = stringResource(R.string.group_invite_share_payload)
    // Only what the invite says about the group. Someone who joins meanwhile makes no new one.
    val state by produceState<SharedInviteState>(
        SharedInviteState.Loading, group.peerID, group.name, group.crewModeEnabled
    ) {
        value = buildInvite(group)?.let {
            SharedInviteState.Ready(
                SharedInvite(it.customSchemeUrl, it.universalUrl(), it.sharePayloadText(shareFormat))
            )
        } ?: SharedInviteState.Unavailable
    }
    GroupSheet(title = R.string.group_invite_link, onDismiss = onDismiss, isOpen = isOpen) {
        item {
            InviteShareContent(
                state = state,
                explanation = stringResource(
                    R.string.group_invite_explanation, stringResource(R.string.group_add_members)
                ),
                name = group.name,
                qrTitle = R.string.group_invite_qr_title
            )
        }
    }
}

private const val COPIED_MS = 2_000L
