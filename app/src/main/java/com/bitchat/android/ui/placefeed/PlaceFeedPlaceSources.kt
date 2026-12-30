package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import com.bitchat.android.ui.chat.ChatViewModel

/**
 * Where the sheet's places come from: the active location channel, nearby cells and bookmarks.
 * Read-only unless the user taps "Enable location". Each value is read where it is used.
 */
@Stable
internal class PlaceFeedPlaceSources(
    val locationManager: LocationChannelManager,
    selectedChannel: State<ChannelID?>,
    permissionState: State<LocationChannelManager.PermissionState>,
    locationEnabled: State<Boolean>,
    availableChannels: State<List<GeohashChannel>>,
    locationNames: State<Map<GeohashChannelLevel, String>>,
    isLoadingLocation: State<Boolean>,
    bookmarks: State<List<String>>,
    bookmarkNames: State<Map<String, String>>
) {
    val selectedChannel by selectedChannel
    private val permissionState by permissionState
    private val locationEnabled by locationEnabled
    val availableChannels by availableChannels
    val locationNames by locationNames
    val isLoadingLocation by isLoadingLocation
    val bookmarks by bookmarks
    val bookmarkNames by bookmarkNames

    val locationAvailable: Boolean
        get() = permissionState == LocationChannelManager.PermissionState.AUTHORIZED && locationEnabled

    fun activeChannelPlace(): PlaceFeedTarget? =
        (selectedChannel as? ChannelID.Location)?.let { location ->
            placeOf(location.channel, locationManager, locationNames, bookmarkNames)
        }

    /** The active location channel, else the building cell when location is on, else null: the user picks. */
    fun startingPlace(locationAvailable: Boolean): PlaceFeedTarget? {
        activeChannelPlace()?.let { return it }
        if (!locationAvailable) return null
        val building = availableChannels.firstOrNull { it.level == GeohashChannelLevel.BUILDING } ?: return null
        return PlaceFeedTarget(
            geohash = building.geohash,
            locationName = locationNames[GeohashChannelLevel.BUILDING] ?: locationNames[GeohashChannelLevel.BLOCK],
            isLiveDerived = true,
            isTeleported = false
        )
    }
}

/** The place of the selected location [channel], with its name if that is known. */
internal fun placeOf(
    channel: GeohashChannel,
    locationManager: LocationChannelManager,
    locationNames: Map<GeohashChannelLevel, String>,
    bookmarkNames: Map<String, String>
): PlaceFeedTarget {
    val live = locationManager.isSelectedChannelLiveDerived(channel)
    return PlaceFeedTarget(
        geohash = channel.geohash,
        locationName = if (live) locationNames[channel.level] else bookmarkNames[channel.geohash],
        isLiveDerived = live,
        isTeleported = !live
    )
}

@Composable
internal fun rememberPlaceFeedPlaceSources(viewModel: ChatViewModel): PlaceFeedPlaceSources {
    val context = LocalContext.current
    val locationManager = remember { LocationChannelManager.getInstance(context) }
    val bookmarksStore = remember { GeohashBookmarksStore.getInstance(context) }

    val selectedChannel = viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val permissionState = locationManager.permissionState.collectAsStateWithLifecycle()
    val locationEnabled = locationManager.effectiveLocationEnabled.collectAsStateWithLifecycle()
    val availableChannels = locationManager.availableChannels.collectAsStateWithLifecycle()
    val locationNames = locationManager.locationNames.collectAsStateWithLifecycle()
    val isLoadingLocation = locationManager.isLoadingLocation.collectAsStateWithLifecycle()
    val bookmarks = bookmarksStore.bookmarks.collectAsStateWithLifecycle()
    val bookmarkNames = bookmarksStore.bookmarkNames.collectAsStateWithLifecycle()
    return remember {
        PlaceFeedPlaceSources(
            locationManager = locationManager,
            selectedChannel = selectedChannel,
            permissionState = permissionState,
            locationEnabled = locationEnabled,
            availableChannels = availableChannels,
            locationNames = locationNames,
            isLoadingLocation = isLoadingLocation,
            bookmarks = bookmarks,
            bookmarkNames = bookmarkNames
        )
    }
}
