package com.bitchat.android.ui

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.PinDrop
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.MyLocation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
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
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.wifiaware.WifiAwareController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Pause between applying a channel selection and dismissing the sheet.
 *
 * Just enough for the active dot to land on the chosen row, so the tap is acknowledged rather than
 * answered by the sheet simply disappearing.
 */
private const val SelectionConfirmDelayMs = 180L

/**
 * Location Channels sheet, in Soft Paper: two chapters (the offline mesh, then location channels)
 * each opened by a sans title and one muted line, with their choices in white cards under mono
 * labels. The active channel is the one row whose radio is solid ink.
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

    if (isPresented) {
        BitchatBottomSheet(
            modifier = modifier,
            onDismissRequest = onDismiss,
            sheetState = sheetState,
        ) {
            // Selection is applied immediately so the active dot snaps to the new row, then the
            // sheet slides away after a beat. Long enough to register the change, short enough
            // that it never feels like waiting.
            val animatedDismiss = LocalSheetDismiss.current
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
                    contentPadding = PaddingValues(top = 72.dp, bottom = 32.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    // Mesh chapter: title + offline subtitle, then the one mesh option.
                    item(key = "mesh_card") {
                        Column(modifier = Modifier.padding(horizontal = PaperSpacing.Screen)) {
                            ChapterHeader(
                                iconRes = R.drawable.ic_spec_range,
                                title = stringResource(R.string.mesh_title),
                                subtitle = stringResource(R.string.mesh_section_subtitle),
                                modifier = Modifier.padding(top = 8.dp)
                            )
                            PaperCard(modifier = Modifier.fillMaxWidth()) {
                                ChannelOptionRow(
                                    title = meshTitleWithCount(viewModel),
                                    subtitle = stringResource(
                                        if (wifiAwareEnabled) {
                                            R.string.location_bluetooth_wifi_subtitle
                                        } else {
                                            R.string.location_bluetooth_subtitle
                                        },
                                        meshRangeString()
                                    ),
                                    subtitleIsMachineValue = false,
                                    isSelected = selectedChannel is ChannelID.Mesh,
                                    participantCount = meshCount(viewModel),
                                    titleBold = meshCount(viewModel) > 0,
                                    onClick = {
                                        locationManager.select(ChannelID.Mesh)
                                        onDismiss()
                                    }
                                )
                            }
                        }
                    }

                    item(key = "location_channels_header") {
                        ChapterHeader(
                            iconRes = R.drawable.ic_spec_globe,
                            title = stringResource(R.string.location_channels_heading),
                            subtitle = stringResource(R.string.location_channels_desc),
                            modifier = Modifier.padding(
                                start = PaperSpacing.Screen,
                                end = PaperSpacing.Screen,
                                top = ChapterGap
                            )
                        )
                    }

                    selectedChannelOutsideNearby?.let { channel ->
                        item(key = "teleported_card") {
                            val coverage = coverageString(channel.geohash.length)
                            val name = bookmarkNames[channel.geohash]
                            val subtitle = "#${channel.geohash} · $coverage" +
                                (name?.let { " · ${formattedNamePrefix(channel.level)}$it" } ?: "")
                            val participantCount = geohashParticipantCounts[channel.geohash] ?: 0
                            val isBookmarked = bookmarksStore.isBookmarked(channel.geohash)

                            PaperGroup(
                                modifier = Modifier.padding(
                                    start = PaperSpacing.Screen,
                                    end = PaperSpacing.Screen,
                                    bottom = PaperSpacing.Group
                                ),
                                title = stringResource(R.string.cd_teleported)
                            ) {
                                ChannelOptionRow(
                                    title = geohashHashTitleWithCount(
                                        channel.geohash,
                                        participantCount
                                    ),
                                    subtitle = subtitle,
                                    isSelected = true,
                                    participantCount = participantCount,
                                    titleBold = participantCount > 0,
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

                    if (bookmarks.isNotEmpty()) {
                        item(key = "bookmarks_card") {
                            PaperGroup(
                                modifier = Modifier.padding(
                                    start = PaperSpacing.Screen,
                                    end = PaperSpacing.Screen,
                                    bottom = PaperSpacing.Group
                                ),
                                title = stringResource(R.string.bookmarked)
                            ) {
                                bookmarks.forEachIndexed { index, gh ->
                                    if (index > 0) ChannelDivider()
                                    val level = levelForLength(gh.length)
                                    val channel = GeohashChannel(level = level, geohash = gh)
                                    val coverage = coverageString(gh.length)
                                    val name = bookmarkNames[gh]
                                    val subtitle = "#$gh · $coverage" +
                                        (name?.let { " · ${formattedNamePrefix(level)}$it" } ?: "")
                                    val participantCount = geohashParticipantCounts[gh] ?: 0

                                    ChannelOptionRow(
                                        title = geohashHashTitleWithCount(gh, participantCount),
                                        subtitle = subtitle,
                                        isSelected = isChannelSelected(channel, selectedChannel),
                                        participantCount = participantCount,
                                        titleBold = participantCount > 0,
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

                    if (locationServicesEnabled &&
                        permissionState == LocationChannelManager.PermissionState.DENIED
                    ) {
                        item(key = "permissions") {
                            // A calm card rather than a red slab: the dot says something is wrong,
                            // the button says what to do about it.
                            PaperCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = PaperSpacing.Screen,
                                        end = PaperSpacing.Screen,
                                        bottom = PaperSpacing.Group
                                    ),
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

                    // Nearby location channels and the control for teleporting somewhere new.
                    item(key = "channels_card") {
                        Column(modifier = Modifier.padding(horizontal = PaperSpacing.Screen)) {
                            PaperSectionHeader(
                                text = stringResource(R.string.location_channels_nearby)
                            )
                            if (!appLocationEnabled) {
                                PaperButton(
                                    text = stringResource(R.string.enable_location_services),
                                    onClick = { locationManager.enableLocationServices() },
                                    leadingIcon = Icons.Outlined.MyLocation,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(bottom = 12.dp)
                                )
                            }
                            PaperCard(modifier = Modifier.fillMaxWidth()) {
                                if (locationServicesEnabled) {
                                    if (nearbyChannels.isNotEmpty()) {
                                        nearbyChannels.forEachIndexed { index, channel ->
                                            if (index > 0) ChannelDivider()
                                            val coverage = coverageString(channel.geohash.length)
                                            val nameBase = locationNames[channel.level]
                                            val namePart = nameBase?.let { formattedNamePrefix(channel.level) + it }
                                            val subtitlePrefix = "#${channel.geohash} · $coverage"
                                            val participantCount = geohashParticipantCounts[channel.geohash] ?: 0
                                            val isBookmarked = bookmarksStore.isBookmarked(channel.geohash)

                                            ChannelOptionRow(
                                                title = geohashTitleWithCount(channel, participantCount),
                                                subtitle = subtitlePrefix + (namePart?.let { " · $it" } ?: ""),
                                                isSelected = isChannelSelected(channel, selectedChannel),
                                                participantCount = participantCount,
                                                titleBold = participantCount > 0,
                                                trailingContent = {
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
                                        PaperDivider()
                                    } else if (showNearbyLoading) {
                                        ChannelLoadingRow()
                                        PaperDivider()
                                    }
                                }

                                CustomGeohashRow(
                                    customGeohash = customGeohash,
                                    onGeohashChange = { value ->
                                        val allowed = "0123456789bcdefghjkmnpqrstuvwxyz".toSet()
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
                                    color = palette.accentRed,
                                    modifier = Modifier.padding(start = 6.dp, end = 6.dp, top = 8.dp)
                                )
                            }
                        }
                    }

                    item(key = "tor_routing") {
                        val torProvider = remember { ArtiTorManager.getInstance() }
                        val torAvailable = remember { torProvider.isTorAvailable() }
                        var torMode by remember { mutableStateOf(TorPreferenceManager.get(context)) }

                        PaperGroup(
                            modifier = Modifier.padding(
                                start = PaperSpacing.Screen,
                                end = PaperSpacing.Screen,
                                top = PaperSpacing.Group
                            ),
                            title = stringResource(R.string.about_network),
                            footer = if (!torAvailable) {
                                stringResource(R.string.tor_not_available_in_this_build)
                            } else {
                                null
                            }
                        ) {
                            ChannelSettingsToggleRow(
                                icon = Icons.Filled.Security,
                                title = stringResource(R.string.location_tor_routing_title),
                                subtitle = stringResource(R.string.location_tor_routing_desc),
                                checked = torMode == TorMode.ON,
                                enabled = torAvailable,
                                statusIndicator = {
                                    PaperBadge(text = stringResource(R.string.badge_recommended))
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
                            // Removing access is legitimate but rarely wanted: a quiet card row in
                            // red, not a solid red button that would dominate the sheet.
                            PaperCard(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(
                                        start = PaperSpacing.Screen,
                                        end = PaperSpacing.Screen,
                                        top = PaperSpacing.Group
                                    )
                            ) {
                                PaperRow(
                                    title = stringResource(R.string.disable_location_services),
                                    titleColor = palette.accentRed,
                                    leading = {
                                        PaperRowIcon(
                                            icon = Icons.Outlined.LocationOff,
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
                    modifier = modifier.align(Alignment.TopCenter),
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

/** Space above a chapter title: a step more than between groups, so chapters read as such. */
private val ChapterGap = 28.dp

