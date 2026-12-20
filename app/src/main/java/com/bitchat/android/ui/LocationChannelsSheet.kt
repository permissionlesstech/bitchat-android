package com.bitchat.android.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apartment
import androidx.compose.material.icons.filled.Business
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.HomeWork
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.LocationOff
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Public
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Terrain
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.polished.BitchatPrimaryButton
import com.bitchat.android.core.ui.component.polished.BitchatTextField
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.GroupedHorizontalMargin
import com.bitchat.android.core.ui.component.polished.GroupedRow
import com.bitchat.android.core.ui.component.polished.GroupedSection
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.StatusPill
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.net.ArtiTorManager
import com.bitchat.android.net.TorMode
import com.bitchat.android.net.TorPreferenceManager
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Leading tile of a channel row: the channel kind at rest, a green check when it is active. */
private val ChannelTileSize = 32.dp

/** Divider inset that lines up with the title of a row led by a [ChannelTileSize] tile. */
private val ChannelDividerInset = 16.dp + ChannelTileSize + 12.dp

/** Gap between consecutive grouped sections (design-system section gap). */
private val ChannelSectionGap = 24.dp

/** Tighter gap between the "Location Channels" heading and its first sub-section. */
private val ChannelSubsectionLead = 14.dp

/**
 * Pause between applying a channel selection and dismissing the sheet.
 *
 * Just enough for the active dot to land on the chosen row, so the tap is acknowledged rather than
 * answered by the sheet simply disappearing.
 */
private const val SelectionConfirmDelayMs = 180L

private const val GEOHASH_ALPHABET = "0123456789bcdefghjkmnpqrstuvwxyz"

