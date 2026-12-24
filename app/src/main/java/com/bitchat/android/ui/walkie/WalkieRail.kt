package com.bitchat.android.ui.walkie

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.walkie.WalkieReadiness
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.channelKey
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.colorForPeer

/** The channels to choose from, with a line under them about the one in the centre. */
@Composable
internal fun WalkieRail(
    channels: List<WalkieTarget>,
    selectedIndex: Int,
    target: WalkieTarget,
    /** The chip under the centre, which runs ahead of the tuned one while dragging. */
    focus: WalkieTarget,
    around: WalkieSurroundings,
    status: WalkieChannelStatus,
    viewModel: ChatViewModel,
    enabled: Boolean,
    haptics: WalkieHaptics,
    colors: WalkieDeckColors,
    onSelect: (Int) -> Unit,
    onFocus: (Int) -> Unit
) {
    val palette = LocalPaperPalette.current
    val nearbyLabel = stringResource(R.string.section_nearby)
    WalkieTuner(
        stations = tunerStations(channels, around.talkers, nearbyLabel, palette),
        selectedIndex = selectedIndex,
        enabled = enabled,
        // Its placeholders stand where the chips beside `#mesh` would be.
        searching = status.alone && channels.size == 1,
        haptics = haptics,
        colors = colors,
        onSelect = onSelect,
        onFocus = onFocus,
        modifier = Modifier
            .fillMaxWidth()
            .height(52.dp)
    )
    ChannelLine(
        name = focus.railLabel(nearbyLabel),
        color = focus.railColor(palette),
        isPrivate = focus != WalkieTarget.PublicMesh,
        detail = walkieChannelDetail(focus, around, status, viewModel),
        lamp = when {
            status.alone -> LinkLamp.SEARCHING
            status.readiness == WalkieReadiness.LIVE || status.readiness == WalkieReadiness.INTERNET -> LinkLamp.LIVE
            else -> LinkLamp.NOTE
        },
        // The chip already names the tuned channel; the name only appears while dragging,
        // previewing where the rail will land.
        showName = !status.alone && focus != target
    )
}

private fun WalkieTarget.railLabel(nearbyLabel: String): String = when (this) {
    WalkieTarget.PublicMesh -> nearbyLabel
    is WalkieTarget.Direct -> displayName
    is WalkieTarget.Group -> name
}

internal fun WalkieTarget.railColor(palette: PaperPalette): Color = when (this) {
    WalkieTarget.PublicMesh -> palette.action
    is WalkieTarget.Direct -> colorForPeer(PeerIdentity.mesh(meshPeerID), palette)
    is WalkieTarget.Group -> palette.action
}

/** The channels as the chips on the rail. */
private fun tunerStations(
    channels: List<WalkieTarget>,
    talkers: List<LiveTalker>,
    nearbyLabel: String,
    palette: PaperPalette
): List<TunerStation> = channels.map { c ->
    TunerStation(
        key = c.channelKey,
        label = c.railLabel(nearbyLabel),
        color = c.railColor(palette),
        live = WalkieTalkieRules.talkerFor(c, talkers) != null,
        isPrivate = c != WalkieTarget.PublicMesh
    )
}

/** Who would hear a hold on [focus], in words: how many are nearby, and online for a group. */
@Composable
private fun walkieChannelDetail(
    focus: WalkieTarget,
    around: WalkieSurroundings,
    status: WalkieChannelStatus,
    viewModel: ChatViewModel
): String = when (focus) {
    is WalkieTarget.Direct -> ""
    is WalkieTarget.Group -> {
        val connectedPeers = around.connectedPeers
        val sessionStates = around.sessionStates
        val meshCount = remember(focus.conversationID, connectedPeers, sessionStates, around.groups) {
            viewModel.groupLiveListenerCount(focus.conversationID)
        }
        val internetOnlyCount = remember(
            focus.conversationID,
            connectedPeers,
            sessionStates,
            around.groups,
            around.isNostrConnected
        ) {
            viewModel.groupInternetOnlyListenerCount(focus.conversationID)
        }
        when {
            meshCount > 0 && internetOnlyCount > 0 -> stringResource(
                R.string.walkie_nearby_and_online_count,
                meshCount,
                internetOnlyCount
            )
            meshCount == 0 && internetOnlyCount > 0 -> stringResource(
                R.string.walkie_online_count,
                internetOnlyCount
            )
            else -> stringResource(R.string.walkie_nearby_count, meshCount)
        }
    }
    WalkieTarget.PublicMesh ->
        if (status.alone) "" else stringResource(R.string.walkie_nearby_count, status.nearbyCount)
}
