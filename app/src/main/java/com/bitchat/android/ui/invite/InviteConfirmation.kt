package com.bitchat.android.ui.invite

import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.groups.SecondaryText
import com.bitchat.android.ui.people.GroupAvatar
import com.bitchat.android.ui.people.OverviewAvatarSize
import com.bitchat.android.ui.people.OverviewHero
import com.bitchat.android.ui.people.PeerAvatar
import com.bitchat.android.ui.people.groupMemberColor
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.invite.FriendInvite
import com.bitchat.android.invite.GroupInvite
import com.bitchat.android.invite.InviteIdentity
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.util.RtlBidiHelper

/** Who invites to what, before anything happens. No link is accepted without this. */
@Composable
internal fun InviteConfirmation(
    invite: InviteIdentity,
    @StringRes errorRes: Int?,
    onAccept: () -> Unit,
    onCancel: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val inviter = RtlBidiHelper.isolateLtr("@${invite.nickname}")
    val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = PaperSpacing.Screen)
            .padding(top = 24.dp, bottom = 24.dp + navigationBar),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (invite) {
            is GroupInvite -> OverviewHero(
                name = invite.groupName,
                caption = stringResource(R.string.private_group)
            ) {
                GroupAvatar(
                    name = invite.groupName,
                    color = colorForPeer(PeerIdentity.mesh(invite.groupConversationID), palette),
                    size = OverviewAvatarSize,
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
            is FriendInvite -> OverviewHero(
                name = invite.nickname,
                caption = null
            ) {
                PeerAvatar(
                    name = invite.nickname,
                    color = groupMemberColor(invite.noiseFingerprint, palette),
                    size = OverviewAvatarSize,
                    modifier = Modifier.clearAndSetSemantics { }
                )
            }
        }
        SecondaryText(
            text = stringResource(
                if (invite is GroupInvite) R.string.group_invite_confirm else R.string.friend_invite_confirm,
                inviter
            ),
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = PaperSpacing.Group)
        )
        InviteError(errorRes)
        Column(
            modifier = Modifier.padding(top = PaperSpacing.Group),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            PaperButton(
                text = stringResource(R.string.cancel),
                onClick = onCancel,
                style = PaperButtonStyle.Secondary,
                modifier = Modifier.fillMaxWidth()
            )
            PaperButton(
                text = stringResource(
                    if (invite is GroupInvite) R.string.group_invite_accept else R.string.friend_invite_add
                ),
                onClick = onAccept,
                leadingIcon = if (invite is GroupInvite) PaperIcons.Check else PaperIcons.UserPlus,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** Why an invite was not accepted, read out when it appears. */
@Composable
internal fun InviteError(@StringRes errorRes: Int?) {
    val palette = LocalPaperPalette.current
    PaperReveal(errorRes) { shown ->
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 12.dp)
                .background(palette.sunken, PaperShapes.CardSmall)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = PaperIcons.CircleAlert,
                contentDescription = null,
                tint = palette.accentRed,
                modifier = Modifier.size(18.dp)
            )
            Text(
                text = stringResource(shown),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.ink,
                modifier = Modifier.weight(1f)
            )
        }
    }
}
