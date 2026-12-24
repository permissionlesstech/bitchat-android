package com.bitchat.android.ui.crew

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewGeo
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.groups.crew.CrewRelativeVector
import kotlinx.coroutines.delay

/**
 * Everyone else in [group] who asked for help and still does, the latest first. For the group's
 * chat, which shows it without the radar open.
 */
@Composable
internal fun rememberCrewAlerts(group: BitchatGroup, myFingerprint: String): List<CrewMemberPin> {
    val storedPins by rememberCrew(group).pins.collectAsStateWithLifecycle()
    val pins = rememberCurrentCrewPins(storedPins, group, rememberCrewClock())
    return remember(pins, myFingerprint) { CrewRadarStore.urgent(pins, myFingerprint) }
}

@Composable
internal fun rememberCrew(group: BitchatGroup): CrewRadarViewModel {
    val application = LocalContext.current.applicationContext as Application
    return viewModel(key = "crew-radar-${group.peerID}") { CrewRadarViewModel(application, group.peerID) }
}

/** The pins that still count at [nowMs], of those who still are members of [group]. */
@Composable
internal fun rememberCurrentCrewPins(
    storedPins: List<CrewMemberPin>,
    group: BitchatGroup,
    nowMs: Long
): List<CrewMemberPin> {
    val members = remember(group) { group.members.mapTo(HashSet()) { it.fingerprint } }
    return remember(storedPins, nowMs, members) {
        storedPins.mapNotNull { it.pruned(nowMs) }.filter { it.fingerprint in members }
    }
}

internal fun CrewRadarCenter.vectorTo(location: CrewLocationBeacon): CrewRelativeVector =
    CrewGeo.relativeVector(latitude, longitude, location.latitude, location.longitude)

/** The current time, advancing while the sheet is shown so that ages and expiries stay true. */
@Composable
internal fun rememberCrewClock(): Long {
    val nowMs by produceState(System.currentTimeMillis()) {
        while (true) {
            delay(CLOCK_TICK_MS)
            value = System.currentTimeMillis()
        }
    }
    return nowMs
}

private const val CLOCK_TICK_MS = 5_000L
