package com.bitchat.android.ui.crew

import androidx.compose.runtime.Immutable
import com.bitchat.android.groups.crew.CrewCheckInOutcome
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewShare
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth

/** What the crew radar shows: pins of current members only, already pruned for [nowMs]. */
@Immutable
internal data class CrewRadarState(
    val groupName: String,
    val memberCount: Int,
    val myFingerprint: String,
    /** Our nickname in the group, whose letter stands on our avatar. */
    val myNickname: String = "",
    val pins: List<CrewMemberPin>,
    val nowMs: Long,
    /** Our live location share with this group, or null when we do not share. */
    val share: CrewShare?,
    val shareHealth: CrewShareHealth,
    /** The duration picked for sharing; the running share's while sharing. */
    val duration: CrewShareDuration,
    val lastCheckIn: CrewCheckInOutcome?,
    /** What keeps sharing from working, shown only while sharing is on or being turned on. */
    val blocker: CrewLocationBlocker,
    val hasCompass: Boolean,
    /** Whether the radar turns with the phone rather than keeping north up. */
    val followsPhone: Boolean,
    /** What keeps us off the radar while someone else is on it and we do not share. */
    val positionBlocker: CrewLocationBlocker = CrewLocationBlocker.NONE,
    /**
     * Our position read on this device only, while someone else is on the radar. Never sent; centers
     * the radar on us while we do not share.
     */
    val localPosition: CrewLocationBeacon? = null,
    /** Whether this crew may find us through the phones of others. */
    val isFindable: Boolean = false,
    /** Whether this phone does the same for members of other crews. */
    val helpsFind: Boolean = false,
    /** What keeps [helpsFind] from adding where this phone is. */
    val helpBlocker: CrewLocationBlocker = CrewLocationBlocker.NONE
) {
    val isSharing: Boolean get() = share != null

    /** What the radar is centered on, and so what distances are measured from. */
    val center: CrewRadarCenter? get() = CrewRadarCenter.choose(myFingerprint, pins, localPosition)
}

/** What the user can do on the crew radar. */
@Immutable
internal class CrewRadarActions(
    val onSharingChange: (Boolean) -> Unit,
    /** While sharing, picking a duration starts it again from now. */
    val onDurationChange: (CrewShareDuration) -> Unit,
    val onResolveShareBlocker: () -> Unit,
    val onResolvePositionBlocker: () -> Unit,
    /** Urgent statuses are confirmed by the caller before they are sent. */
    val onCheckIn: (CrewCheckInStatus) -> Unit,
    /** SOS, already confirmed by holding its button. */
    val onSosHeld: () -> Unit,
    val onFollowsPhoneChange: (Boolean) -> Unit,
    val onFindableChange: (Boolean) -> Unit = {},
    val onHelpsFindChange: (Boolean) -> Unit = {}
)
