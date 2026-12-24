package com.bitchat.android.ui.crew

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The sheet's content, without any state of its own. [heading] is where the phone points, read
 * only while drawing so that turning the phone does not recompose the list.
 *
 * The items ease their own heights, so that what is below them follows. `animateItem()` would lag
 * behind them, and gaps are inside the items to ease along.
 */
internal fun LazyListScope.crewRadarItems(
    state: CrewRadarState,
    center: CrewRadarCenter?,
    actions: CrewRadarActions,
    heading: () -> Float
) {
    // Directions need our own position; without it, the radar shows the crew around one another.
    val reference = (center as? CrewRadarCenter.Self)?.location
    val others = state.pins.filter { it.fingerprint != state.myFingerprint }
    // A member alone at the center draws no radar, so the roster measures nothing from them.
    val rosterCenter = center.takeIf { center !is CrewRadarCenter.Member ||
        others.any { it.location != null && it.fingerprint != center.pin.fingerprint } }

    // Always there, with or without alerts: a list at its top holds on to it and so shows an alert
    // that arrives, while one scrolled further down stays put, so that nothing moves under a finger.
    item(key = "alerts") {
        PaperRevealEach(
            items = CrewRadarStore.urgent(state.pins, state.myFingerprint),
            itemKey = { it.fingerprint },
            container = { cards -> Column(modifier = Modifier.fillMaxWidth()) { cards() } }
        ) { pin ->
            Box(modifier = Modifier.padding(bottom = CrewItemGap)) {
                CrewAlertCard(
                    pin,
                    reference,
                    state.nowMs,
                    heading,
                    onShowPosition = { actions.onShowsPositionChange(true) }.takeUnless {
                        state.isSharing || state.showsPosition
                    },
                    blocker = if (state.isSharing) state.blocker else state.positionBlocker,
                    onResolveBlocker =
                        if (state.isSharing) actions.onResolveShareBlocker else actions.onResolvePositionBlocker
                )
            }
        }
    }
    // Right under the alerts, so that sharing is always one tap from being turned off.
    item(key = "share") {
        CrewShareControl(state, actions)
    }
    item(key = "radar") {
        PaperCard(modifier = Modifier.padding(top = CrewItemGap).fillMaxWidth()) {
            CrewRadarSection(state, center, others, actions, heading)
            // Sharing shows us as well, and without anyone else there is nothing to measure to.
            PaperReveal(
                state.takeIf { !it.isSharing && (it.showsPosition || others.any { pin -> pin.location != null }) }
            ) { shown ->
                CrewPositionControl(shown, actions)
            }
        }
    }
    item(key = "crew") {
        Column(modifier = Modifier.padding(top = PaperSpacing.Group)) {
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
                PaperReveal(visible = others.isNotEmpty()) { PaperDivider() }
                PaperRevealRows(
                    // With what they are measured from, so that a row on its way out keeps what it said.
                    items = crewRosterOrder(others, rosterCenter).map { it to rosterCenter },
                    itemKey = { (pin, _) -> pin.fingerprint },
                    dividerInset = CrewMemberDividerInset
                ) { (pin, measuredFrom) ->
                    CrewMemberRow(pin, measuredFrom, state.nowMs, heading)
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
        PrivacyFooter(modifier = Modifier.padding(top = CrewItemGap))
    }
}

/** Between the cards of the sheet. */
private val CrewItemGap = 12.dp

@Composable
private fun PrivacyFooter(modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = modifier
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
