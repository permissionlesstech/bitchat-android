package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import com.bitchat.android.nostr.placefeed.PlaceFeedManager
import com.bitchat.android.nostr.placefeed.PlaceFeedTarget
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

/** How long the sheet waits for nearby cells before falling back to the place picker. */
private const val LOCATION_WAIT_MS = 4_000L

/**
 * The place this sheet is showing. Local, so a stale manager target from an earlier session is
 * never mistaken for a choice the user made now.
 */
@Stable
internal class PlaceFeedPlaceSelection(startingPlace: PlaceFeedTarget?, locationAvailable: Boolean) {
    var place by mutableStateOf(startingPlace)
    var userChosePlace by mutableStateOf(false)
    var sawTargetForPlace by mutableStateOf(false)

    /**
     * The geohash this sheet has actually opened on the manager. Until it matches [place], the
     * manager may still hold an earlier session's posts, so the feed shows its loading state.
     */
    var openedGeohash by mutableStateOf<String?>(null)

    /**
     * Location is on but nearby cells have not arrived yet: show the feed loading rather than
     * flashing the picker for the moment the one-off refresh takes.
     */
    var awaitingLocation by mutableStateOf(startingPlace == null && locationAvailable)

    fun choose(newPlace: PlaceFeedTarget) {
        userChosePlace = true
        place = newPlace
    }

    /** The place is gone; the user picks the next one. */
    fun drop() {
        place = null
        userChosePlace = true
    }

    /** Whether the feed of [place] is not open on the manager yet, given its current [target]. */
    fun isOpening(target: PlaceFeedTarget?): Boolean =
        place?.let { p -> openedGeohash != p.geohash || target?.geohash != p.geohash }
            ?: (awaitingLocation && !userChosePlace)
}

/**
 * Finds a starting place, opens the selected place on the manager, and closes it with the sheet.
 * [onPlaceLost] runs when the manager drops the place because live location was revoked.
 */
@Composable
internal fun PlaceFeedPlaceEffects(
    selection: PlaceFeedPlaceSelection,
    sources: PlaceFeedPlaceSources,
    manager: PlaceFeedManager,
    feed: PlaceFeedManagerState,
    pullRefresh: PlaceFeedPullRefresh,
    onPlaceLost: () -> Unit
) {
    val locationAvailable = sources.locationAvailable

    // Opening the sheet is the explicit user action that allows a one-off refresh of nearby cells.
    LaunchedEffect(Unit) {
        if (locationAvailable) sources.locationManager.refreshChannels()
    }

    LaunchedEffect(selection.awaitingLocation) {
        if (!selection.awaitingLocation) return@LaunchedEffect
        withTimeoutOrNull(LOCATION_WAIT_MS) {
            snapshotFlow { sources.isLoadingLocation }.first { it }
            snapshotFlow { sources.isLoadingLocation }.first { !it }
        }
        selection.awaitingLocation = false
    }

    // Resolve a starting place: the active location channel, else the building cell when location
    // is on. Otherwise the sheet asks the user to pick one.
    LaunchedEffect(sources.selectedChannel, sources.availableChannels, locationAvailable, selection.userChosePlace) {
        if (selection.userChosePlace || selection.place != null) return@LaunchedEffect
        selection.place = sources.startingPlace(locationAvailable)
    }

    LaunchedEffect(selection.place) {
        // A pull on the previous place has nothing left to answer.
        pullRefresh.cancel()
        val p = selection.place ?: return@LaunchedEffect
        selection.sawTargetForPlace = false
        manager.openPlace(
            geohash = p.geohash,
            locationName = p.locationName,
            isLiveDerived = p.isLiveDerived,
            isTeleported = p.isTeleported
        )
        // A live-derived place without a valid location token is refused by the manager.
        if (manager.target.value?.geohash != p.geohash) {
            selection.drop()
        } else {
            selection.openedGeohash = p.geohash
        }
    }

    // If live location is revoked mid-session the manager drops the target; follow it.
    LaunchedEffect(feed.target, selection.place) {
        val p = selection.place ?: return@LaunchedEffect
        if (feed.target?.geohash == p.geohash) {
            selection.sawTargetForPlace = true
        } else if (feed.target == null && selection.sawTargetForPlace) {
            selection.drop()
            onPlaceLost()
        }
    }

    DisposableEffect(manager) {
        onDispose { manager.close() }
    }
}