/**
 * Channels sheet: the mesh, then location channels (teleported, bookmarked, nearby, teleport to a
 * custom geohash), then network options. The active channel is marked by a green check tile.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LocationChannelsSheet(
    isPresented: Boolean,
    onDismiss: () -> Unit,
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
    val wifiAwareEnabled by WifiAwareController.enabled.collectAsStateWithLifecycle()

    var customGeohash by remember { mutableStateOf("") }
    var customError by remember { mutableStateOf<String?>(null) }

    val teleportToGeohash: (String) -> Unit = { value ->
        val channel = channelForManualGeohash(value)
        if (channel != null) {
            customError = null
            locationManager.selectManual(channel)
            onDismiss()
        } else {
            customGeohash = value.trim().lowercase().replace("#", "")
            customError = context.getString(R.string.invalid_geohash)
        }
    }

    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val coroutineScope = rememberCoroutineScope()

    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 0.98f else 0f,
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

    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    val nearbyChannels = remember(availableChannels) {
        availableChannels.filter { it.level != GeohashChannelLevel.BUILDING }
    }
    val selectedChannelOutsideNearby = remember(selectedChannel, nearbyChannels) {
        selectedLocationChannelOutsideNearby(selectedChannel, nearbyChannels)
    }
    val showNearbyLoading = nearbyChannels.isEmpty() &&
        permissionState == LocationChannelManager.PermissionState.AUTHORIZED &&
        locationServicesEnabled
    val showPermissionDenied = locationServicesEnabled &&
        permissionState == LocationChannelManager.PermissionState.DENIED
    val showNearbyRows = locationServicesEnabled && nearbyChannels.isNotEmpty()
    val showNearbySection = !appLocationEnabled || showPermissionDenied || showNearbyRows || showNearbyLoading

    // The first sub-section under the "Location Channels" heading sits closer to it.
    val firstLocationSection = when {
        selectedChannelOutsideNearby != null -> "teleported_card"
        bookmarks.isNotEmpty() -> "bookmarks_card"
        showNearbySection -> "channels_card"
        else -> "teleport_card"
    }
    fun gapBefore(key: String): Dp =
        if (key == firstLocationSection) ChannelSubsectionLead else ChannelSectionGap

    if (isPresented) {
        BitchatBottomSheet(
            modifier = modifier,
            onDismissRequest = onDismiss,
            sheetState = sheetState,
        ) {
            // Selection is applied immediately so the active tile snaps to the new row, then the
            // sheet slides away after a beat. Long enough to register the change, short enough
            // that it never feels like waiting.
            val animatedDismiss = LocalSheetDismiss.current
            @Suppress("UNUSED_VARIABLE")
            val confirmSelectionThenDismiss: () -> Unit = {
                coroutineScope.launch {
                    delay(SelectionConfirmDelayMs)
                    animatedDismiss?.invoke() ?: onDismiss()
                }
            }

            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    // Edge-to-edge + adjustResize reports the keyboard as WindowInsets.ime —
                    // without consuming it here the list stays full-height and the teleport
                    // field can't scroll above the keyboard.
                    modifier = Modifier
                        .fillMaxSize()
                        .imePadding(),
                    contentPadding = PaddingValues(top = 72.dp, bottom = 32.dp)
                ) {
                    // Mesh: the offline channel, always first.
                    item(key = "mesh_card") {
                        val meshPeople = meshCount(viewModel)
                        GroupedSection(
                            modifier = Modifier.padding(top = 8.dp),
                            footer = stringResource(R.string.mesh_section_subtitle)
                        ) {
                            ChannelOptionRow(
                                icon = ImageVector.vectorResource(R.drawable.ic_spec_range),
                                iconTint = colorScheme.secondary,
                                title = stringResource(R.string.mesh_title),
                                peopleText = peopleCountText(meshPeople, unknownWhenEmpty = false),
                                participantCount = meshPeople,
                                details = AnnotatedString(
                                    stringResource(
                                        if (wifiAwareEnabled) {
                                            R.string.location_bluetooth_wifi_subtitle
                                        } else {
                                            R.string.location_bluetooth_subtitle
                                        },
                                        meshRangeString()
                                    )
                                ),
                                isSelected = selectedChannel is ChannelID.Mesh,
                                onClick = {
                                    locationManager.select(ChannelID.Mesh)
                                    onDismiss()
                                }
                            )
                        }
                    }

                    item(key = "location_channels_header") {
                        LocationGroupHeader(
                            title = stringResource(R.string.location_channels_heading),
                            description = stringResource(R.string.location_channels_desc),
                            modifier = Modifier.padding(top = 32.dp)
                        )
                    }

                    selectedChannelOutsideNearby?.let { channel ->
                        item(key = "teleported_card") {
                            val participantCount = geohashParticipantCounts[channel.geohash] ?: 0
                            val isBookmarked = bookmarksStore.isBookmarked(channel.geohash)

                            GroupedSection(
                                modifier = Modifier.padding(top = gapBefore("teleported_card")),
                                title = stringResource(R.string.cd_teleported)
                            ) {
                                GeohashChannelRow(
                                    geohash = channel.geohash,
                                    level = channel.level,
                                    name = bookmarkNames[channel.geohash],
                                    participantCount = participantCount,
                                    isSelected = true,
                                    iconOverride = ImageVector.vectorResource(R.drawable.ic_spec_teleport),
                                    trailing = {
                                        ChannelBookmarkButton(
                                            bookmarked = isBookmarked,
                                            onClick = { bookmarksStore.toggle(channel.geohash) }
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

                    if (bookmarks.isNotEmpty()) {
                        item(key = "bookmarks_card") {
                            GroupedSection(
                                modifier = Modifier.padding(top = gapBefore("bookmarks_card")),
                                title = stringResource(R.string.bookmarked)
                            ) {
                                bookmarks.forEachIndexed { index, gh ->
                                    if (index > 0) GroupedDivider(startInset = ChannelDividerInset)
                                    val level = levelForLength(gh.length)
                                    val channel = GeohashChannel(level = level, geohash = gh)

                                    GeohashChannelRow(
                                        geohash = gh,
                                        level = level,
                                        name = bookmarkNames[gh],
                                        participantCount = geohashParticipantCounts[gh] ?: 0,
                                        isSelected = isChannelSelected(channel, selectedChannel),
                                        trailing = {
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

                    // Nearby: channels derived from the device's coarse location, or what is
                    // needed to get them (enable location, fix the permission, wait for a fix).
                    if (showNearbySection) {
                        item(key = "channels_card") {
                            GroupedSection(
                                modifier = Modifier.padding(top = gapBefore("channels_card")),
                                title = stringResource(R.string.location_channels_nearby)
                            ) {
                                var needsDivider = false
                                if (!appLocationEnabled) {
                                    GroupedRow(
                                        title = stringResource(R.string.enable_location_services),
                                        titleColor = colorScheme.primary,
                                        leading = {
                                            IconTile(
                                                icon = Icons.Filled.MyLocation,
                                                color = colorScheme.primary,
                                                iconTint = colorScheme.onPrimary,
                                                size = ChannelTileSize
                                            )
                                        },
                                        onClick = { locationManager.enableLocationServices() }
                                    )
                                    needsDivider = true
                                }
                                if (showPermissionDenied) {
                                    if (needsDivider) GroupedDivider(startInset = ChannelDividerInset)
                                    GroupedRow(
                                        title = stringResource(R.string.open_settings),
                                        subtitle = stringResource(R.string.location_permission_denied),
                                        titleColor = colorScheme.primary,
                                        showChevron = true,
                                        leading = {
                                            IconTile(
                                                icon = Icons.Filled.LocationOff,
                                                color = colorScheme.error,
                                                iconTint = colorScheme.onError,
                                                size = ChannelTileSize
                                            )
                                        },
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
                                        }
                                    )
                                    needsDivider = true
                                }
                                if (showNearbyRows) {
                                    nearbyChannels.forEach { channel ->
                                        if (needsDivider) GroupedDivider(startInset = ChannelDividerInset)
                                        needsDivider = true
                                        val participantCount = geohashParticipantCounts[channel.geohash] ?: 0
                                        val isBookmarked = bookmarksStore.isBookmarked(channel.geohash)

                                        ChannelOptionRow(
                                            icon = levelIcon(channel.level),
                                            iconTint = colorScheme.primary,
                                            title = levelDisplayName(channel.level),
                                            peopleText = peopleCountText(
                                                participantCount,
                                                unknownWhenEmpty = channel.level.precision > 5
                                            ),
                                            participantCount = participantCount,
                                            details = geohashDetails(
                                                geohash = channel.geohash,
                                                name = locationNames[channel.level]
                                            ),
                                            isSelected = isChannelSelected(channel, selectedChannel),
                                            trailing = {
                                                ChannelBookmarkButton(
                                                    bookmarked = isBookmarked,
                                                    onClick = { bookmarksStore.toggle(channel.geohash) }
                                                )
                                            },
                                            onClick = {
                                                if (locationManager.selectNearby(channel)) {
                                                    onDismiss()
                                                }
                                            }
                                        )
                                    }
                                } else if (showNearbyLoading) {
                                    if (needsDivider) GroupedDivider(startInset = ChannelDividerInset)
                                    ChannelLoadingRow()
                                }
                            }
                        }
                    }

                    // Teleport: jump to any geohash, typed or picked on the globe.
                    item(key = "teleport_card") {
                        Column(modifier = Modifier.padding(top = gapBefore("teleport_card"))) {
                            GroupedSection(title = stringResource(R.string.teleport)) {
                                CustomGeohashPanel(
                                    customGeohash = customGeohash,
                                    hasError = customError != null,
                                    onGeohashChange = { value ->
                                        val allowed = GEOHASH_ALPHABET.toSet()
                                        customGeohash = value
                                            .lowercase()
                                            .replace("#", "")
                                            .filter { it in allowed }
                                            .take(12)
                                        customError = null
                                    },
                                    onFocusGained = {
                                        coroutineScope.launch { sheetState.expand() }
                                    },
                                    onOpenMap = {
                                        val normalized = customGeohash.trim().lowercase().replace("#", "")
                                        val initial = when {
                                            normalized.isNotBlank() -> normalized
                                            selectedChannel is ChannelID.Location ->
                                                (selectedChannel as ChannelID.Location).channel.geohash
                                            else -> ""
                                        }
                                        val intent = Intent(context, GeohashPickerActivity::class.java).apply {
                                            putExtra(GeohashPickerActivity.EXTRA_INITIAL_GEOHASH, initial)
                                        }
                                        mapPickerLauncher.launch(intent)
                                    },
                                    onTeleport = {
                                        teleportToGeohash(customGeohash)
                                    }
                                )
                            }

                            AnimatedVisibility(
                                visible = customError != null,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                                    expandVertically(
                                        tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                                    ),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                                    shrinkVertically(
                                        tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)
                                    )
                            ) {
                                // Held across the exit animation: by the time it plays, the error
                                // itself has already been cleared.
                                val shownError = remember(customError) { customError ?: "" }
                                Text(
                                    text = shownError,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colorScheme.error,
                                    modifier = Modifier.padding(
                                        start = GroupedHorizontalMargin + 4.dp,
                                        end = GroupedHorizontalMargin + 4.dp,
                                        top = 8.dp
                                    )
                                )
                            }
                        }
                    }

                    item(key = "tor_routing") {
                        val torProvider = remember { ArtiTorManager.getInstance() }
                        val torAvailable = remember { torProvider.isTorAvailable() }
                        var torMode by remember { mutableStateOf(TorPreferenceManager.get(context)) }
                        val description = stringResource(R.string.location_tor_routing_desc)
                        val unavailable = stringResource(R.string.tor_not_available_in_this_build)

                        GroupedSection(
                            modifier = Modifier.padding(top = ChannelSectionGap),
                            title = stringResource(R.string.about_network),
                            footer = if (torAvailable) description else "$description\n$unavailable"
                        ) {
                            ChannelSwitchRow(
                                icon = Icons.Filled.Security,
                                title = stringResource(R.string.location_tor_routing_title),
                                checked = torMode == TorMode.ON,
                                enabled = torAvailable,
                                badge = {
                                    StatusPill(
                                        text = stringResource(R.string.badge_recommended),
                                        color = if (torAvailable) colorScheme.primary else palette.textTertiary
                                    )
                                },
                                onCheckedChange = { enabled ->
                                    if (torAvailable) {
                                        torMode = if (enabled) TorMode.ON else TorMode.OFF
                                        TorPreferenceManager.set(context, torMode)
                                    }
                                }
                            )
                        }
                    }

                    if (appLocationEnabled) {
                        item(key = "location_toggle") {
                            GroupedSection(modifier = Modifier.padding(top = ChannelSectionGap)) {
                                GroupedRow(
                                    title = stringResource(R.string.disable_location_services),
                                    titleColor = colorScheme.error,
                                    leading = {
                                        IconTile(
                                            icon = Icons.Filled.LocationOff,
                                            color = colorScheme.error,
                                            iconTint = colorScheme.onError,
                                            size = ChannelTileSize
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
                    modifier = modifier.align(Alignment.TopCenter),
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

/** Heading that groups every location-based section below it. */
@Composable
private fun LocationGroupHeader(
    title: String,
    description: String,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = GroupedHorizontalMargin + 4.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = description,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

/**
 * A channel addressed by its geohash (teleported, bookmarked): the code is the title, set in mono,
 * with precision, coverage and any resolved place name beneath.
 */
@Composable
private fun GeohashChannelRow(
    geohash: String,
    level: GeohashChannelLevel,
    name: String?,
    participantCount: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    iconOverride: ImageVector? = null,
    trailing: (@Composable () -> Unit)? = null
) {
    val levelName = levelDisplayName(level)
    val details = remember(levelName, geohash, name) {
        buildAnnotatedString {
            append(levelName)
            append(" · ")
            append(coverageString(geohash.length))
            name?.let { append(" · ${formattedNamePrefix(level)}$it") }
        }
    }
    ChannelOptionRow(
        icon = iconOverride ?: levelIcon(level),
        iconTint = MaterialTheme.colorScheme.primary,
        title = "#$geohash",
        titleIsData = true,
        peopleText = peopleCountText(participantCount, unknownWhenEmpty = level.precision > 5),
        participantCount = participantCount,
        details = details,
        isSelected = isSelected,
        trailing = trailing,
        onClick = onClick
    )
}

/**
 * One selectable channel: a leading tile (the channel kind, or a green check when active), the
 * title, a subtitle starting with the live people count, and optional trailing actions.
 */
@Composable
private fun ChannelOptionRow(
    icon: ImageVector,
    iconTint: Color,
    title: String,
    peopleText: String,
    participantCount: Int,
    details: AnnotatedString,
    isSelected: Boolean,
    onClick: () -> Unit,
    titleIsData: Boolean = false,
    trailing: (@Composable () -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val spec = tween<Color>(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
    val rowFill by animateColorAsState(
        targetValue = if (isSelected) colorScheme.primary.copy(alpha = 0.08f) else Color.Transparent,
        animationSpec = spec,
        label = "channelRowFill"
    )
    val tileColor by animateColorAsState(
        targetValue = if (isSelected) colorScheme.primary else colorScheme.surfaceContainerHighest,
        animationSpec = spec,
        label = "channelTileFill"
    )
    val glyphColor by animateColorAsState(
        targetValue = if (isSelected) colorScheme.onPrimary else iconTint,
        animationSpec = spec,
        label = "channelTileGlyph"
    )
    val titleColor by animateColorAsState(
        targetValue = if (isSelected) colorScheme.primary else colorScheme.onSurface,
        animationSpec = spec,
        label = "channelTitle"
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(rowFill)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 60.dp)
            .padding(
                start = 16.dp,
                end = if (trailing != null) 4.dp else 16.dp,
                top = 10.dp,
                bottom = 10.dp
            ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IconTile(
            icon = if (isSelected) Icons.Filled.Check else icon,
            color = tileColor,
            iconTint = glyphColor,
            size = ChannelTileSize
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = if (titleIsData) BitchatMonoFontFamily else null,
                fontWeight = if (participantCount > 0 || isSelected) FontWeight.SemiBold else FontWeight.Medium,
                color = titleColor,
                maxLines = 1,
                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedCountLabel(
                    count = participantCount,
                    text = peopleText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (participantCount > 0) colorScheme.onSurface else colorScheme.onSurfaceVariant,
                    fontWeight = if (participantCount > 0) FontWeight.Medium else null
                )
                Text(
                    text = buildAnnotatedString {
                        append(" · ")
                        append(details)
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false)
                )
            }
        }

        trailing?.invoke()
    }
}

@Composable
private fun ChannelBookmarkButton(
    bookmarked: Boolean,
    onClick: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val description = stringResource(
        if (bookmarked) R.string.cd_remove_bookmark else R.string.cd_add_bookmark
    )
    val tint by animateColorAsState(
        targetValue = if (bookmarked) colorScheme.primary else LocalBitchatPalette.current.textTertiary,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "bookmarkTint"
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(CircleShape)
            .pressScaleClickable(onClick = onClick, onClickLabel = description),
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
            contentDescription = description,
            tint = tint,
            modifier = Modifier.size(22.dp)
        )
    }
}

@Composable
private fun ChannelLoadingRow() {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(ChannelTileSize)
                .clip(MaterialTheme.shapes.extraSmall)
                .background(colorScheme.surfaceContainerHighest),
            contentAlignment = Alignment.Center
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colorScheme.onSurfaceVariant
            )
        }
        Text(
            text = stringResource(R.string.finding_nearby_channels),
            style = MaterialTheme.typography.bodyMedium,
            color = colorScheme.onSurfaceVariant
        )
    }
}

