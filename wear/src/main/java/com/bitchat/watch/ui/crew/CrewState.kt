package com.bitchat.watch.ui.crew

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import com.bitchat.android.groups.BitchatGroup
import com.bitchat.android.groups.crew.CrewCheckInOutcome
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.groups.crew.CrewShare
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.watch.groups.WearGroupRuntime
import kotlinx.coroutines.delay

/** What the crew radar shows: pins of current members only, already pruned for [nowMs]. */
@Immutable
internal data class CrewState(
    val myFingerprint: String,
    val myNickname: String,
    val pins: List<CrewMemberPin>,
    val nowMs: Long,
    /** Our live location share with this group, or null when we do not share. */
    val share: CrewShare?,
    val shareHealth: CrewShareHealth,
    /** The duration picked for sharing; the running share's while sharing. */
    val duration: CrewShareDuration,
    /** Whether we show our own position on the radar without sharing it. */
    val showsPosition: Boolean,
    /** Our position read on this watch only, while [showsPosition]. Never sent. */
    val localPosition: CrewLocationBeacon?,
    /** What keeps sharing or [showsPosition] from working, while either is wanted. */
    val blocker: CrewLocationBlocker?,
    val hasCompass: Boolean,
    /** Whether the radar turns with the watch rather than keeping north up. */
    val followsWatch: Boolean,
    val lastCheckIn: CrewCheckInOutcome?,
    /** Whether this crew may find us through the phones around us. */
    val isFindable: Boolean = false
) {
    val isSharing: Boolean get() = share != null

    /** Whether we are, or are about to be, on the radar ourselves. */
    val wantsPosition: Boolean get() = isSharing || showsPosition

    /** What the radar is centered on, and so what distances are measured from. */
    val center: CrewRadarCenter? = CrewRadarCenter.choose(myFingerprint, pins, localPosition)

    val others: List<CrewMemberPin> = pins.filter { it.fingerprint != myFingerprint }

    /** Everyone who asked for help and still does, the latest first. */
    val alerts: List<CrewMemberPin> = CrewRadarStore.urgent(pins, myFingerprint)
}

/** What the user can do on the crew radar. */
@Immutable
internal class CrewActions(
    val onSharingChange: (Boolean) -> Unit = {},
    /** While sharing, picking a duration starts it again from now. */
    val onDurationChange: (CrewShareDuration) -> Unit = {},
    val onShowsPositionChange: (Boolean) -> Unit = {},
    val onResolveBlocker: () -> Unit = {},
    val onFollowsWatchChange: (Boolean) -> Unit = {},
    /** Need help is confirmed by the caller before it is sent. */
    val onCheckIn: (CrewCheckInStatus) -> Unit = {},
    /** SOS, already confirmed by holding its button. */
    val onSosHeld: () -> Unit = {},
    /** SOS asked for without holding, as by a screen reader: to be confirmed. */
    val onSosClick: () -> Unit = {},
    val onFindableChange: (Boolean) -> Unit = {}
)

/** The pins of [group] that count now, the most recently updated first. */
@Composable
internal fun rememberCrewPins(runtime: WearGroupRuntime, group: BitchatGroup, nowMs: Long): List<CrewMemberPin> {
    val allPins by runtime.crewPins.collectAsState()
    val members = remember(group) { group.members.mapTo(HashSet()) { it.fingerprint } }
    val stored = allPins[group.peerID]
    return remember(stored, nowMs, members) {
        CrewRadarStore.byRecency(stored).mapNotNull { it.pruned(nowMs) }.filter { it.fingerprint in members }
    }
}

/** The current time, advancing while shown so that ages and expiries stay true. */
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
