package com.bitchat.android.onboarding

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.eventFlow
import androidx.lifecycle.viewModelScope
import com.bitchat.android.chat.ChatState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the chat screens may ask the user for right now. Each prompt waits for the moment its
 * answer is useful, [PromptHistory] keeps a "no" from being asked again too soon, and once one has
 * been answered the rest wait for the next visit. The nearby card is not part of that limit.
 */
data class AccessPromptsState(
    val nearby: NearbyStatus = NearbyStatus.READY,
    /** The user has said no once: a slim banner takes over from the card. */
    val nearbyMinimized: Boolean = false,
    /** Someone has been in range, so staying connected in the background now means something. */
    val askBackgroundActivity: Boolean = false,
    /** The moments at which notifications may still be offered. */
    val notificationMoments: Set<AccessPrompt> = emptySet(),
    // What is missing right now, whatever the user has said to the prompts. Settings always offers
    // these, so that no "not now" is final.
    val notificationsOff: Boolean = false,
    val backgroundRestricted: Boolean = false
)

@HiltViewModel
class AccessPromptsViewModel internal constructor(
    private val startupGate: AppStartupGate,
    private val readiness: ReadinessSource,
    private val history: PromptHistory,
    connectedPeers: StateFlow<List<String>>,
    visits: Flow<Unit>
) : ViewModel() {

    @Inject
    constructor(
        startupGate: AppStartupGate,
        readiness: ReadinessSource,
        history: PromptHistory,
        chatState: ChatState
    ) : this(
        startupGate, readiness, history, chatState.connectedPeers,
        // A system dialog over the app does not start a new visit; leaving the app does.
        ProcessLifecycleOwner.get().lifecycle.eventFlow
            .filter { it == Lifecycle.Event.ON_START }
            .map { }
    )

    private val hasMetSomeone = MutableStateFlow(false)
    private var answeredThisVisit = false
    private val askable = MutableStateFlow(readAskable())

    val state: StateFlow<AccessPromptsState> =
        combine(startupGate.nearby, hasMetSomeone, askable) { nearby, met, ask ->
            AccessPromptsState(
                nearby = nearby,
                nearbyMinimized = ask.nearbyMinimized,
                askBackgroundActivity = met && ask.backgroundActivity,
                notificationMoments = ask.notificationMoments,
                notificationsOff = ask.notificationsOff,
                backgroundRestricted = ask.backgroundRestricted
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, AccessPromptsState(nearby = startupGate.nearby.value))

    init {
        viewModelScope.launch {
            connectedPeers.collect { if (it.isNotEmpty()) hasMetSomeone.value = true }
        }
        viewModelScope.launch {
            visits.collect {
                answeredThisVisit = false
                refresh()
            }
        }
    }

    /** Re-reads everything the user may have changed in a dialog or in settings. */
    fun refresh() {
        startupGate.refreshNearby()
        askable.value = readAskable()
    }

    fun onDeclined(prompt: AccessPrompt) = onAnswered(prompt, granted = false)

    /** The user answered [prompt], or its system dialog; anything but a grant counts as "not now". */
    fun onAnswered(prompt: AccessPrompt, granted: Boolean) {
        if (!granted) history.recordDeclined(prompt)
        if (prompt != AccessPrompt.NEARBY) answeredThisVisit = true
        refresh()
    }

    /**
     * Set when the welcome ends on "Turn on nearby chat". Chat makes the request, as it owns the
     * dialogs and outlives the welcome, so their answers are never lost.
     */
    private val _nearbyRequested = MutableStateFlow(false)
    val nearbyRequested: StateFlow<Boolean> = _nearbyRequested.asStateFlow()

    fun requestNearby() {
        _nearbyRequested.value = true
    }

    /** Returns whether a request was waiting, and clears it. */
    fun takeNearbyRequest(): Boolean = _nearbyRequested.getAndUpdate { false }

    fun nearbyStatus(): NearbyStatus = readiness.nearbyStatus()

    fun isBatteryOptimized(): Boolean = readiness.isBatteryOptimized()

    private fun readAskable(): Askable {
        val base = Askable(
            nearbyMinimized = history.hasDeclined(AccessPrompt.NEARBY),
            notificationsOff = readiness.areNotificationsOff(),
            backgroundRestricted = readiness.canRunInBackground() && readiness.isBatteryOptimized()
        )
        // Neither notifications nor background activity can keep their promise otherwise.
        if (answeredThisVisit || !readiness.canRunInBackground()) return base

        // Staying reachable is worth asking about once the user would hear of what arrives.
        return if (readiness.needsNotificationPermission()) {
            base.copy(
                notificationMoments = if (history.isDue(AccessPrompt.NOTIFICATIONS)) {
                    AccessPrompt.notificationMoments.filterTo(mutableSetOf(), history::isDue)
                } else {
                    emptySet()
                }
            )
        } else {
            base.copy(
                backgroundActivity = readiness.isBatteryOptimized() &&
                    history.isDue(AccessPrompt.BACKGROUND_ACTIVITY)
            )
        }
    }

    private data class Askable(
        val nearbyMinimized: Boolean,
        val backgroundActivity: Boolean = false,
        val notificationMoments: Set<AccessPrompt> = emptySet(),
        val notificationsOff: Boolean,
        val backgroundRestricted: Boolean
    )
}
