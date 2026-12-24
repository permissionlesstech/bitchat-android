package com.bitchat.android.ui.crew

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The sheet's content, without any state of its own. [heading] is where the phone points, read
 * only while drawing so that turning the phone does not recompose the list.
 */
internal fun LazyListScope.crewRadarItems(
    state: CrewRadarState,
    center: CrewRadarCenter?,
    actions: CrewRadarActions,
    heading: () -> Float?
) {
    // Directions need our own position; without it, the radar shows the crew around one another.
    val reference = (center as? CrewRadarCenter.Self)?.location
    val turning = { if (state.followsPhone) heading() else null }
    val others = state.pins.filter { it.fingerprint != state.myFingerprint }
    // A member alone at the center draws no radar, so the roster measures nothing from them.
    val rosterCenter = center.takeIf { center !is CrewRadarCenter.Member ||
        others.any { it.location != null && it.fingerprint != center.pin.fingerprint } }

    CrewRadarStore.urgent(state.pins, state.myFingerprint).forEach { pin ->
        item(key = "alert-${pin.fingerprint}") {
            CrewAlertCard(
                pin,
                reference,
                state.nowMs,
                turning,
                onShowPosition = { actions.onShowsPositionChange(true) }.takeUnless {
                    state.isSharing || state.showsPosition
                },
                blocker = if (state.isSharing) state.blocker else state.positionBlocker,
                onResolveBlocker =
                    if (state.isSharing) actions.onResolveShareBlocker else actions.onResolvePositionBlocker
            )
        }
    }
    // Right under the alerts, so that sharing is always one tap from being turned off.
    item(key = "share") {
        CrewShareControl(state, actions)
    }
    item(key = "radar") {
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            CrewRadarSection(state, center, others, actions, turning)
            // Sharing shows us as well, and without anyone else there is nothing to measure to.
            if (!state.isSharing && (state.showsPosition || others.any { it.location != null })) {
                CrewPositionControl(state, actions)
            }
        }
    }
    item(key = "crew") {
        Column(modifier = Modifier.padding(top = PaperSpacing.Group - 12.dp)) {
            PaperSectionHeader(text = stringResource(R.string.crew_members))
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                CrewOwnRow(
                    nickname = state.myNickname,
                    pin = state.pins.firstOrNull { it.fingerprint == state.myFingerprint },
                    lastCheckIn = state.lastCheckIn,
                    nowMs = state.nowMs,
                    onCheckIn = actions.onCheckIn,
                    onSosHeld = actions.onSosHeld
                )
                crewRosterOrder(others, rosterCenter).forEachIndexed { index, pin ->
                    PaperDivider(startInset = if (index == 0) 0.dp else CrewMemberDividerInset)
                    CrewMemberRow(pin, rosterCenter, state.nowMs, turning)
                }
            }
            CrewNoteText(
                stringResource(
                    if (state.isSharing) R.string.crew_check_in_hint_with_pin
                    else R.string.crew_check_in_hint
                ),
                modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = PaperSpacing.Label)
            )
        }
    }
    item(key = "footer") {
        PrivacyFooter()
    }
}

@Composable
private fun PrivacyFooter() {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            PaperIcons.Lock,
            contentDescription = null,
            tint = palette.inkFaint,
            modifier = Modifier.size(13.dp)
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = stringResource(R.string.crew_privacy_footer),
            style = MaterialTheme.typography.bodySmall,
            color = palette.inkFaint
        )
    }
}