/**
 * Teleport control: a mono geohash field with a globe-picker shortcut, and the sheet's one
 * primary action, which arms only once the input is a valid geohash.
 */
@Composable
private fun CustomGeohashPanel(
    customGeohash: String,
    hasError: Boolean,
    onGeohashChange: (String) -> Unit,
    onFocusGained: () -> Unit,
    onOpenMap: () -> Unit,
    onTeleport: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val coroutineScope = rememberCoroutineScope()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val normalized = customGeohash.trim().lowercase().replace("#", "")
    val isValid = validateGeohash(normalized)
    val openMapDescription = stringResource(R.string.cd_open_map)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(bringIntoViewRequester)
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        BitchatTextField(
            value = customGeohash,
            onValueChange = onGeohashChange,
            placeholder = stringResource(R.string.geohash_placeholder),
            monospace = true,
            isError = hasError,
            leadingIcon = {
                Text(
                    text = stringResource(R.string.hash_symbol),
                    style = MaterialTheme.typography.bodyLarge,
                    fontFamily = BitchatMonoFontFamily,
                    color = palette.textTertiary
                )
            },
            trailingIcon = {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .pressScaleClickable(onClick = onOpenMap, onClickLabel = openMapDescription),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Filled.Map,
                        contentDescription = openMapDescription,
                        tint = colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp)
                    )
                }
            },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.None,
                keyboardType = KeyboardType.Ascii,
                imeAction = ImeAction.Go
            ),
            keyboardActions = KeyboardActions(onGo = { if (isValid) onTeleport() }),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    if (!focusState.hasFocus) return@onFocusChanged
                    onFocusGained()
                    // Wait until IME insets have landed so the LazyColumn has shrunk; bringIntoView
                    // against the full-height viewport leaves the field tucked under the keyboard.
                    // Re-request once the IME animation settles — early insets are still growing.
                    coroutineScope.launch {
                        withTimeoutOrNull(750) {
                            snapshotFlow { imeInsets.getBottom(density) }
                                .first { it > 0 }
                        }
                        bringIntoViewRequester.bringIntoView()
                        delay(BitchatMotion.STANDARD_MS.toLong())
                        bringIntoViewRequester.bringIntoView()
                    }
                }
        )

        BitchatPrimaryButton(
            text = stringResource(R.string.teleport),
            onClick = onTeleport,
            enabled = isValid,
            icon = ImageVector.vectorResource(R.drawable.ic_spec_teleport),
            modifier = Modifier.fillMaxWidth()
        )
    }
}

