package com.bitchat.android.ui.chat

import android.os.SystemClock
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.QuickTapSlop
import com.bitchat.android.core.ui.component.button.QuickTaps
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.people.OwnAvatar
import com.bitchat.android.ui.placefeed.PlaceSubtitle
import com.bitchat.android.ui.placefeed.placeOf
import com.bitchat.android.ui.theme.LocalPaperPalette

@Composable
fun ChatHeaderContent(
    currentChannel: String?,
    nickname: String,
    viewModel: ChatViewModel,
    onBackClick: () -> Unit,
    onMessagesClick: () -> Unit,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onLocationChannelsClick: () -> Unit,
    onPeopleClick: () -> Unit
) {
    PaperSwap(currentChannel) { channel ->
        if (channel != null) {
            ChannelHeader(
                channel = channel,
                onBackClick = onBackClick,
                onMessagesClick = onMessagesClick,
                viewModel = viewModel
            )
        } else {
            MainHeader(
                nickname = nickname,
                onProfileClick = onProfileClick,
                avatarTaps = avatarTaps,
                onMessagesClick = onMessagesClick,
                onLocationChannelsClick = onLocationChannelsClick,
                onPeopleClick = onPeopleClick,
                viewModel = viewModel
            )
        }
    }
}

@Composable
private fun ChannelHeader(
    channel: String,
    onBackClick: () -> Unit,
    onMessagesClick: () -> Unit,
    viewModel: ChatViewModel
) {
    // Classic #channels open full screen like private chats, so they use a leading BackButton.
    ConversationHeader(
        navigation = { BackButton(onClick = onBackClick, modifier = Modifier.padding(end = 2.dp)) },
        leading = {
            Icon(
                imageVector = PaperIcons.Hash,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = LocalPaperPalette.current.ink
            )
        },
        hasLeadingGlyph = true,
        // The mark in front of it is its `#`.
        title = channel.removePrefix("#"),
        actions = {
            PaperIsland { MessagesAction(mark = rememberMessagesMark(viewModel), onClick = onMessagesClick) }
        }
    )
}

/**
 * Where you are, who is there and who wrote to you: your avatar, the current channel, and an island
 * with the people and your messages. The avatar opens the profile at once; two more quick taps on
 * the same spot start the emergency wipe ([QuickTaps]).
 */
@Composable
private fun MainHeader(
    nickname: String,
    onProfileClick: () -> Unit,
    avatarTaps: QuickTaps,
    onMessagesClick: () -> Unit,
    onLocationChannelsClick: () -> Unit,
    onPeopleClick: () -> Unit,
    viewModel: ChatViewModel
) {
    val selectedChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val place = rememberPlace(selectedChannel)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            // Taller only where large text needs it for the place under the geohash.
            .heightIn(min = ChatHeaderHeight)
            .padding(start = HeaderInsetStart, end = HeaderInsetEnd),
        verticalAlignment = Alignment.CenterVertically
    ) {
        AvatarButton(nickname = nickname, taps = avatarTaps, onClick = onProfileClick)
        // The channel is measured last, so its name yields before the island moves.
        Box(modifier = Modifier.weight(1f)) {
            ChannelButton(place = place, onClick = onLocationChannelsClick)
        }
        HeaderIsland(
            people = rememberHeaderPeople(viewModel, isLocationChannel = place != null),
            mark = rememberMessagesMark(viewModel),
            onPeopleClick = onPeopleClick,
            onMessagesClick = onMessagesClick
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

/** The place behind [channel], with its name if that is known. Null for the mesh. */
@Composable
private fun rememberPlace(channel: ChannelID?): PlaceFeedTarget? {
    val context = LocalContext.current
    val locationManager = remember(context) { LocationChannelManager.getInstance(context) }
    val locationNames by locationManager.locationNames.collectAsStateWithLifecycle()
    val bookmarkNames by remember(context) { GeohashBookmarksStore.getInstance(context) }
        .bookmarkNames.collectAsStateWithLifecycle()
    return remember(channel, locationNames, bookmarkNames) {
        (channel as? ChannelID.Location)?.let {
            placeOf(it.channel, locationManager, locationNames, bookmarkNames)
        }
    }
}

/** The current channel, the mesh where [place] is null. Opens the list of channels. */
@Composable
internal fun ChannelButton(place: PlaceFeedTarget?, onClick: () -> Unit) {
    Box(
        contentAlignment = Alignment.CenterStart,
        modifier = Modifier
            .clip(HeaderClusterShape)
            .pressScaleClickable(
                onClick = onClick,
                onClickLabel = stringResource(R.string.cd_open_location_channels),
                role = Role.Button
            )
            .heightIn(min = HeaderTapTarget)
            .padding(horizontal = HeaderTitleInset)
    ) {
        PaperSwap(
            state = place,
            alignment = Alignment.CenterStart,
            contentKey = { it?.geohash }
        ) { shown -> ChannelName(shown) }
    }
}

/** The mark and name of the mesh or of a location channel, whose [place] stands below it as in Place Feed. */
@Composable
private fun ChannelName(place: PlaceFeedTarget?) {
    val palette = LocalPaperPalette.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(HeaderGlyphGap)
    ) {
        if (place != null) {
            // Location channels run over the internet, so their globe carries the state of Tor.
            val torVisual = rememberTorConnectionVisual(normal = palette.ink)
            TorAwareHeaderIcon(
                imageVector = PaperIcons.Globe,
                tint = torVisual.tint,
                isProgress = torVisual.isProgress,
                contentDescription = null
            )
        } else {
            Icon(
                imageVector = PaperIcons.Mesh,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = palette.ink
            )
        }
        Column(modifier = Modifier.weight(1f, fill = false)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = if (place != null) "#${place.geohash}" else stringResource(R.string.section_nearby),
                    style = if (place != null) HeaderGeohashStyle else HeaderTitleStyle,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                // Right after the name, as in Place Feed: there are others to choose from.
                Icon(
                    imageVector = PaperIcons.ChevronDown,
                    contentDescription = null,
                    tint = palette.inkFaint,
                    modifier = Modifier.size(18.dp)
                )
            }
            // The name is looked up, so it can arrive while the channel is open.
            PaperReveal(place?.locationName?.takeIf { it.isNotBlank() }) { name -> PlaceSubtitle(name) }
        }
    }
}
