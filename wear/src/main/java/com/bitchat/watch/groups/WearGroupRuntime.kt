package com.bitchat.watch.groups

import android.content.Context
import android.location.LocationManager
import com.bitchat.android.geohash.SystemLocationProvider
import com.bitchat.android.groups.GroupEngine
import com.bitchat.android.groups.addGroupSystemMessage
import com.bitchat.android.groups.crew.CrewCheckInOutcome
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.watch.R
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.service.WearMeshForegroundService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Private groups and Crew Mode on the watch: everything [GroupEngine] does, over Bluetooth alone.
 *
 * The watch joins the groups it is invited to and reaches the members on the mesh. Its location
 * comes from its own system, without Play services.
 */
class WearGroupRuntime private constructor(context: Context) :
    GroupEngine<WearGroupEnvironment>(
        context,
        locationProvider = { isAllowed ->
            SystemLocationProvider(context, providers = LOCATION_PROVIDERS, isAllowed = isAllowed)
        },
        makeEnvironment = { host -> WearGroupEnvironment(context, host) }
    ) {

    private val _lastCheckIns = MutableStateFlow<Map<String, CrewCheckInOutcome>>(emptyMap())

    /** How our last check-in went, by conversation ID. Memory only. */
    val lastCheckIns: StateFlow<Map<String, CrewCheckInOutcome>> = _lastCheckIns.asStateFlow()

    /** Checks in, also if the screen that asked for it closes meanwhile. */
    fun startCheckIn(
        conversationID: String,
        status: CrewCheckInStatus,
        onOutcome: (CrewCheckInOutcome) -> Unit = {}
    ) {
        scope.launch {
            val outcome = checkIn(conversationID, status)
            _lastCheckIns.update { it + (conversationID to outcome) }
            onOutcome(outcome)
        }
    }

    /** Says in the chat that a voice message reached no one: the watch can only talk live. */
    fun reportVoiceNotHeard(conversationID: String) = post {
        if (currentGroup(conversationID) != null) {
            environment.addGroupSystemMessage(
                conversationID, context.getString(R.string.group_voice_not_heard)
            )
        }
    }

    /** The service that keeps the mesh alive also keeps the location going in the background. */
    override fun onCrewSharingStarted() = WearMeshForegroundService.start(context)

    override fun onCrewFindingChanged() = WearMeshForegroundService.start(context)

    override fun onConversationShown(conversationID: String) =
        WearNotificationCoordinator.getInstance(context).clearConversation(conversationID)

    companion object {
        private val LOCATION_PROVIDERS = listOf(
            LocationManager.FUSED_PROVIDER,
            LocationManager.GPS_PROVIDER,
            LocationManager.NETWORK_PROVIDER
        )

        @Volatile
        private var instance: WearGroupRuntime? = null

        fun peek(): WearGroupRuntime? = instance

        fun getInstance(context: Context): WearGroupRuntime = instance ?: synchronized(this) {
            instance ?: WearGroupRuntime(context.applicationContext).also { instance = it }
        }
    }
}
