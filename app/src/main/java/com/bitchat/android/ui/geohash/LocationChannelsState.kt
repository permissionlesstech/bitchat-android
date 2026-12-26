package com.bitchat.android.ui.geohash

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.wifiaware.WifiAwareController

/**
 * What the location channels sheet shows. Every value stays a state of its own, so that a change,
 * such as someone joining a channel, recomposes only the rows that read it.
 */
@Stable
internal class LocationChannelsState(
    permissionState: State<LocationChannelManager.PermissionState>,
    availableChannels: State<List<GeohashChannel>>,
    selectedChannel: State<ChannelID>,
    locationNames: State<Map<GeohashChannelLevel, String>>,
    appLocationEnabled: State<Boolean>,
    systemLocationEnabled: State<Boolean>,
    locationServicesEnabled: State<Boolean>,
    bookmarks: State<List<String>>,
    bookmarkNames: State<Map<String, String>>,
    participantCounts: State<Map<String, Int>>,
    wifiAwareEnabled: State<Boolean>
) {
    val permissionState by permissionState
    val availableChannels by availableChannels
    val selectedChannel by selectedChannel
    val locationNames by locationNames
    /** The app's own switch; [systemLocationEnabled] is the device's. */
    val appLocationEnabled by appLocationEnabled
    val systemLocationEnabled by systemLocationEnabled
    /** Whether both switches are on. */
    val locationServicesEnabled by locationServicesEnabled
    val bookmarks by bookmarks
    val bookmarkNames by bookmarkNames
    val participantCounts by participantCounts
    val wifiAwareEnabled by wifiAwareEnabled
}

@Composable
internal fun rememberLocationChannelsState(
    locationManager: LocationChannelManager,
    bookmarksStore: GeohashBookmarksStore,
    viewModel: ChatViewModel
): LocationChannelsState {
    val permissionState = locationManager.permissionState.collectAsStateWithLifecycle()
    val availableChannels = locationManager.availableChannels.collectAsStateWithLifecycle()
    val selectedChannel = locationManager.selectedChannel.collectAsStateWithLifecycle()
    val locationNames = locationManager.locationNames.collectAsStateWithLifecycle()
    val appLocationEnabled = locationManager.locationServicesEnabled.collectAsStateWithLifecycle()
    val systemLocationEnabled = locationManager.systemLocationEnabled.collectAsStateWithLifecycle()
    val locationServicesEnabled = locationManager.effectiveLocationEnabled.collectAsStateWithLifecycle()
    val bookmarks = bookmarksStore.bookmarks.collectAsStateWithLifecycle()
    val bookmarkNames = bookmarksStore.bookmarkNames.collectAsStateWithLifecycle()
    val participantCounts = viewModel.geohashParticipantCounts.collectAsStateWithLifecycle()
    val wifiAwareEnabled = WifiAwareController.enabled.collectAsStateWithLifecycle()
    return remember {
        LocationChannelsState(
            permissionState = permissionState,
            availableChannels = availableChannels,
            selectedChannel = selectedChannel,
            locationNames = locationNames,
            appLocationEnabled = appLocationEnabled,
            systemLocationEnabled = systemLocationEnabled,
            locationServicesEnabled = locationServicesEnabled,
            bookmarks = bookmarks,
            bookmarkNames = bookmarkNames,
            participantCounts = participantCounts,
            wifiAwareEnabled = wifiAwareEnabled
        )
    }
}