/** Width of a row's leading tile (radio or glyph), matching [PaperRowIcon]. */
private val ChannelLeadingSize = 36.dp

/** Divider inset under a channel row's text, after the radio tile. */
private val ChannelDividerInset = PaperSpacing.Card + ChannelLeadingSize + 14.dp

@Composable
private fun ChannelDivider() {
    PaperDivider(startInset = ChannelDividerInset)
}

/**
 * Opens one of the sheet's two chapters: a glyph tile, a sans title and one muted line.
 * Hierarchy, top down: chapter (sans), group (mono label), row.
 */
@Composable
private fun ChapterHeader(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String?,
    modifier: Modifier = Modifier
) {
    val palette = LocalBitchatPalette.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, bottom = 14.dp)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .background(palette.sunken, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = palette.ink,
                modifier = Modifier.size(21.dp)
            )
        }
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = palette.ink
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }
    }
}

/**
 * Single channel option: a radio tile, a sans title with its people count as a mono label, and a
 * subtitle (geohash and coverage as machine values). The active channel's radio is solid ink.
 */
@Composable
private fun ChannelOptionRow(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    participantCount: Int,
    titleBold: Boolean = false,
    subtitleIsMachineValue: Boolean = true,
    trailingContent: (@Composable (() -> Unit))? = null,
    onClick: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val (baseTitle, countSuffix) = splitTitleAndCount(title)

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
                    text = baseTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (titleBold || isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = palette.ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )
                countSuffix?.let { count ->
                    // People here is a live signal: green once anyone is around.
                    AnimatedCountLabel(
                        count = participantCount,
                        text = count.uppercase(),
                        style = PaperType.monoLabel,
                        color = if (participantCount > 0) palette.accentGreen else palette.inkFaint
                    )
                }
            }
            Text(
                text = subtitle,
                style = if (subtitleIsMachineValue) PaperType.monoValue else MaterialTheme.typography.bodySmall,
                color = palette.inkMuted,
                maxLines = 2,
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
    val palette = LocalBitchatPalette.current
    val fill by animateColorAsState(
        targetValue = if (selected) palette.ink else Color.Transparent,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "channelRadioFill"
    )
    val ring by animateColorAsState(
        targetValue = if (selected) palette.ink else palette.inkFaint.copy(alpha = 0.6f),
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
                    .background(palette.onInk, CircleShape)
            )
        }
    }
}