/** Icon tile + title + "recommended" pill + switch; the whole row toggles. */
@Composable
private fun ChannelSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    badge: (@Composable () -> Unit)? = null
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { if (enabled) onCheckedChange(it) }
            )
            .heightIn(min = 56.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        IconTile(
            icon = icon,
            color = if (enabled) colorScheme.primary else colorScheme.surfaceContainerHighest,
            iconTint = if (enabled) colorScheme.onPrimary else palette.textTertiary,
            size = ChannelTileSize
        )
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) colorScheme.onSurface else palette.textTertiary,
                modifier = Modifier.weight(1f, fill = false)
            )
            badge?.invoke()
        }
        // The row owns the toggle semantics; the switch is visual only.
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}

// MARK: - Helper Functions

@Composable
private fun levelDisplayName(level: GeohashChannelLevel): String = stringResource(
    when (level) {
        GeohashChannelLevel.BUILDING -> R.string.location_level_building
        GeohashChannelLevel.BLOCK -> R.string.location_level_block
        GeohashChannelLevel.NEIGHBORHOOD -> R.string.location_level_neighborhood
        GeohashChannelLevel.CITY -> R.string.location_level_city
        GeohashChannelLevel.PROVINCE -> R.string.location_level_province
        GeohashChannelLevel.REGION -> R.string.location_level_region
    }
)

