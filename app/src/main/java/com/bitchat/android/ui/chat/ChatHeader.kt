package com.bitchat.android.ui.chat

import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.AnimatedCount
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.QuickTapSlop
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.people.OwnAvatar
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState
import com.bitchat.android.util.RtlBidiHelper

@Composable
fun ChatHeaderContent(
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    onBackClick: () -> Unit,
    onMessagesClick: () -> Unit,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onLocationChannelsClick: () -> Unit
) {
    PaperSwap(currentChannel) { channel ->
        if (channel != null) {
            ChannelHeader(
                channel = channel,
                onBackClick = onBackClick,
                onTitleClick = onMessagesClick
            )
        } else {
            MainHeader(
                nickname = nickname,
                onProfileClick = onProfileClick,
                avatarTaps = avatarTaps,
                onMessagesClick = onMessagesClick,
                onLocationChannelsClick = onLocationChannelsClick,
                viewModel = viewModel
            )
        }
    }
}

@Composable
private fun ChannelHeader(
    channel: String,
    onBackClick: () -> Unit,
    onTitleClick: () -> Unit
) {
    // Classic #channels open full screen like private chats, so they use a leading BackButton.
    ConversationHeader(
        navigation = { BackButton(onClick = onBackClick, modifier = Modifier.padding(end = 2.dp)) },
        leading = { HeaderGlyph(R.drawable.ic_spec_chat_bubbles, LocalPaperPalette.current.ink) },
        title = RtlBidiHelper.isolateLtr("#${channel.removePrefix("#")}"),
        onTitleClick = onTitleClick,
        onTitleClickLabel = stringResource(R.string.messages_title)
    )
}

/**
 * Where you are and who wrote to you: your avatar, the current channel with its people count, and
 * your messages. The avatar opens the profile at once; two more quick taps on the same spot start
 * the emergency wipe ([QuickTaps]).
 */
@Composable
private fun MainHeader(
    nickname: String,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onMessagesClick: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    viewModel: ChatViewModel
) {
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val unreadChannelMessages by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ChatHeaderHeight)
            .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AvatarButton(nickname = nickname, taps = avatarTaps, onClick = onProfileClick)
        // The channel is measured last, so its name yields before the messages button moves.
        Box(modifier = Modifier.weight(1f)) {
            ChannelButton(viewModel = viewModel, onClick = onLocationChannelsClick)
        }
        MessagesButton(
            mark = messagesMark(conversations, joinedChannels, unreadChannelMessages),
            onClick = onMessagesClick
        )
    }
}

@Composable
private fun AvatarButton(nickname: String, taps: QuickTaps, onClick: () -> Unit) {
    val label = stringResource(R.string.profile_title)
    val slop = with(LocalDensity.current) { QuickTapSlop.toPx() }
    // A plain holder: where the button is only matters once it is tapped.
    val spot = remember { arrayOf(Rect.Zero) }
    Box(
        modifier = Modifier
            .size(HeaderTapTarget)
            .onGloballyPositioned { spot[0] = it.boundsInRoot() }
            .pressScaleClickable(
                onClick = {
                    taps.start(spot[0].inflate(slop), SystemClock.uptimeMillis())
                    onClick()
                },
                role = Role.Button
            )
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center
    ) {
        OwnAvatar(name = nickname, size = 32.dp)
    }
}

/** The current channel and how many people are in it. Opens the list of channels. */
@Composable
private fun ChannelButton(viewModel: ChatViewModel, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val selectedChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()

    val geohash = (selectedChannel as? com.bitchat.android.geohash.ChannelID.Location)?.channel?.geohash
    val peopleCount = if (geohash != null) {
        geohashPeople.size
    } else {
        connectedPeers.count { it != viewModel.myPeerID }
    }
    val bridgedCount = if (geohash != null) 0 else bridgeUiState.participants.size
    val peopleTint by animatePaperColorAsState(
        targetValue = if (peopleCount > 0) palette.accentGreen else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "peopleTint"
    )

    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        modifier = Modifier
            .clip(HeaderClusterShape)
            .pressScaleClickable(
                onClick = onClick,
                onClickLabel = stringResource(R.string.cd_open_location_channels),
                role = Role.Button
            )
            .height(HeaderTapTarget)
            .padding(horizontal = 6.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.weight(1f, fill = false)
        ) {
            PaperSwap(
                state = geohash,
                modifier = Modifier.weight(1f, fill = false),
                alignment = Alignment.CenterStart
            ) { shown -> ChannelName(shown) }
            // Right after the name, as in Place Feed: there are others to choose from.
            Icon(
                imageVector = PaperIcons.ChevronDown,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(18.dp)
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(
                painter = painterResource(R.drawable.ic_spec_people),
                contentDescription = stringResource(
                    if (geohash != null) R.string.cd_geohash_participants else R.string.cd_connected_peers
                ),
                modifier = Modifier.padding(end = 5.dp).size(16.dp),
                tint = peopleTint
            )
            AnimatedCount(count = peopleCount, style = HeaderCountStyle, color = peopleTint)
            PaperReveal(bridgedCount.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
                Row(
                    modifier = Modifier.padding(start = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = PaperIcons.Mesh,
                        contentDescription = stringResource(R.string.cd_bridged_peers, count),
                        modifier = Modifier.size(15.dp),
                        tint = palette.accentPurple
                    )
                    AnimatedCount(count = count, style = HeaderCountStyle, color = palette.accentPurple)
                }
            }
        }
    }
}

/** The mark and name of a location channel, or of the mesh where [geohash] is null. */
@Composable
private fun ChannelName(geohash: String?) {
    val palette = LocalPaperPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (geohash != null) {
            // Location channels run over the internet, so their globe carries the state of Tor.
            val torVisual = rememberTorConnectionVisual(normal = palette.ink)
            TorAwareHeaderIcon(
                painter = painterResource(R.drawable.ic_spec_globe),
                tint = torVisual.tint,
                isProgress = torVisual.isProgress,
                contentDescription = null
            )
        } else {
            Icon(
                imageVector = PaperIcons.Mesh,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.accentGreen
            )
        }
        Text(
            text = if (geohash != null) "#$geohash" else stringResource(R.string.section_nearby),
            style = if (geohash != null) HeaderGeohashStyle else HeaderTitleStyle,
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
    }
}
