package com.bitchat.android.ui.geohash

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.LocationSearchRow
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.lastShown
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.notices.NoticesState
import com.bitchat.android.ui.notices.NoticesRow
import com.bitchat.android.ui.placefeed.PlaceFeedLocationAccess
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.settings.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette

/** What the channels card has for the places around the user. */
internal enum class LocationBlock { ASK, SEARCHING, CHANNELS }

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

/** The active channel, when it is none of the nearby ones: [selectedOutsideNearby]. */
internal fun LazyListScope.teleportedChannelSection(
    selectedOutsideNearby: GeohashChannel?,
    state: LocationChannelsState,
    bookmarksStore: GeohashBookmarksStore,
    requestChannelShare: (String) -> Unit,
    locationManager: LocationChannelManager,
    onDismiss: () -> Unit
) {
    item(key = "teleported_card") {
        PaperReveal(selectedOutsideNearby) { channel ->
            val isBookmarked = channel.geohash.lowercase() in state.bookmarks

            PaperGroup(
                modifier = ChannelSectionBelowModifier,
                title = stringResource(R.string.cd_teleported)
            ) {
                LocationChannelRow(
                    title = geohashTitle(channel.geohash),
                    titleIsGeohash = true,
                    subtitle = state.bookmarkNames[channel.geohash]
                        ?: levelName(channel.level),
                    isSelected = channel == selectedOutsideNearby,
                    participantCount = state.participantCounts[channel.geohash] ?: 0,
                    trailingContent = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            ChannelShareButton(
                                onClick = { requestChannelShare(channel.geohash) }
                            )
                            ChannelBookmarkButton(
                                bookmarked = isBookmarked,
                                onClick = {
                                    bookmarksStore.toggle(channel.geohash)
                                }
                            )
                        }
                    },
                    onClick = {
                        locationManager.select(ChannelID.Location(channel))
                        onDismiss()
                    }
                )
            }
        }
    }
}

/**
 * Nearby location channels and the control for teleporting somewhere new. [onOpenMap] gets the
 * active channel's geohash, empty without one.
 */
internal fun LazyListScope.locationChannelsSection(
    state: LocationChannelsState,
    locationBlock: LocationBlock,
    nearbyChannels: List<GeohashChannel>,
    locationNames: Map<GeohashChannelLevel, String>,
    locationAccess: PlaceFeedLocationAccess,
    bookmarksStore: GeohashBookmarksStore,
    requestChannelShare: (String) -> Unit,
    locationManager: LocationChannelManager,
    onOpenMap: (String) -> Unit,
    onDismiss: () -> Unit
) {
    item(key = "channels_card") {
        Column(modifier = ChannelSectionBelowModifier) {
            PaperSectionHeader(
                text = stringResource(R.string.location_channels_heading)
            )
            PaperCard(modifier = Modifier.fillMaxWidth()) {
                PaperReveal(locationBlock != LocationBlock.ASK && locationAccess.isApproximate) {
                    Column {
                        PaperRow(
                            title = stringResource(R.string.location_use_precise),
                            subtitle = stringResource(R.string.location_approximate_desc),
                            leading = { PaperRowIcon(icon = PaperIcons.LocateFixed) },
                            trailing = { RowChevron() },
                            onClick = locationAccess.requestPrecise
                        )
                        LocationChannelDivider()
                    }
                }
                val askReason = lastShown(
                    when {
                        locationBlock != LocationBlock.ASK -> null
                        locationAccess.blocker == PlaceFeedLocationBlocker.NONE ->
                            R.string.location_find_chats_desc
                        else -> locationAccess.blocker.description
                    }
                )
                // Clipped: its rows would otherwise lie over the one below until it made room.
                PaperSwap(locationBlock, modifier = Modifier.clipToBounds()) { block ->
                    Column {
                        when (block) {
                            // Location is asked for here, by the feature that needs it.
                            LocationBlock.ASK -> {
                                PaperRow(
                                    title = stringResource(R.string.place_feed_enable_location),
                                    subtitle = askReason?.let { stringResource(it) },
                                    leading = { PaperRowIcon(icon = PaperIcons.LocateFixed) },
                                    trailing = { RowChevron() },
                                    onClick = locationAccess.request
                                )
                                LocationChannelDivider()
                            }
                            LocationBlock.SEARCHING -> {
                                LocationSearchRow(
                                    text = stringResource(R.string.finding_nearby_channels),
                                    onRetry = locationManager::refreshChannels
                                )
                                LocationChannelDivider()
                            }
                            LocationBlock.CHANNELS -> nearbyChannels.forEach { channel ->
                                val geohash = channel.geohash
                                LocationChannelRow(
                                    title = levelName(channel.level),
                                    subtitle = locationNames[channel.level] ?: geohashTitle(geohash),
                                    isSelected = isChannelSelected(channel, state.selectedChannel),
                                    participantCount = state.participantCounts[geohash] ?: 0,
                                    trailingContent = {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            ChannelShareButton(
                                                onClick = { requestChannelShare(geohash) }
                                            )
                                            ChannelBookmarkButton(
                                                bookmarked = geohash in state.bookmarks,
                                                onClick = { bookmarksStore.toggle(geohash) }
                                            )
                                        }
                                    },
                                    onClick = {
                                        if (locationManager.selectNearby(channel)) {
                                            onDismiss()
                                        }
                                    }
                                )
                                LocationChannelDivider()
                            }
                        }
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
    requestChannelShare: (String) -> Unit,
    locationManager: LocationChannelManager,
    onDismiss: () -> Unit
) {
    item(key = "bookmarks_card") {
        PaperReveal(bookmarks.takeIf { it.isNotEmpty() }) { shown ->
            PaperGroup(
                modifier = ChannelSectionBelowModifier,
                title = stringResource(R.string.bookmarked)
            ) {
                PaperRevealRows(shown, itemKey = { it }, dividerInset = ChannelDividerInset) { gh ->
                    val level = geohashLevelForLength(gh.length)
                    val channel = GeohashChannel(level = level, geohash = gh)
                    LocationChannelRow(
                        title = geohashTitle(gh),
                        titleIsGeohash = true,
                        subtitle = state.bookmarkNames[gh] ?: levelName(level),
                        isSelected = isChannelSelected(channel, state.selectedChannel),
                        participantCount = state.participantCounts[gh] ?: 0,
                        trailingContent = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                ChannelShareButton(
                                    onClick = { requestChannelShare(gh) }
                                )
                                ChannelBookmarkButton(
                                    // Tapped again on its way out, the row comes back.
                                    bookmarked = gh in state.bookmarks,
                                    onClick = { bookmarksStore.toggle(gh) }
                                )
                            }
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
}

internal fun LazyListScope.placeFeedSection(onOpenPlaceFeed: () -> Unit) {
    item(key = "place_feed") {
        PaperCard(modifier = ChannelSectionBelowModifier) {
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

internal fun LazyListScope.disableLocationSection(
    state: LocationChannelsState,
    locationManager: LocationChannelManager
) {
    item(key = "location_toggle") {
        val palette = LocalPaperPalette.current
        PaperReveal(state.appLocationEnabled) {
            // Removing access is legitimate but rarely wanted: a quiet card row in
            // red, not a solid red button that would dominate the sheet.
            PaperCard(
                modifier = ChannelSectionBelowModifier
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
}
