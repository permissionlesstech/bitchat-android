package com.bitchat.android.ui.walkie

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoiceScope
import com.bitchat.android.features.walkie.WalkieReadiness
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.features.walkie.channelKey
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer

/** Who is around and talking, how they can be reached, and which groups we are in. */
@Immutable
internal data class WalkieSurroundings(
    val talkers: List<LiveTalker>,
    val connectedPeers: List<String>,
    val sessionStates: Map<String, String>,
    val nicknames: Map<String, String>,
    val isNostrConnected: Boolean,
    val groups: List<BitchatGroup>
)

@Composable
internal fun collectWalkieSurroundings(viewModel: ChatViewModel, liveVoice: LiveVoiceManager): WalkieSurroundings {
    val talkers by liveVoice.activeTalkers.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val sessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val nicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val isNostrConnected by viewModel.isNostrConnected.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    return WalkieSurroundings(talkers, connectedPeers, sessionStates, nicknames, isNostrConnected, groups)
}

@Composable
internal fun rememberWalkieChannels(
    target: WalkieTarget,
    around: WalkieSurroundings,
    viewModel: ChatViewModel
): List<WalkieTarget> = remember(target, around.connectedPeers, around.nicknames, around.groups) {
    WalkieTalkieRules.channels(
        selected = target,
        connectedPeerIDs = around.connectedPeers,
        myPeerID = viewModel.myPeerID,
        nicknames = around.nicknames,
        groups = around.groups.map { WalkieTarget.Group(it.peerID, it.name) }
    )
}

/** Someone heard on the tuned channel right now. */
@Immutable
internal data class WalkieTalker(val peerID: String, val label: String, val color: Color)

/** What a hold on the tuned channel would do, and who is heard on it. */
@Immutable
internal data class WalkieChannelStatus(
    val readiness: WalkieReadiness,
    val nearbyCount: Int,
    /** On `#mesh` with no one in range. */
    val alone: Boolean,
    val talker: WalkieTalker?
)

@Composable
internal fun walkieChannelStatus(
    channel: WalkieTarget,
    around: WalkieSurroundings,
    liveVoiceEnabled: Boolean,
    viewModel: ChatViewModel
): WalkieChannelStatus {
    val connectedPeers = around.connectedPeers
    val sessionStates = around.sessionStates
    val canStreamLive = remember(channel.channelKey, connectedPeers, sessionStates, around.groups) {
        viewModel.canStreamLiveVoice(channel.peerIDOrNull)
    }
    val canReachInternet = remember(
        channel.channelKey,
        connectedPeers,
        sessionStates,
        around.groups,
        around.isNostrConnected
    ) {
        (channel as? WalkieTarget.Group)?.let { viewModel.canReachWalkieOverInternet(it.conversationID) } == true
    }
    val nearbyCount = connectedPeers.count { it != viewModel.myPeerID }
    val palette = LocalPaperPalette.current
    return WalkieChannelStatus(
        readiness = WalkieTalkieRules.readiness(liveVoiceEnabled, canStreamLive, canReachInternet),
        nearbyCount = nearbyCount,
        alone = nearbyCount == 0 && channel is WalkieTarget.PublicMesh,
        talker = WalkieTalkieRules.talkerFor(channel, around.talkers)?.let {
            WalkieTalker(
                peerID = it.peerID,
                label = (channel as? WalkieTarget.Direct)?.displayName ?: it.nickname,
                color = colorForPeer(PeerIdentity.mesh(it.peerID), palette)
            )
        }
    )
}

/** While a group is tuned: readies its live voice, and closes the walkie-talkie when we leave it. */
@Composable
internal fun TunedGroupEffects(
    channel: WalkieTarget,
    around: WalkieSurroundings,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
    // Leaving a group must not retune to the next channel, which would send a hold meant for the
    // group to someone else.
    val tunedGroupID = (channel as? WalkieTarget.Group)?.conversationID
    if (tunedGroupID != null) {
        val isMember = around.groups.any { it.peerID == tunedGroupID }
        var wasMember by remember(tunedGroupID) { mutableStateOf(isMember) }
        LaunchedEffect(tunedGroupID, isMember) {
            if (wasMember && !isMember) onDismiss() else wasMember = isMember
        }
        LaunchedEffect(tunedGroupID, around.connectedPeers) {
            viewModel.prepareGroupLiveVoice(tunedGroupID)
        }
    }
}

/** Only the tuned channel plays aloud while the walkie-talkie is open. */
@Composable
internal fun PlayOnlyTunedChannel(channel: WalkieTarget, liveVoice: LiveVoiceManager) {
    LaunchedEffect(channel.channelKey) {
        when (channel) {
            WalkieTarget.PublicMesh -> liveVoice.tuneWalkie(LiveVoiceScope.PUBLIC_MESH, null)
            is WalkieTarget.Direct -> liveVoice.tuneWalkie(LiveVoiceScope.DIRECT_MESSAGE, channel.meshPeerID)
            is WalkieTarget.Group -> liveVoice.tuneWalkie(LiveVoiceScope.GROUP, channel.conversationID)
        }
    }
    DisposableEffect(liveVoice) {
        onDispose { liveVoice.clearWalkieTuning() }
    }
}