@Composable
private fun ChannelBookmarkButton(
    bookmarked: Boolean,
    onClick: () -> Unit
) {
    val palette = LocalBitchatPalette.current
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
    val palette = LocalBitchatPalette.current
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

/**
 * Teleport / custom geohash control, the last row of the nearby card: a pin tile, an inline mono
 * field, the map button and a Teleport pill that turns solid ink once the geohash is valid.
 */
@Composable
private fun CustomGeohashRow(
    customGeohash: String,
    onGeohashChange: (String) -> Unit,
    onFocusGained: () -> Unit,
    onOpenMap: () -> Unit,
    onTeleport: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val density = LocalDensity.current
    val imeInsets = WindowInsets.ime
    val coroutineScope = rememberCoroutineScope()
    val bringIntoViewRequester = remember { BringIntoViewRequester() }
    val normalized = customGeohash.trim().lowercase().replace("#", "")
    val isValid = validateGeohash(normalized)

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .bringIntoViewRequester(bringIntoViewRequester)
            .padding(start = PaperSpacing.Card, end = 12.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperRowIcon(icon = Icons.Filled.PinDrop)

        Spacer(modifier = Modifier.width(14.dp))

        Text(
            text = stringResource(R.string.hash_symbol),
            style = PaperType.monoValue,
            fontSize = 15.sp,
            color = palette.inkFaint
        )

        Spacer(modifier = Modifier.width(4.dp))

        BasicTextField(
            value = customGeohash,
            onValueChange = onGeohashChange,
            textStyle = PaperType.monoValue.copy(fontSize = 15.sp, color = palette.ink),
            cursorBrush = SolidColor(palette.ink),
            singleLine = true,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { focusState ->
                    if (!focusState.isFocused) return@onFocusChanged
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
                },
            decorationBox = { inner ->
                if (customGeohash.isEmpty()) {
                    Text(
                        text = stringResource(R.string.geohash_placeholder),
                        style = PaperType.monoValue,
                        fontSize = 15.sp,
                        color = palette.inkFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                inner()
            }
        )

        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            PaperIconButton(
                icon = Icons.Filled.Map,
                contentDescription = stringResource(R.string.cd_open_map),
                onClick = onOpenMap,
                elevated = false,
                container = palette.sunken
            )
        }

        // Arms (solid ink) on the keystroke that completes a valid geohash.
        PaperButton(
            text = stringResource(R.string.teleport),
            onClick = onTeleport,
            enabled = isValid,
            style = if (isValid) PaperButtonStyle.Primary else PaperButtonStyle.Tonal,
            compact = true
        )
    }
}

/** A settings toggle row: the whole row toggles; the ink switch only shows the state. */
@Composable
private fun ChannelSettingsToggleRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    enabled: Boolean = true,
    statusIndicator: (@Composable () -> Unit)? = null
) {
    val palette = LocalBitchatPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = { if (enabled) onCheckedChange(it) }
            )
            .padding(horizontal = PaperSpacing.Card, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        PaperRowIcon(
            icon = icon,
            tint = if (enabled) palette.ink else palette.inkFaint
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                    color = if (enabled) palette.ink else palette.inkFaint,
                    modifier = Modifier.weight(1f, fill = false)
                )
                statusIndicator?.invoke()
            }
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = if (enabled) palette.inkMuted else palette.inkFaint
            )
        }
        PaperSwitch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled
        )
    }
}