private fun levelIcon(level: GeohashChannelLevel): ImageVector = when (level) {
    GeohashChannelLevel.REGION -> Icons.Filled.Public
    GeohashChannelLevel.PROVINCE -> Icons.Filled.Terrain
    GeohashChannelLevel.CITY -> Icons.Filled.LocationCity
    GeohashChannelLevel.NEIGHBORHOOD -> Icons.Filled.HomeWork
    GeohashChannelLevel.BLOCK -> Icons.Filled.Apartment
    GeohashChannelLevel.BUILDING -> Icons.Filled.Business
}

/** "#geohash · ~coverage · ~name", with the geohash code set in mono. */
@Composable
private fun geohashDetails(geohash: String, name: String?): AnnotatedString {
    return remember(geohash, name) {
        buildAnnotatedString {
            withStyle(SpanStyle(fontFamily = BitchatMonoFontFamily)) { append("#$geohash") }
            append(" · ")
            append(coverageString(geohash.length))
            name?.let { append(" · ~$it") }
        }
    }
}

/**
 * "N people". High-precision channels can't be sampled reliably, so an empty one reads "? people"
 * rather than claiming nobody is there.
 */
@Composable
private fun peopleCountText(count: Int, unknownWhenEmpty: Boolean): String {
    val resources = LocalContext.current.resources
    return if (unknownWhenEmpty && count == 0) {
        resources.getQuantityString(R.plurals.people_count, 0, 0).replace("0", "?")
    } else {
        resources.getQuantityString(R.plurals.people_count, count, count)
    }
}

