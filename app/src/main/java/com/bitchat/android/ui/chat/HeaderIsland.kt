package com.bitchat.android.ui.chat

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.AnimatedCount
import com.bitchat.android.core.ui.component.paper.IslandTarget
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.pressScaleClickable
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState

/** Who can read what is written in the current channel, without us. */
internal data class HeaderPeople(
    val here: Int,
    /** On another mesh, reached over the bridge. */
    val acrossTheBridge: Int = 0
) {
    val total: Int get() = here + acrossTheBridge
}

@Composable
internal fun rememberHeaderPeople(viewModel: ChatViewModel, isLocationChannel: Boolean): HeaderPeople {
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()
    return if (isLocationChannel) {
        HeaderPeople(here = geohashPeople.size)
    } else {
        HeaderPeople(
            here = connectedPeers.count { it != viewModel.myPeerID },
            acrossTheBridge = bridgeUiState.participants.size
        )
    }
}

/** The people of the current channel and our messages, side by side on one surface. */
@Composable
internal fun HeaderIsland(
    people: HeaderPeople,
    mark: MessagesMark,
    onPeopleClick: () -> Unit,
    onMessagesClick: () -> Unit
) {
    PaperIsland {
        PeopleAction(people = people, onClick = onPeopleClick)
        MessagesAction(mark = mark, onClick = onMessagesClick)
    }
}

/** The walkie-talkie and the crew radar of a group, side by side on one surface. */
@Composable
internal fun GroupHeaderIsland(
    /** Someone in the group asks for help. */
    isAlerting: Boolean,
    onWalkieTalkieClick: () -> Unit,
    onCrewRadarClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    PaperIsland(modifier) {
        PaperIslandAction(
            icon = PaperIcons.Radio,
            contentDescription = stringResource(R.string.cd_open_walkie),
            onClick = onWalkieTalkieClick
        )
        CrewRadarAction(isAlerting = isAlerting, onClick = onCrewRadarClick)
    }
}

/** Red with a dot while someone asks for help. */
@Composable
private fun CrewRadarAction(isAlerting: Boolean, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val description = stringResource(R.string.cd_crew_radar)
    val tint by animatePaperColorAsState(
        if (isAlerting) palette.accentRed else palette.ink,
        tween(BitchatMotion.STANDARD_MS),
        "crewRadarTint"
    )
    Box(
        modifier = Modifier
            .size(IslandTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        Box {
            Icon(
                imageVector = PaperIcons.Radar,
                contentDescription = null,
                modifier = Modifier.size(HeaderIconSize),
                tint = tint
            )
            PaperReveal(
                visible = isAlerting,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = 3.dp, y = (-3).dp),
                style = PaperRevealStyle.Overlay
            ) { PaperDot(color = palette.accentRed, size = 7.dp) }
        }
    }
}

/** How many people are here, and after a `+` in the colour of the bridge how many are across it. */
@Composable
private fun PeopleAction(people: HeaderPeople, onClick: () -> Unit) {
    val palette = LocalPaperPalette.current
    val tint by animatePaperColorAsState(
        targetValue = if (people.here > 0) palette.accentGreen else palette.inkFaint,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "peopleTint"
    )
    val count = pluralStringResource(R.plurals.people_count, people.total, people.total)
    val description = if (people.acrossTheBridge > 0) {
        "$count, ${stringResource(R.string.cd_bridged_peers, people.acrossTheBridge)}"
    } else {
        count
    }
    Row(
        modifier = Modifier
            .height(IslandTarget)
            .widthIn(min = IslandTarget)
            .pressScaleClickable(onClick = onClick, role = Role.Button)
            .clearAndSetSemantics { contentDescription = description }
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            imageVector = PaperIcons.Users,
            contentDescription = null,
            modifier = Modifier.size(HeaderIconSize),
            tint = tint
        )
        // The gap before the second count belongs to it, to come and go with it.
        Row(verticalAlignment = Alignment.CenterVertically) {
            AnimatedCount(count = people.here, style = HeaderCountStyle, color = tint)
            PaperReveal(
                people.acrossTheBridge.takeIf { it > 0 },
                style = PaperRevealStyle.Inline
            ) { count ->
                AnimatedCount(
                    count = count,
                    modifier = Modifier.padding(start = 6.dp),
                    style = HeaderCountStyle,
                    color = palette.accentPurple,
                    prefix = "+"
                )
            }
        }
    }
}
