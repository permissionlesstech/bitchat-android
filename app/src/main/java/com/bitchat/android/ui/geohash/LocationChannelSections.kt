package com.bitchat.android.ui.geohash

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.ui.notices.NoticesRow
import com.bitchat.android.ui.notices.NoticesState
import com.bitchat.android.core.ui.LocationSearchRow
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.ui.placefeed.PlaceFeedLocationAccess
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette

// These build list items rather than composables with parameters, which Compose may skip: the
// bookmark store's answer for a channel is no state, so each new list has to ask for it again.

/** The people around us, without any location, and the notices they left. */
internal fun LazyListScope.nearbyPeopleSection(
    state: LocationChannelsState,
    activeMeshCount: Int,
    notices: NoticesState,
    onOpenNotices: () -> Unit,
    locationManager: LocationChannelManager,
    onDismiss: () -> Unit
) {
    item(key = "nearby_card") {
        PaperCard(modifier = ChannelSectionModifier) {
            LocationChannelRow(
                title = stringResource(R.string.section_nearby),
                subtitle = stringResource(
                    if (state.wifiAwareEnabled) R.string.channels_nearby_wifi
                    else R.string.channels_nearby
                ),
                isSelected = state.selectedChannel is ChannelID.Mesh,
                participantCount = activeMeshCount,
                onClick = {
                    locationManager.select(ChannelID.Mesh)
                    onDismiss()
                }
            )
            LocationChannelDivider()
            NoticesRow(state = notices, onOpen = onOpenNotices)
        }
    }
}

/** The active [channel], when it is none of the nearby ones. */
internal fun LazyListScope.teleportedChannelSection(
    channel: GeohashChannel,
    state: LocationChannelsState,
    bookmarksStore: GeohashBookmarksStore,
    locationManager: LocationChannelManager,
    onDismiss: () -> Unit
) {
    item(key = "teleported_card") {
        val isBookmarked = bookmarksStore.isBookmarked(channel.geohash)

        PaperGroup(
            modifier = ChannelSectionModifier,
            title = stringResource(R.string.cd_teleported)
        ) {
            LocationChannelRow(
                title = geohashTitle(channel.geohash),
                titleIsGeohash = true,
                subtitle = state.bookmarkNames[channel.geohash]
                    ?: levelName(channel.level),
                isSelected = true,
                participantCount = state.participantCounts[channel.geohash] ?: 0,
                trailingContent = {
                    ChannelBookmarkButton(
                        bookmarked = isBookmarked,
                        onClick = {
                            bookmarksStore.toggle(channel.geohash)
                        }
                    )
                },
                onClick = {
                    locationManager.select(ChannelID.Location(channel))
                    onDismiss()
                }
            )
        }
    }
}

/**
 * Nearby location channels and the control for teleporting somewhere new. [onOpenMap] gets the
 * active channel's geohash, empty without one.
 */
internal fun LazyListScope.locationChannelsSection(
    state: LocationChannelsState,
    nearbyChannels: List<GeohashChannel>,
    showNearbyLoading: Boolean,
    locationAccess: PlaceFeedLocationAccess,
    bookmarksStore: GeohashBookmarksStore,
    locationManager: LocationChannelManager,
    onOpenMap: (String) -> Unit,
    onDismiss: () -> Unit
) {
    item(key = "channels_card") {
        Column(modifier = ChannelSectionModifier) {
            PaperSectionHeader(
                text = stringResource(R.string.location_channels_heading)
            )
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                if (!state.locationServicesEnabled ||
                    state.permissionState != LocationChannelManager.PermissionState.AUTHORIZED
                ) {
                    // Location is asked for here, by the feature that needs it.
                    PaperRow(
                        title = stringResource(R.string.place_feed_enable_location),
                        subtitle = stringResource(
                            if (locationAccess.blocker == PlaceFeedLocationBlocker.NONE) {
                                R.string.location_find_chats_desc
                            } else {
                                locationAccess.blocker.description
                            }
                        ),
                        leading = { PaperRowIcon(icon = PaperIcons.LocateFixed) },
                        trailing = { RowChevron() },
                        onClick = locationAccess.request
                    )
                    LocationChannelDivider()
                } else {
                    if (locationAccess.isApproximate) {
                        PaperRow(
                            title = stringResource(R.string.location_use_precise),
                            subtitle = stringResource(R.string.location_approximate_desc),
                            leading = { PaperRowIcon(icon = PaperIcons.LocateFixed) },
                            trailing = { RowChevron() },
                            onClick = locationAccess.requestPrecise
                        )
                        LocationChannelDivider()
                    }
                    nearbyChannels.forEach { channel ->
                        val geohash = channel.geohash
                        val isBookmarked = bookmarksStore.isBookmarked(geohash)
                        LocationChannelRow(
                            title = levelName(channel.level),
                            subtitle = state.locationNames[channel.level] ?: geohashTitle(geohash),
                            isSelected = isChannelSelected(channel, state.selectedChannel),
                            participantCount = state.participantCounts[geohash] ?: 0,
                            trailingContent = {
                                ChannelBookmarkButton(
                                    bookmarked = isBookmarked,
                                    onClick = { bookmarksStore.toggle(geohash) }
                                )
                            },
                            onClick = {
                                if (locationManager.selectNearby(channel)) {
                                    onDismiss()
                                }
                            }
                        )
                        LocationChannelDivider()
                    }
                    if (showNearbyLoading) {
                        LocationSearchRow(
                            text = stringResource(R.string.finding_nearby_channels),
                            onRetry = locationManager::refreshChannels
                        )
                        LocationChannelDivider()
                    }
                }
                PaperRow(
                    title = stringResource(R.string.teleport),
                    subtitle = stringResource(R.string.channels_teleport_subtitle),
                    leading = { PaperRowIcon(icon = PaperIcons.MapPin) },
                    trailing = { RowChevron() },
                    onClick = {
                        val current = (state.selectedChannel as? ChannelID.Location)?.channel
                        onOpenMap(current?.geohash.orEmpty())
                    }
                )
            }
        }
    }
}

