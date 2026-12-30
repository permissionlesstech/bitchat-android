package com.bitchat.android.ui.chat

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.core.ui.component.sheet.headerFade
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.ui.crew.CrewAlertBar
import com.bitchat.android.ui.people.ConversationPerson
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The bar over a private chat: who it is with and what can be done about them, and under it a
 * second bar while someone in the group asks for help.
 *
 * Built from the same tokens as the main chat header rather than a TopAppBar, so moving between
 * the timeline and a conversation does not shift the bar's height, insets or type.
 */
@Composable
internal fun PrivateChatHeader(
    title: String,
    avatar: @Composable () -> Unit,
    /** The group this chat belongs to: null with one person, and while the groups still load. */
    group: BitchatGroup?,
    isGroupConversation: Boolean,
    person: ConversationPerson,
    crewAlerts: List<CrewMemberPin>,
    onDismiss: () -> Unit,
    onOpenInfo: () -> Unit,
    onOpenCrewRadar: () -> Unit,
    onOpenWalkieTalkie: () -> Unit,
    onVerifySecurity: () -> Unit,
    /** Gets the height of both bars, without the fade below them. */
    onHeightChange: (Dp) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val density = LocalDensity.current
    Column(
        modifier = modifier
            .headerFade(palette.paper)
            .onSizeChanged { onHeightChange(with(density) { it.height.toDp() }) }
    ) {
        // Still a surface: a tap beside the buttons must not reach a message behind them.
        Surface(color = Color.Transparent) {
            val isPage = LocalPresentation.current == Presentation.Page
            val dismiss = LocalSheetDismiss.current
            ConversationHeader(
                navigation = if (isPage) {
                    { BackButton(onClick = onDismiss, modifier = Modifier.padding(end = 2.dp)) }
                } else {
                    null
                },
                leading = avatar,
                title = title,
                subtitle = when {
                    group != null -> pluralStringResource(
                        R.plurals.group_member_count, group.members.size, group.members.size
                    )
                    isGroupConversation -> null
                    // The same words as on their profile.
                    else -> person.reachability
                },
                onTitleClick = onOpenInfo,
                onTitleClickLabel = stringResource(
                    if (isGroupConversation) R.string.group_info else R.string.profile_title
                )
            ) {
                // The close button of a sheet follows.
                val gap = Modifier.padding(end = if (isPage) 0.dp else 2.dp)
                PaperReveal(visible = group != null, style = PaperRevealStyle.Inline) {
                    GroupHeaderIsland(
                        isAlerting = crewAlerts.isNotEmpty(),
                        onWalkieTalkieClick = onOpenWalkieTalkie,
                        onCrewRadarClick = onOpenCrewRadar,
                        modifier = gap
                    )
                }
                // A chat is encrypted unless this says otherwise.
                PaperReveal(
                    visible = !isGroupConversation && person.hasFailedSession,
                    style = PaperRevealStyle.Inline
                ) {
                    FailedSessionAction(onClick = onVerifySecurity, modifier = gap)
                }

                if (!isPage) {
                    CloseButton(onClick = { dismiss?.invoke() ?: onDismiss() })
                }
            }
        }
        CrewAlertBar(alerts = crewAlerts, onOpen = onOpenCrewRadar)
    }
}

@Composable
private fun FailedSessionAction(onClick: () -> Unit, modifier: Modifier = Modifier) {
    ConversationHeaderAction(
        onClick = onClick,
        contentDescription = stringResource(R.string.cd_handshake_failed),
        modifier = modifier
    ) {
        Icon(
            imageVector = PaperIcons.LockOpen,
            contentDescription = null,
            modifier = Modifier.size(HeaderIconSize),
            tint = LocalPaperPalette.current.accentRed
        )
    }
}
