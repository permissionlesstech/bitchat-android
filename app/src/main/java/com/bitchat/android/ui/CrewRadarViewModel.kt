package com.bitchat.android.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewFixResult
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewPinLocator
import com.bitchat.android.groups.CrewRadarStore
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.groups.toBeacon
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Where an "Update pin" request stands. */
sealed interface CrewPinUpdate {
    data object Idle : CrewPinUpdate
    data object Locating : CrewPinUpdate
    data object Sent : CrewPinUpdate
    /** No fresh fix arrived in time. */
    data object NoFix : CrewPinUpdate
    /** Location was not allowed or switched off. */
    data object Unavailable : CrewPinUpdate
    /** A fix was found, but the group refused the pin. */
    data object NotSent : CrewPinUpdate
}

/** The outcome of the last check-in, shown until the next one. */
data class CrewCheckInOutcome(val status: CrewCheckInStatus, val isSent: Boolean)

/**
 * Crew Mode for one group: what the radar sheet shows and the actions it offers.
 *
 * Location is read only inside [updatePin]. Leaving the sheet does not stop an update already
 * asked for, but turning sharing off does, and the runtime refuses a pin once sharing is off.
 */
class CrewRadarViewModel(
    application: Application,
    private val conversationID: String
) : AndroidViewModel(application) {
    private val runtime = GroupRuntime.getInstance(application)
    private val locator = runtime.crewLocator
    private var pinJob: Job? = null

    /**
     * Pins and check-ins of this group, the most recently updated first. May still hold one that
     * expired a moment ago, until the store drops it: callers prune against their own clock.
     */
    val pins: StateFlow<List<CrewMemberPin>> = runtime.crewPins
        .map { CrewRadarStore.byRecency(it[conversationID]) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), emptyList())

    val isSharing: StateFlow<Boolean> = runtime.crewSharing
        .map { conversationID in it }
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS),
            conversationID in runtime.crewSharing.value
        )

    private val _pinUpdate = MutableStateFlow<CrewPinUpdate>(CrewPinUpdate.Idle)
    val pinUpdate: StateFlow<CrewPinUpdate> = _pinUpdate.asStateFlow()

    private val _lastCheckIn = MutableStateFlow<CrewCheckInOutcome?>(null)
    val lastCheckIn: StateFlow<CrewCheckInOutcome?> = _lastCheckIn.asStateFlow()

    fun setSharing(enabled: Boolean) {
        runtime.setCrewSharing(conversationID, enabled)
        if (!enabled) {
            pinJob?.cancel()
            pinJob = null
            _pinUpdate.value = CrewPinUpdate.Idle
        }
    }

    /** Reads one fresh fix and sends it as our pin. Does nothing while an update is running. */
    fun updatePin() {
        if (pinJob?.isActive == true || !isSharingNow()) return
        pinJob = viewModelScope.launch {
            _pinUpdate.value = CrewPinUpdate.Locating
            _pinUpdate.value = when (val result = locator.freshFix()) {
                is CrewFixResult.Found -> {
                    val beacon = result.fix.toBeacon(CrewPinLocator.batteryPercent(getApplication()))
                    if (beacon != null && runtime.sendCrewLocation(conversationID, beacon)) {
                        CrewPinUpdate.Sent
                    } else {
                        CrewPinUpdate.NotSent
                    }
                }
                CrewFixResult.TimedOut -> CrewPinUpdate.NoFix
                CrewFixResult.Unavailable -> CrewPinUpdate.Unavailable
            }
        }
    }

    /**
     * Sends a check-in right away. While sharing is on it carries the fix of a recent
     * [updatePin], if there is one; it never waits for a new fix.
     */
    fun checkIn(status: CrewCheckInStatus) {
        viewModelScope.launch {
            val beacon = if (isSharingNow()) {
                locator.recentFix()?.toBeacon(CrewPinLocator.batteryPercent(getApplication()))
            } else {
                null
            }
            val isSent = runtime.sendCrewCheckIn(conversationID, status, beacon)
            _lastCheckIn.value = CrewCheckInOutcome(status, isSent)
        }
    }

    private fun isSharingNow() = conversationID in runtime.crewSharing.value

    companion object {
        private const val STOP_TIMEOUT_MS = 5_000L
    }
}