/** The bookmarked channels that no other section shows. */
internal fun LazyListScope.bookmarkedChannelsSection(
    bookmarks: List<String>,
    state: LocationChannelsState,
    bookmarksStore: GeohashBookmarksStore,
    locationManager: LocationChannelManager,
    onDismiss: () -> Unit
) {
    item(key = "bookmarks_card") {
        PaperGroup(
            modifier = ChannelSectionModifier,
            title = stringResource(R.string.bookmarked)
        ) {
            bookmarks.forEachIndexed { index, gh ->
                if (index > 0) LocationChannelDivider()
                val level = geohashLevelForLength(gh.length)
                val channel = GeohashChannel(level = level, geohash = gh)
                LocationChannelRow(
                    title = geohashTitle(gh),
                    titleIsGeohash = true,
                    subtitle = state.bookmarkNames[gh] ?: levelName(level),
                    isSelected = isChannelSelected(channel, state.selectedChannel),
                    participantCount = state.participantCounts[gh] ?: 0,
                    trailingContent = {
                        ChannelBookmarkButton(
                            bookmarked = true,
                            onClick = { bookmarksStore.toggle(gh) }
                        )
                    },
                    onClick = {
                        val inRegional =
                            state.availableChannels.any { it.geohash == gh }
                        locationManager.selectManual(
                            channel = channel,
                            teleported = !state.appLocationEnabled ||
                                state.availableChannels.isEmpty() ||
                                !inRegional
                        )
                        onDismiss()
                    }
                )
                LaunchedEffect(gh) {
                    bookmarksStore.resolveNameIfNeeded(gh)
                }
            }
        }
    }
}

internal fun LazyListScope.placeFeedSection(onOpenPlaceFeed: () -> Unit) {
    item(key = "place_feed") {
        PaperCard(modifier = ChannelSectionModifier) {
            PaperRow(
                title = stringResource(R.string.place_feed_title),
                subtitle = stringResource(R.string.place_feed_channels_subtitle),
                leading = { PaperRowIcon(iconRes = R.drawable.ic_spec_place_feed) },
                trailing = { RowChevron() },
                onClick = onOpenPlaceFeed
            )
        }
    }
}

internal fun LazyListScope.disableLocationSection(locationManager: LocationChannelManager) {
    item(key = "location_toggle") {
        val palette = LocalPaperPalette.current
        // Removing access is legitimate but rarely wanted: a quiet card row in
        // red, not a solid red button that would dominate the sheet.
        PaperCard(
            modifier = ChannelSectionModifier
        ) {
            PaperRow(
                title = stringResource(R.string.disable_location_services),
                titleColor = palette.accentRed,
                leading = {
                    PaperRowIcon(
                        icon = PaperIcons.MapPinOff,
                        tint = palette.accentRed
                    )
                },
                onClick = { locationManager.disableLocationServices() }
            )
        }
    }
}
