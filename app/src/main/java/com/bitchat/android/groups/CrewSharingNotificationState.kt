package com.bitchat.android.groups

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide summary of groups with active Crew Mode live-location sharing, observed by
 * [com.bitchat.android.service.MeshForegroundService] to reflect live sharing inside the existing
 * persistent mesh notification without initializing key-store-backed group storage.
 */
internal object CrewSharingNotificationState {
    private val _activeGroupNames = MutableStateFlow<List<String>>(emptyList())
    val activeGroupNames: StateFlow<List<String>> = _activeGroupNames.asStateFlow()

    fun update(groupNames: List<String>) {
        _activeGroupNames.value = groupNames
    }

    fun clear() {
        _activeGroupNames.value = emptyList()
    }
}
