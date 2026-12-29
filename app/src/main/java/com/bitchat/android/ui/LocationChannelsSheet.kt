package com.bitchat.android.ui

import androidx.compose.ui.draw.clipToBounds
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import androidx.compose.ui.res.pluralStringResource
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import com.bitchat.android.mesh.BleLinkDiagnostics
import com.bitchat.android.mesh.BleRangeIndicator
import kotlinx.coroutines.delay
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.ui.notices.NoticesRow
import com.bitchat.android.ui.notices.NoticesViewModel
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperRowIconSlot
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.invite.ChannelShare
import com.bitchat.android.ui.placefeed.PlaceFeedLocationBlocker
import com.bitchat.android.ui.placefeed.rememberPlaceFeedLocationAccess
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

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
    onOpenNotices: () -> Unit,
    viewModel: ChatViewModel,
    noticesViewModel: NoticesViewModel,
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
    val notices by noticesViewModel.state.collectAsStateWithLifecycle()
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
    var pendingPrecisionShareGeohash by rememberSaveable { mutableStateOf<String?>(null) }
    val shareChannelFormat = stringResource(R.string.channel_share_payload)
    val requestChannelShare: (String) -> Unit = { gh ->
        val normalized = gh.trim().lowercase()
        if (ChannelShare.shouldWarn(normalized)) {
            pendingPrecisionShareGeohash = normalized
        } else {
            sharePlainText(context, ChannelShare.payload(normalized, shareChannelFormat))
        }
    }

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
    val locationBlock = when {
        !locationServicesEnabled ||
            permissionState != LocationChannelManager.PermissionState.AUTHORIZED -> LocationBlock.ASK
        showNearbyLoading -> LocationBlock.SEARCHING
        else -> LocationBlock.CHANNELS
    }
    // Together, so that names from before location was switched off never end up on other places.
    val (shownChannels, shownNames) = lastShown((nearbyChannels to locationNames).takeIf { it.first.isNotEmpty() })
        ?: (nearbyChannels to locationNames)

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
                    )
                ) {
                    // Every card is always an item and folds away inside it, gap included. So all
                    // of the page moves on one clock; animateItem() would trail behind the cards
                    // that change size.
                    item(key = "nearby_card") {
                        PaperCard(modifier = SectionModifier) {
                            val indicator = rememberBleRangeIndicator()
                            ChannelOptionRow(
                                title = stringResource(R.string.section_nearby),
                                subtitle = meshSubtitle(indicator, wifiAwareEnabled),
                                longRange = indicator.kind == BleRangeIndicator.Kind.LONG_RANGE,
                                isSelected = selectedChannel is ChannelID.Mesh,
                                participantCount = activeMeshCount,
                                onClick = {
                                    locationManager.select(ChannelID.Mesh)
                                    onDismiss()
                                }
                            )
                            ChannelDivider()
                            NoticesRow(state = notices, onOpen = onOpenNotices)
                        }
                    }

                    item(key = "teleported_card") {
                        PaperReveal(selectedChannelOutsideNearby) { channel ->
                            val isBookmarked = channel.geohash.lowercase() in bookmarks

                            PaperGroup(
                                modifier = SectionBelowModifier,
                                title = stringResource(R.string.cd_teleported)
                            ) {
                                ChannelOptionRow(
                                    title = geohashTitle(channel.geohash),
                                    titleIsGeohash = true,
                                    subtitle = bookmarkNames[channel.geohash]
                                        ?: levelName(channel.level),
                                    isSelected = channel == selectedChannelOutsideNearby,
                                    participantCount = geohashParticipantCounts[channel.geohash] ?: 0,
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

                    // Nearby location channels and the control for teleporting somewhere new.
                    item(key = "channels_card") {
                        Column(modifier = SectionBelowModifier) {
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
                                        ChannelDivider()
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
                                                ChannelDivider()
                                            }
                                            LocationBlock.SEARCHING -> {
                                                LocationSearchRow(
                                                    text = stringResource(R.string.finding_nearby_channels),
                                                    onRetry = locationManager::refreshChannels
                                                )
                                                ChannelDivider()
                                            }
                                            LocationBlock.CHANNELS -> shownChannels.forEach { channel ->
                                                val geohash = channel.geohash
                                                ChannelOptionRow(
                                                    title = levelName(channel.level),
                                                    subtitle = shownNames[channel.level] ?: geohashTitle(geohash),
                                                    isSelected = isChannelSelected(channel, selectedChannel),
                                                    participantCount = geohashParticipantCounts[geohash] ?: 0,
                                                    trailingContent = {
                                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                                            ChannelShareButton(
                                                                onClick = { requestChannelShare(geohash) }
                                                            )
                                                            ChannelBookmarkButton(
                                                                bookmarked = geohash in bookmarks,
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
                                                ChannelDivider()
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

                    item(key = "bookmarks_card") {
                        PaperReveal(otherBookmarks.takeIf { it.isNotEmpty() }) { shown ->
                            PaperGroup(
                                modifier = SectionBelowModifier,
                                title = stringResource(R.string.bookmarked)
                            ) {
                                PaperRevealRows(shown, itemKey = { it }, dividerInset = ChannelDividerInset) { gh ->
                                    val level = geohashLevelForLength(gh.length)
                                    val channel = GeohashChannel(level = level, geohash = gh)
                                    ChannelOptionRow(
                                        title = geohashTitle(gh),
                                        titleIsGeohash = true,
                                        subtitle = bookmarkNames[gh] ?: levelName(level),
                                        isSelected = isChannelSelected(channel, selectedChannel),
                                        participantCount = geohashParticipantCounts[gh] ?: 0,
                                        trailingContent = {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                ChannelShareButton(
                                                    onClick = { requestChannelShare(gh) }
                                                )
                                                ChannelBookmarkButton(
                                                    // Tapped again on its way out, the row comes back.
                                                    bookmarked = gh in bookmarks,
                                                    onClick = { bookmarksStore.toggle(gh) }
                                                )
                                            }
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
                        PaperCard(modifier = SectionBelowModifier) {
                            PaperRow(
                                title = stringResource(R.string.place_feed_title),
                                subtitle = stringResource(R.string.place_feed_channels_subtitle),
                                leading = { PaperRowIcon(iconRes = R.drawable.ic_spec_place_feed) },
                                trailing = { RowChevron() },
                                onClick = onOpenPlaceFeed
                            )
                        }
                    }

                    item(key = "location_toggle") {
                        PaperReveal(appLocationEnabled) {
                            // Removing access is legitimate but rarely wanted: a quiet card row in
                            // red, not a solid red button that would dominate the sheet.
                            PaperCard(
                                modifier = SectionBelowModifier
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

    if (isPresented) {
        pendingPrecisionShareGeohash?.let { gh ->
            ConfirmationDialog(
                title = stringResource(R.string.channel_share_precision_title),
                text = stringResource(R.string.channel_share_precision_message),
                confirm = R.string.channel_share_precision_confirm,
                confirmStyle = PaperButtonStyle.Primary,
                onConfirm = {
                    sharePlainText(context, ChannelShare.payload(gh, shareChannelFormat))
                },
                onDismiss = { pendingPrecisionShareGeohash = null }
            )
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

/** Everything on the page lines up at the screen margin. */
private val SectionModifier = Modifier
    .fillMaxWidth()
    .padding(horizontal = PaperSpacing.Screen)

/** For every card but the first: the gap above it comes and goes with the card. */
private val SectionBelowModifier = Modifier
    .padding(top = PaperSpacing.Group)
    .then(SectionModifier)

/** What the channels card has for the places around the user. */
private enum class LocationBlock { ASK, SEARCHING, CHANNELS }

/** Width of a row's leading mark (radio or glyph), matching [PaperRowIcon]. */
private val ChannelLeadingSize = PaperRowIconSlot

/** Divider inset under a channel row's text, after the radio. */
private val ChannelDividerInset = PaperRowIconInset

@Composable
private fun ChannelDivider() {
    PaperDivider(startInset = ChannelDividerInset)
}

/** A channel: a radio, its name, the place it covers and, when there are any, its people. */
@Composable
private fun ChannelOptionRow(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    participantCount: Int,
    longRange: Boolean = false,
    titleIsGeohash: Boolean = false,
    trailingContent: (@Composable (() -> Unit))? = null,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .padding(
                start = PaperSpacing.Card,
                end = if (trailingContent != null) 4.dp else PaperSpacing.Card,
                top = 12.dp,
                bottom = 12.dp
            ),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(ChannelLeadingSize),
            contentAlignment = Alignment.Center
        ) {
            ChannelRadio(selected = isSelected)
        }

        Spacer(modifier = Modifier.width(14.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    style = if (titleIsGeohash) {
                        PaperType.monoValue.copy(fontSize = 16.sp)
                    } else {
                        MaterialTheme.typography.bodyLarge
                    },
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (longRange) {
                    Text(
                        stringResource(R.string.mesh_long_range_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = palette.accentGreen,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
                // Zero often means that nobody has been heard yet, so only people are counted.
                PaperReveal(participantCount.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
                    AnimatedCountLabel(
                        count = count,
                        text = pluralStringResource(R.plurals.people_count, count, count),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentGreen,
                        modifier = Modifier.padding(start = 8.dp)
                    )
                }
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        if (trailingContent != null) {
            Spacer(modifier = Modifier.width(4.dp))
            trailingContent()
        }
    }
}

/** Radio mark for a channel row: a hairline ring, or solid ink with a paper centre when active. */
@Composable
private fun ChannelRadio(selected: Boolean) {
    val palette = LocalPaperPalette.current
    val fill by animatePaperColorAsState(
        targetValue = if (selected) palette.action else Color.Transparent,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "channelRadioFill"
    )
    val ring by animatePaperColorAsState(
        targetValue = if (selected) palette.action else palette.inkFaint.copy(alpha = 0.6f),
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "channelRadioRing"
    )
    Box(
        modifier = Modifier
            .size(20.dp)
            .border(1.5.dp, ring, CircleShape)
            .background(fill, CircleShape),
        contentAlignment = Alignment.Center
    ) {
        val dot by animateFloatAsState(
            targetValue = if (selected) 1f else 0f,
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "channelRadioDot"
        )
        Box(
            modifier = Modifier
                .size(7.dp)
                .graphicsLayer {
                    scaleX = dot
                    scaleY = dot
                    alpha = dot
                }
                .background(palette.onAction, CircleShape)
        )
    }
}

@Composable
private fun ChannelShareButton(
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = PaperIcons.Share,
            contentDescription = stringResource(R.string.channel_share_action),
            tint = palette.inkFaint,
            modifier = Modifier.size(19.dp)
        )
    }
}

@Composable
private fun ChannelBookmarkButton(
    bookmarked: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        PaperSwap(bookmarked) { isFilled ->
            Icon(
                painter = painterResource(
                    if (isFilled) {
                        R.drawable.ic_spec_bookmark_filled
                    } else {
                        R.drawable.ic_spec_bookmark_outline
                    }
                ),
                contentDescription = stringResource(
                    if (isFilled) R.string.cd_remove_bookmark else R.string.cd_add_bookmark
                ),
                tint = if (isFilled) palette.ink else palette.inkFaint,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// MARK: - Helper Functions

private fun geohashTitle(geohash: String): String = RtlBidiHelper.isolateLtr("#$geohash")

/** What an area of this size is called. */
@Composable
internal fun levelName(level: GeohashChannelLevel): String = stringResource(
    when (level) {
        GeohashChannelLevel.BUILDING -> R.string.location_level_building
        GeohashChannelLevel.BLOCK -> R.string.location_level_block
        GeohashChannelLevel.NEIGHBORHOOD -> R.string.location_level_neighborhood
        GeohashChannelLevel.CITY -> R.string.location_level_city
        GeohashChannelLevel.PROVINCE -> R.string.location_level_province
        GeohashChannelLevel.REGION -> R.string.location_level_region
    }
)

private fun isChannelSelected(channel: GeohashChannel, selectedChannel: ChannelID?): Boolean {
    return when (selectedChannel) {
        is ChannelID.Location -> selectedChannel.channel == channel
        else -> false
    }
}

/**
 * Returns the active location channel when it has no row in the nearby-channel list.
 *
 * This commonly happens after teleporting to a remote geohash. Keeping the selected channel in the
 * main channel card makes its selection and bookmark action available even before it is bookmarked.
 */
internal fun selectedLocationChannelOutsideNearby(
    selectedChannel: ChannelID?,
    nearbyChannels: List<GeohashChannel>
): GeohashChannel? {
    val selected = (selectedChannel as? ChannelID.Location)?.channel ?: return null
    return selected.takeUnless { active ->
        nearbyChannels.any { nearby ->
            nearby.geohash.equals(active.geohash, ignoreCase = true)
        }
    }
}

/** The bookmarks that no other section of the channel list already shows. */
internal fun bookmarksShownSeparately(
    bookmarks: List<String>,
    nearby: List<GeohashChannel>,
    teleported: GeohashChannel?
): List<String> {
    val shown = (nearby + listOfNotNull(teleported)).mapTo(mutableSetOf()) { it.geohash.lowercase() }
    return bookmarks.filterNot { it.lowercase() in shown }
}

private fun validateGeohash(geohash: String): Boolean =
    com.bitchat.android.geohash.Geohash.isValidLowercase(geohash)

internal fun channelForManualGeohash(value: String): GeohashChannel? {
    val normalized = value.trim().lowercase().replace("#", "")
    if (!validateGeohash(normalized)) return null
    return GeohashChannel(
        level = geohashLevelForLength(normalized.length),
        geohash = normalized
    )
}

private fun formatRange(meters: IntRange): String = "~${meters.first}–${meters.last}m"

/** Samples BLE radio diagnostics while the sheet is visible; a cheap in-memory read, no radio work. */
@Composable
private fun rememberBleRangeIndicator(): BleRangeIndicator {
    var indicator by remember { mutableStateOf(BleRangeIndicator.from(BleLinkDiagnostics.snapshot())) }
    LaunchedEffect(Unit) {
        while (true) {
            indicator = BleRangeIndicator.from(BleLinkDiagnostics.snapshot())
            delay(1_000)
        }
    }
    return indicator
}

@Composable
private fun meshSubtitle(indicator: BleRangeIndicator, wifiAwareEnabled: Boolean): String {
    val range = formatRange(indicator.estimatedRangeMeters)
    if (indicator.kind != BleRangeIndicator.Kind.LONG_RANGE) {
        val base = stringResource(
            if (wifiAwareEnabled) R.string.channels_nearby_wifi else R.string.channels_nearby
        )
        return if (indicator.kind == BleRangeIndicator.Kind.STANDARD_UNSUPPORTED) {
            base + "\n" + stringResource(R.string.mesh_long_range_unsupported)
        } else {
            base
        }
    }
    val base = stringResource(
        if (wifiAwareEnabled) R.string.location_bluetooth_long_range_wifi_subtitle
        else R.string.location_bluetooth_long_range_subtitle,
        range
    )
    val status = when (indicator.links) {
        BleRangeIndicator.Links.NONE -> stringResource(R.string.mesh_long_range_waiting)
        BleRangeIndicator.Links.ALL_CODED -> stringResource(R.string.mesh_long_range_all_coded)
        BleRangeIndicator.Links.SOME_CODED -> stringResource(R.string.mesh_long_range_some_coded)
        BleRangeIndicator.Links.STANDARD -> stringResource(R.string.mesh_long_range_standard_links)
    }
    return "$base\n$status"
}
