package com.bitchat.android.ui.crew

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The way to the radar on the group's page, with what matters of it right now: someone asking for
 * help, then our own sharing, then how many others share. Reads no location.
 */
@Composable
internal fun CrewRadarRow(group: BitchatGroup, myFingerprint: String, onOpen: () -> Unit) {
    val palette = LocalPaperPalette.current
    val crew = rememberCrew(group)
    val storedPins by crew.pins.collectAsStateWithLifecycle()
    val share by crew.share.collectAsStateWithLifecycle()
    val shareHealth by crew.shareHealth.collectAsStateWithLifecycle()
    val nowMs = rememberCrewClock()
    val pins = rememberCurrentCrewPins(storedPins, group, nowMs)
    val alerts = remember(pins, myFingerprint) { CrewRadarStore.urgent(pins, myFingerprint) }
    val sharing = pins.count { it.location != null && it.fingerprint != myFingerprint }
    val (status, tint) = when {
        alerts.isNotEmpty() -> crewAlertText(alerts) to palette.accentRed
        share != null -> {
            val (text, isProblem) = crewShareStatus(share, shareHealth)
            when {
                isProblem -> text to palette.accentRed
                shareHealth == CrewShareHealth.LIVE ->
                    "$text · ${crewShareTimeLeft(requireNotNull(share), nowMs)}" to palette.accentGreen
                else -> text to null
            }
        }
        sharing > 0 -> pluralStringResource(R.plurals.crew_sharing_count, sharing, sharing) to palette.accentGreen
        else -> stringResource(R.string.crew_radar_no_pins) to null
    }
    PaperRow(
        title = stringResource(R.string.crew_radar_title),
        subtitle = status,
        subtitleDot = tint,
        subtitleColor = if (alerts.isEmpty()) palette.inkMuted else palette.accentRed,
        leading = { PaperRowIcon(icon = PaperIcons.Radar) },
        trailing = { RowChevron() },
        onClick = onOpen
    )
}
