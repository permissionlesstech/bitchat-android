package com.bitchat.android.ui.geohash

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.ui.chat.ChatViewModel

/** Keeps the live location fresh while the sheet is open, if both location switches and permission allow. */
@Composable
internal fun LiveLocationRefreshEffect(
    isPresented: Boolean,
    state: LocationChannelsState,
    locationManager: LocationChannelManager
) {
    LifecycleResumeEffect(isPresented, state.appLocationEnabled, state.systemLocationEnabled) {
        if (isPresented) {
            val currentPermission = locationManager.syncPermissionState()
            if (state.appLocationEnabled &&
                state.systemLocationEnabled &&
                currentPermission == LocationChannelManager.PermissionState.AUTHORIZED
            ) {
                // Retain the redesign branch's immediate refresh when the sheet resumes while
                // honoring main's independent app/system privacy gates.
                locationManager.enableLocationChannels()
                locationManager.beginLiveRefresh()
            }
        }

        onPauseOrDispose {
            locationManager.endLiveRefresh()
        }
    }
}

/** Counts the people in the channels of the sheet while it is open. */
@Composable
internal fun GeohashSamplingEffect(
    isPresented: Boolean,
    state: LocationChannelsState,
    viewModel: ChatViewModel
) {
    // Sampling management: update sampling when channels/bookmarks change
    LaunchedEffect(
        isPresented,
        state.availableChannels,
        state.bookmarks,
        state.appLocationEnabled
    ) {
        if (isPresented) {
            val liveLocationGeohashes =
                com.bitchat.android.geohash.GeohashNostrPrivacyPolicy.geohashesForSampling(
                    availableChannels = state.availableChannels,
                    bookmarks = emptyList()
                )
            viewModel.beginGeohashSampling(
                liveLocationGeohashes = liveLocationGeohashes,
                userSelectedGeohashes = state.bookmarks
            )
        } else {
            viewModel.endGeohashSampling()
        }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.endGeohashSampling() }
    }
}
