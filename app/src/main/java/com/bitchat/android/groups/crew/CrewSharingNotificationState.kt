package com.bitchat.android.groups.crew

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Process-wide summary of groups with active Crew Mode live-location sharing, observed by
 * [com.bitchat.android.service.MeshForegroundService] to reflect live sharing inside the existing
 * persistent mesh notification without initializing key-store-backed group storage.
 */
internal data class CrewSharingSnapshot(
    val activeCount: Int = 0,
    val groupNames: List<String> = emptyList()
) {
    val isSharing: Boolean get() = activeCount > 0 || groupNames.isNotEmpty()
}

internal object CrewSharingNotificationState {
    private val _snapshot = MutableStateFlow(CrewSharingSnapshot())
    val snapshot: StateFlow<CrewSharingSnapshot> = _snapshot.asStateFlow()

    fun update(activeCount: Int, groupNames: List<String>) {
        val sortedNames = groupNames
            .map(String::trim)
            .filter(String::isNotEmpty)
            .sortedWith(String.CASE_INSENSITIVE_ORDER)
        _snapshot.value = CrewSharingSnapshot(
            activeCount = maxOf(activeCount, sortedNames.size),
            groupNames = sortedNames
        )
    }

    fun update(groupNames: List<String>) = update(groupNames.size, groupNames)

    fun clear() {
        _snapshot.value = CrewSharingSnapshot()
    }
}
