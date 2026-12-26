package com.bitchat.android.ui.crew

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewLocationBeacon
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewPinLocator
import com.bitchat.android.groups.crew.CrewPinSharer
import com.bitchat.android.groups.crew.CrewRadarStore
import com.bitchat.android.groups.crew.CrewShare
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth
import com.bitchat.android.groups.crew.toBeacon
import com.bitchat.android.service.notifications.NotificationManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** The outcome of the last check-in, shown while it is still relevant. */
data class CrewCheckInOutcome(
    val status: CrewCheckInStatus,
    val isSent: Boolean,
    val atMs: Long = System.currentTimeMillis()
) {
    fun isLiveAt(nowMs: Long): Boolean {
        val ttlMs = if (isSent) CrewRadarStore.CHECK_IN_TTL_MS else FAILED_OUTCOME_TTL_MS
        return nowMs - atMs < ttlMs
    }

    companion object {
        private const val FAILED_OUTCOME_TTL_MS = 60_000L
    }
}

/**
 * Crew Mode for one group: what the radar sheet shows and the actions it offers.
 *
 * Sharing itself runs in [GroupRuntime], so it goes on after the sheet closes, until it ends or
 * the user stops it.
 */
class CrewRadarViewModel(
    application: Application,
    private val conversationID: String
) : AndroidViewModel(application) {
    private val runtime = GroupRuntime.getInstance(application)

    /**
     * Pins and check-ins of this group, the most recently updated first. May still hold one that
     * expired a moment ago, until the store drops it: callers prune against their own clock.
     */
    val pins: StateFlow<List<CrewMemberPin>> = runtime.crewPins
        .map { CrewRadarStore.byRecency(it[conversationID]) }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            // Right from the start, or everyone would come in after the radar has opened.
            CrewRadarStore.byRecency(runtime.crewPins.value[conversationID])
        )

    /** Our live location share with this group, or null when we do not share. */
    val share: StateFlow<CrewShare?> = runtime.crewSharing
        .map { it[conversationID] }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            runtime.crewSharing.value[conversationID]
        )

    val shareHealth: StateFlow<CrewShareHealth> = runtime.crewShareHealth

    /**
     * Our own position while the radar is shown, read on this device only and never sent: while
     * we share with some group, or while [showsPosition]. Reading stops as soon as the radar is
     * no longer shown.
     */
    val ownPosition: StateFlow<CrewLocationBeacon?> = runtime.crewOwnPosition()
        .map { it?.toBeacon(batteryPercent = null) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val showsPosition: StateFlow<Boolean> = runtime.crewShowsPosition

    private val _lastCheckIn = MutableStateFlow<CrewCheckInOutcome?>(null)
    val lastCheckIn: StateFlow<CrewCheckInOutcome?> = _lastCheckIn.asStateFlow()

    fun startSharing(duration: CrewShareDuration) = runtime.startCrewSharing(conversationID, duration)

    fun stopSharing() = runtime.stopCrewSharing(conversationID)

    fun setShowsPosition(on: Boolean) = runtime.setCrewShowsPosition(on)

    /**
     * Sends a check-in right away. While sharing is on it carries our latest fix, if it is
     * recent; it never waits for a new one.
     */
    fun checkIn(status: CrewCheckInStatus) {
        viewModelScope.launch {
            val nowMs = System.currentTimeMillis()
            // Like a live pin, the one in a check-in never outlives the share.
            val beacon = runtime.crewSharing.value[conversationID]
                ?.takeIf { it.isActiveAt(nowMs) }
                ?.let { share ->
                    runtime.crewLocator.recentFix()?.toBeacon(
                        CrewPinLocator.batteryPercent(getApplication()),
                        CrewPinSharer.pinTtlSeconds(share, nowMs)
                    )
                }
            val isSent = runtime.sendCrewCheckIn(conversationID, status, beacon)
            _lastCheckIn.value = CrewCheckInOutcome(status, isSent)
        }
    }

    /** While the radar is on screen, check-ins of this group need no notification. */
    fun onRadarShown() = NotificationManager.onCrewRadarShown(getApplication(), conversationID)

    fun onRadarHidden() = NotificationManager.onCrewRadarHidden(conversationID)

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L
    }
}
