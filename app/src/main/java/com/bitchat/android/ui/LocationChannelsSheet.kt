package com.bitchat.android.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.placefeed.rememberPlaceFeedLocationAccess
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.wifiaware.WifiAwareController

/**
 * Where to chat: the people around you first, then the channel of each place you are in, wider with
 * every row, and the way to any other place. A row names its place; the active one is ticked in ink.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationChannelsSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
    onOpenPlaceFeed: () -> Unit,
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val locationManager = LocationChannelManager.getInstance(context)
    val locationAccess = rememberPlaceFeedLocationAccess(locationManager)
    val bookmarksStore = remember { GeohashBookmarksStore.getInstance(context) }

    val permissionState by locationManager.permissionState.collectAsStateWithLifecycle()
    val availableChannels by locationManager.availableChannels.collectAsStateWithLifecycle()
    val selectedChannel by locationManager.selectedChannel.collectAsStateWithLifecycle()
    val locationNames by locationManager.locationNames.collectAsStateWithLifecycle()
    val appLocationEnabled by locationManager.locationServicesEnabled.collectAsStateWithLifecycle()
    val systemLocationEnabled by locationManager.systemLocationEnabled.collectAsStateWithLifecycle()
    val locationServicesEnabled by locationManager.effectiveLocationEnabled.collectAsStateWithLifecycle()

    val bookmarks by bookmarksStore.bookmarks.collectAsStateWithLifecycle()
    val bookmarkNames by bookmarksStore.bookmarkNames.collectAsStateWithLifecycle()
    val geohashParticipantCounts by viewModel.geohashParticipantCounts.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val wifiAwareEnabled by WifiAwareController.enabled.collectAsStateWithLifecycle()
    val activeMeshCount = remember(connectedPeers, viewModel.myPeerID) {
        connectedPeers.count { it != viewModel.myPeerID }
    }

    val teleportToGeohash: (String) -> Unit = { value ->
        channelForManualGeohash(value)?.let { channel ->
            locationManager.selectManual(channel)
            onDismiss()
        }
    }

    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "topBarAlpha"
    )

    val mapPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val gh = result.data?.getStringExtra(GeohashPickerActivity.EXTRA_RESULT_GEOHASH)
            if (!gh.isNullOrBlank()) {
                teleportToGeohash(gh)
            }
        }
    }

    val palette = LocalPaperPalette.current

    val nearbyChannels = remember(availableChannels) {
        availableChannels.filter { it.level != GeohashChannelLevel.BUILDING }
    }
    val selectedChannelOutsideNearby = remember(selectedChannel, nearbyChannels) {
        selectedLocationChannelOutsideNearby(selectedChannel, nearbyChannels)
    }
    // A channel is listed once: a bookmarked one that is already on screen, nearby or as the
    // teleported channel, shows its filled bookmark there. So saving one never moves the list.
    val otherBookmarks = remember(
        bookmarks, nearbyChannels, selectedChannelOutsideNearby, locationServicesEnabled
    ) {
        bookmarksShownSeparately(
            bookmarks = bookmarks,
            nearby = if (locationServicesEnabled) nearbyChannels else emptyList(),
            teleported = selectedChannelOutsideNearby
        )
    }
    val showNearbyLoading = nearbyChannels.isEmpty() &&
        permissionState == LocationChannelManager.PermissionState.AUTHORIZED &&
        locationServicesEnabled

    if (isPresented) {
        BitchatScreenContainer(
            modifier = modifier,
            extendsBehindNavigationBar = true
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = PageHeaderHeight + 8.dp,
                        bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    ),
                    verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
                ) {
                    item(key = "nearby_card") {
                        PaperCard(modifier = ChannelSectionModifier) {
                            LocationChannelRow(
                                title = stringResource(R.string.section_nearby),
                                subtitle = stringResource(
                                    if (wifiAwareEnabled) R.string.channels_nearby_wifi
                                    else R.string.channels_nearby
                                ),
                                isSelected = selectedChannel is ChannelID.Mesh,
                                participantCount = activeMeshCount,
                                onClick = {
                                    locationManager.select(ChannelID.Mesh)
                                    onDismiss()
                                }
                            )
                        }
                    }

                    selectedChannelOutsideNearby?.let { channel ->
                        item(key = "teleported_card") {
                            val isBookmarked = bookmarksStore.isBookmarked(channel.geohash)

                            PaperGroup(
                                modifier = ChannelSectionModifier,
                                title = stringResource(R.string.cd_teleported)
                            ) {
                                LocationChannelRow(
                                    title = geohashTitle(channel.geohash),
                                    titleIsGeohash = true,
                                    subtitle = bookmarkNames[channel.geohash]
                                        ?: levelName(channel.level),
                                    isSelected = true,
                                    participantCount = geohashParticipantCounts[channel.geohash] ?: 0,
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

                    // Nearby location channels and the control for teleporting somewhere new.
                    item(key = "channels_card") {
                        Column(modifier = ChannelSectionModifier) {
                            PaperSectionHeader(
                                text = stringResource(R.string.location_channels_heading)
                            )
                            PaperCard(modifier = Modifier.fillMaxWidth()) {
                                if (!locationServicesEnabled ||
                                    permissionState != LocationChannelManager.PermissionState.AUTHORIZED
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
                                            subtitle = locationNames[channel.level] ?: geohashTitle(geohash),
                                            isSelected = isChannelSelected(channel, selectedChannel),
                                            participantCount = geohashParticipantCounts[geohash] ?: 0,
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
                                        val current = (selectedChannel as? ChannelID.Location)?.channel
                                        mapPickerLauncher.launch(
                                            Intent(context, GeohashPickerActivity::class.java).putExtra(
                                                GeohashPickerActivity.EXTRA_INITIAL_GEOHASH,
                                                current?.geohash.orEmpty()
                                            )
                                        )
                                    }
                                )
                            }
                        }
                    }

                    if (otherBookmarks.isNotEmpty()) {
                        item(key = "bookmarks_card") {
                            PaperGroup(
                                modifier = ChannelSectionModifier,
                                title = stringResource(R.string.bookmarked)
                            ) {
                                otherBookmarks.forEachIndexed { index, gh ->
                                    if (index > 0) LocationChannelDivider()
                                    val level = geohashLevelForLength(gh.length)
                                    val channel = GeohashChannel(level = level, geohash = gh)
                                    LocationChannelRow(
                                        title = geohashTitle(gh),
                                        titleIsGeohash = true,
                                        subtitle = bookmarkNames[gh] ?: levelName(level),
                                        isSelected = isChannelSelected(channel, selectedChannel),
                                        participantCount = geohashParticipantCounts[gh] ?: 0,
                                        trailingContent = {
                                            ChannelBookmarkButton(
                                                bookmarked = true,
                                                onClick = { bookmarksStore.toggle(gh) }
                                            )
                                        },
                                        onClick = {
                                            val inRegional =
                                                availableChannels.any { it.geohash == gh }
                                            locationManager.selectManual(
                                                channel = channel,
                                                teleported = !appLocationEnabled ||
                                                    availableChannels.isEmpty() ||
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

                    if (appLocationEnabled) {
                        item(key = "location_toggle") {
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
                }

                BitchatSheetTopBar(
                    onClose = onDismiss,
                    modifier = Modifier.align(Alignment.TopCenter),
                    backgroundAlpha = topBarAlpha,
                    title = {
                        BitchatSheetTitle(
                            text = stringResource(R.string.location_channels_title)
                        )
                    }
                )
            }
        }
    }

    LifecycleResumeEffect(isPresented, appLocationEnabled, systemLocationEnabled) {
        if (isPresented) {
            val currentPermission = locationManager.syncPermissionState()
            if (appLocationEnabled &&
                systemLocationEnabled &&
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

    // Sampling management: update sampling when channels/bookmarks change
    LaunchedEffect(
        isPresented,
        availableChannels,
        bookmarks,
        appLocationEnabled
    ) {
        if (isPresented) {
            val liveLocationGeohashes =
                com.bitchat.android.geohash.GeohashNostrPrivacyPolicy.geohashesForSampling(
                    availableChannels = availableChannels,
                    bookmarks = emptyList()
                )
            viewModel.beginGeohashSampling(
                liveLocationGeohashes = liveLocationGeohashes,
                userSelectedGeohashes = bookmarks
            )
        } else {
            viewModel.endGeohashSampling()
        }
    }

    DisposableEffect(Unit) {
        onDispose { viewModel.endGeohashSampling() }
    }
}
