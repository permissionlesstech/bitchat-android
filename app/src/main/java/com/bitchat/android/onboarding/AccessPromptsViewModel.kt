package com.bitchat.android.onboarding

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.bitchat.android.service.MeshServicePreferences
import com.bitchat.android.ui.ChatState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * What the chat screens may ask the user for right now. Each prompt waits for the moment its
 * answer is useful, and [PromptHistory] keeps a "no" from being asked again too soon.
 */
data class AccessPromptsState(
    val nearby: NearbyStatus = NearbyStatus.READY,
    /** The user has said no once: a slim banner takes over from the card. */
    val nearbyMinimized: Boolean = false,
    /** Someone has been in range, so staying connected in the background now means something. */
    val askBackgroundActivity: Boolean = false,
    /** Shown only in a conversation where the user is waiting for a reply. */
    val askNotifications: Boolean = false
)

@HiltViewModel
class AccessPromptsViewModel internal constructor(
    private val startupGate: AppStartupGate,
    private val readiness: ReadinessSource,
    private val history: PromptHistory,
    connectedPeers: StateFlow<List<String>>,
    private val isBackgroundMeshEnabled: () -> Boolean
) : ViewModel() {

    @Inject
    constructor(
        startupGate: AppStartupGate,
        readiness: ReadinessSource,
        history: PromptHistory,
        chatState: ChatState
    ) : this(
        startupGate, readiness, history, chatState.connectedPeers,
        { MeshServicePreferences.isBackgroundEnabled(true) }
    )

    private val hasMetSomeone = MutableStateFlow(false)
    private val askable = MutableStateFlow(readAskable())

    val state: StateFlow<AccessPromptsState> =
        combine(startupGate.nearby, hasMetSomeone, askable) { nearby, met, ask ->
            AccessPromptsState(
                nearby = nearby,
                nearbyMinimized = ask.nearbyMinimized,
                askBackgroundActivity = met && ask.backgroundActivity,
                askNotifications = ask.notifications
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, AccessPromptsState(nearby = startupGate.nearby.value))

    init {
        viewModelScope.launch {
            connectedPeers.collect { if (it.isNotEmpty()) hasMetSomeone.value = true }
        }
    }

    /** Re-reads everything the user may have changed in a dialog or in settings. */
    fun refresh() {
        startupGate.refreshNearby()
        askable.value = readAskable()
    }

    fun onDeclined(prompt: AccessPrompt) {
        history.recordDeclined(prompt)
        refresh()
    }

    /** The system dialog for [prompt] closed; anything but a grant counts as "not now". */
    fun onAnswered(prompt: AccessPrompt, granted: Boolean) {
        if (granted) refresh() else onDeclined(prompt)
    }

    fun nearbyStatus(): NearbyStatus = readiness.nearbyStatus()

    fun isBatteryOptimized(): Boolean = readiness.isBatteryOptimized()

    private fun readAskable() = Askable(
        nearbyMinimized = history.hasDeclined(AccessPrompt.NEARBY),
        backgroundActivity = isBackgroundMeshEnabled() &&
            readiness.isBatteryOptimized() &&
            history.isDue(AccessPrompt.BACKGROUND_ACTIVITY),
        notifications = readiness.needsNotificationPermission() &&
            history.isDue(AccessPrompt.NOTIFICATIONS)
    )

    private data class Askable(
        val nearbyMinimized: Boolean,
        val backgroundActivity: Boolean,
        val notifications: Boolean
    )
}