private fun meshCount(viewModel: ChatViewModel): Int {
    val myID = viewModel.myPeerID
    return viewModel.connectedPeers.value.count { it != myID }
}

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

private fun validateGeohash(geohash: String): Boolean {
    if (geohash.isEmpty() || geohash.length > 12) return false
    val allowed = GEOHASH_ALPHABET.toSet()
    return geohash.all { it in allowed }
}

internal fun channelForManualGeohash(value: String): GeohashChannel? {
    val normalized = value.trim().lowercase().replace("#", "")
    if (!validateGeohash(normalized)) return null
    return GeohashChannel(
        level = levelForLength(normalized.length),
        geohash = normalized
    )
}

private fun levelForLength(length: Int): GeohashChannelLevel {
    return when (length) {
        in 0..2 -> GeohashChannelLevel.REGION
        in 3..4 -> GeohashChannelLevel.PROVINCE
        5 -> GeohashChannelLevel.CITY
        6 -> GeohashChannelLevel.NEIGHBORHOOD
        7 -> GeohashChannelLevel.BLOCK
        8 -> GeohashChannelLevel.BUILDING
        else -> if (length > 8) GeohashChannelLevel.BUILDING else GeohashChannelLevel.BLOCK
    }
}

private fun coverageString(precision: Int): String {
    val maxMeters = when (precision) {
        2 -> 1_250_000.0
        3 -> 156_000.0
        4 -> 39_100.0
        5 -> 4_890.0
        6 -> 1_220.0
        7 -> 153.0
        8 -> 38.2
        9 -> 4.77
        10 -> 1.19
        else -> if (precision <= 1) 5_000_000.0 else 1.19 * Math.pow(0.25, (precision - 10).toDouble())
    }
    return "~${formatDistance(maxMeters / 1000.0)} km"
}

private fun formatDistance(value: Double): String {
    return when {
        value >= 100 -> String.format("%.0f", value)
        value >= 10 -> String.format("%.1f", value)
        else -> String.format("%.1f", value)
    }
}

private fun meshRangeString(): String = "~10–50m"

private fun formattedNamePrefix(level: GeohashChannelLevel): String = "~"