// MARK: - Helper Functions

/** Separates the channel name from the animated people-count label in composed titles. */
private const val TITLE_COUNT_SEP = '\u001F'

private fun splitTitleAndCount(title: String): Pair<String, String?> {
    val sep = title.indexOf(TITLE_COUNT_SEP)
    if (sep != -1) {
        return Pair(title.substring(0, sep), title.substring(sep + 1).ifEmpty { null })
    }
    // Legacy "[n people]" form
    val lastBracketIndex = title.lastIndexOf('[')
    return if (lastBracketIndex != -1) {
        val count = title.substring(lastBracketIndex + 1).removeSuffix("]")
        Pair(title.substring(0, lastBracketIndex).trim(), count.ifEmpty { null })
    } else {
        Pair(title, null)
    }
}

@Composable
private fun meshTitleWithCount(viewModel: ChatViewModel): String {
    val meshCount = meshCount(viewModel)
    val ctx = LocalContext.current
    val peopleText = ctx.resources.getQuantityString(R.plurals.people_count, meshCount, meshCount)
    val meshLabel = stringResource(R.string.mesh_title)
    return "$meshLabel$TITLE_COUNT_SEP$peopleText"
}

private fun meshCount(viewModel: ChatViewModel): Int {
    val myID = viewModel.myPeerID
    return viewModel.connectedPeers.value.count { it != myID }
}

@Composable
private fun geohashTitleWithCount(channel: GeohashChannel, participantCount: Int): String {
    val ctx = LocalContext.current
    val isHighPrecision = channel.level.precision > 5
    val peopleText = if (isHighPrecision && participantCount == 0) {
        ctx.resources.getQuantityString(R.plurals.people_count, 0, 0).replace("0", "?")
    } else {
        ctx.resources.getQuantityString(R.plurals.people_count, participantCount, participantCount)
    }
    val levelName = when (channel.level) {
        GeohashChannelLevel.BUILDING -> "Building"
        GeohashChannelLevel.BLOCK -> stringResource(R.string.location_level_block)
        GeohashChannelLevel.NEIGHBORHOOD -> stringResource(R.string.location_level_neighborhood)
        GeohashChannelLevel.CITY -> stringResource(R.string.location_level_city)
        GeohashChannelLevel.PROVINCE -> stringResource(R.string.location_level_province)
        GeohashChannelLevel.REGION -> stringResource(R.string.location_level_region)
    }
    return "$levelName$TITLE_COUNT_SEP$peopleText"
}

@Composable
private fun geohashHashTitleWithCount(geohash: String, participantCount: Int): String {
    val ctx = LocalContext.current
    val level = levelForLength(geohash.length)
    val isHighPrecision = level.precision > 5
    val peopleText = if (isHighPrecision && participantCount == 0) {
        ctx.resources.getQuantityString(R.plurals.people_count, 0, 0).replace("0", "?")
    } else {
        ctx.resources.getQuantityString(R.plurals.people_count, participantCount, participantCount)
    }
    return "#$geohash$TITLE_COUNT_SEP$peopleText"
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
    val allowed = "0123456789bcdefghjkmnpqrstuvwxyz".toSet()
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
