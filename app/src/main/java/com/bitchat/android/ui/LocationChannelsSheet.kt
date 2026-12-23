package com.bitchat.android.ui

import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import androidx.compose.ui.res.pluralStringResource
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.navigationBars
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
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
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperRowIconSlot
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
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
    viewModel: ChatViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val locationManager = LocationChannelManager.getInstance(context)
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
                        PaperCard(modifier = SectionModifier) {
                            ChannelOptionRow(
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
                                modifier = SectionModifier,
                                title = stringResource(R.string.cd_teleported)
                            ) {
                                ChannelOptionRow(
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

                    if (locationServicesEnabled &&
                        permissionState == LocationChannelManager.PermissionState.DENIED
                    ) {
                        item(key = "permissions") {
                            // A calm card rather than a red slab: the dot says something is wrong,
                            // the button says what to do about it.
                            PaperCard(
                                modifier = SectionModifier,
                                shape = PaperShapes.CardSmall,
                                contentPadding = PaddingValues(
                                    start = PaperSpacing.Card,
                                    end = 8.dp,
                                    top = 6.dp,
                                    bottom = 6.dp
                                )
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    PaperDot(color = palette.accentRed)
                                    Text(
                                        text = stringResource(R.string.location_permission_denied),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.ink,
                                        modifier = Modifier
                                            .weight(1f)
                                            .padding(horizontal = 10.dp, vertical = 8.dp)
                                    )
                                    PaperButton(
                                        text = stringResource(R.string.open_settings),
                                        onClick = {
                                            val intent =
                                                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                                    data = Uri.fromParts(
                                                        "package",
                                                        context.packageName,
                                                        null
                                                    )
                                                }
                                            context.startActivity(intent)
                                        },
                                        style = PaperButtonStyle.Tonal,
                                        compact = true
                                    )
                                }
                            }
                        }
                    }

                    item(key = "channels_card") {
                        Column(modifier = SectionModifier) {
                            PaperSectionHeader(
                                text = stringResource(R.string.location_channels_heading)
                            )
                            if (!appLocationEnabled) {
                                Text(
                                    text = stringResource(R.string.location_channels_desc),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = palette.inkMuted,
                                    modifier = Modifier.padding(start = 6.dp, end = 6.dp, bottom = 12.dp)
                                )
                                PaperButton(
                                    text = stringResource(R.string.enable_location_services),
                                    onClick = { locationManager.enableLocationServices() },
                                    leadingIcon = PaperIcons.LocateFixed,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp)
                                )
                            }
                            PaperCard(modifier = Modifier.fillMaxWidth()) {
                                if (locationServicesEnabled) {
                                    nearbyChannels.forEach { channel ->
                                        val geohash = channel.geohash
                                        val isBookmarked = bookmarksStore.isBookmarked(geohash)
                                        ChannelOptionRow(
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
                                        ChannelDivider()
                                    }
                                    if (showNearbyLoading) {
                                        ChannelLoadingRow()
                                        ChannelDivider()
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
                                modifier = SectionModifier,
                                title = stringResource(R.string.bookmarked)
                            ) {
                                otherBookmarks.forEachIndexed { index, gh ->
                                    if (index > 0) ChannelDivider()
                                    val level = geohashLevelForLength(gh.length)
                                    val channel = GeohashChannel(level = level, geohash = gh)
                                    ChannelOptionRow(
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
                        PaperCard(modifier = SectionModifier) {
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
                                modifier = SectionModifier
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

/** Everything on the page lines up at the screen margin. */
private val SectionModifier = Modifier
    .fillMaxWidth()
    .padding(horizontal = PaperSpacing.Screen)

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
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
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
                // Zero often means that nobody has been heard yet, so only people are counted.
                if (participantCount > 0) {
                    AnimatedCountLabel(
                        count = participantCount,
                        text = pluralStringResource(
                            R.plurals.people_count, participantCount, participantCount
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = palette.accentGreen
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
        if (selected) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .background(palette.onAction, CircleShape)
            )
        }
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
        Icon(
            painter = painterResource(
                if (bookmarked) {
                    R.drawable.ic_spec_bookmark_filled
                } else {
                    R.drawable.ic_spec_bookmark_outline
                }
            ),
            contentDescription = stringResource(
                if (bookmarked) R.string.cd_remove_bookmark else R.string.cd_add_bookmark
            ),
            tint = if (bookmarked) palette.ink else palette.inkFaint,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun ChannelLoadingRow() {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier.size(ChannelLeadingSize),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(18.dp),
                strokeWidth = 2.dp,
                color = palette.inkMuted,
                trackColor = Color.Transparent
            )
        }
        Text(
            text = stringResource(R.string.finding_nearby_channels),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted
        )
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
