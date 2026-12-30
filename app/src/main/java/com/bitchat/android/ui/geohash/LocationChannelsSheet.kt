package com.bitchat.android.ui.geohash

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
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
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.core.ui.lastShown
import com.bitchat.android.geohash.GeohashBookmarksStore
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.invite.ChannelShare
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.invite.sharePlainText
import com.bitchat.android.ui.notices.NoticesViewModel
import com.bitchat.android.ui.placefeed.rememberPlaceFeedLocationAccess
import com.bitchat.android.ui.theme.BitchatMotion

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

    val state = rememberLocationChannelsState(locationManager, bookmarksStore, viewModel)
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val notices by noticesViewModel.state.collectAsStateWithLifecycle()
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

    val openMap = rememberMapPicker(onPicked = teleportToGeohash)

    val nearbyChannels = remember(state.availableChannels) {
        state.availableChannels.filter { it.level != GeohashChannelLevel.BUILDING }
    }
    val selectedChannelOutsideNearby = remember(state.selectedChannel, nearbyChannels) {
        selectedLocationChannelOutsideNearby(state.selectedChannel, nearbyChannels)
    }
    // A channel is listed once: a bookmarked one that is already on screen, nearby or as the
    // teleported channel, shows its filled bookmark there. So saving one never moves the list.
    val otherBookmarks = remember(
        state.bookmarks, nearbyChannels, selectedChannelOutsideNearby, state.locationServicesEnabled
    ) {
        bookmarksShownSeparately(
            bookmarks = state.bookmarks,
            nearby = if (state.locationServicesEnabled) nearbyChannels else emptyList(),
            teleported = selectedChannelOutsideNearby
        )
    }
    val showNearbyLoading = nearbyChannels.isEmpty() &&
        state.permissionState == LocationChannelManager.PermissionState.AUTHORIZED &&
        state.locationServicesEnabled
    val locationBlock = when {
        !state.locationServicesEnabled ||
            state.permissionState != LocationChannelManager.PermissionState.AUTHORIZED -> LocationBlock.ASK
        showNearbyLoading -> LocationBlock.SEARCHING
        else -> LocationBlock.CHANNELS
    }
    // Together, so that names from before location was switched off never end up on other places.
    val (shownChannels, shownNames) =
        lastShown((nearbyChannels to state.locationNames).takeIf { it.first.isNotEmpty() })
            ?: (nearbyChannels to state.locationNames)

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
                    nearbyPeopleSection(state, activeMeshCount, notices, onOpenNotices, locationManager, onDismiss)
                    teleportedChannelSection(
                        selectedChannelOutsideNearby, state, bookmarksStore, requestChannelShare,
                        locationManager, onDismiss
                    )
                    locationChannelsSection(
                        state = state,
                        locationBlock = locationBlock,
                        nearbyChannels = shownChannels,
                        locationNames = shownNames,
                        locationAccess = locationAccess,
                        bookmarksStore = bookmarksStore,
                        requestChannelShare = requestChannelShare,
                        locationManager = locationManager,
                        onOpenMap = openMap,
                        onDismiss = onDismiss
                    )
                    bookmarkedChannelsSection(
                        otherBookmarks, state, bookmarksStore, requestChannelShare, locationManager, onDismiss
                    )
                    placeFeedSection(onOpenPlaceFeed)
                    disableLocationSection(state, locationManager)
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

    LiveLocationRefreshEffect(isPresented, state, locationManager)
    GeohashSamplingEffect(isPresented, state, viewModel)
}

/** Opens the map picker on a geohash; [onPicked] gets the one that was chosen there. */
@Composable
private fun rememberMapPicker(onPicked: (String) -> Unit): (String) -> Unit {
    val context = LocalContext.current
    val mapPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val gh = result.data?.getStringExtra(GeohashPickerActivity.EXTRA_RESULT_GEOHASH)
            if (!gh.isNullOrBlank()) {
                onPicked(gh)
            }
        }
    }
    return { initialGeohash ->
        mapPickerLauncher.launch(
            Intent(context, GeohashPickerActivity::class.java).putExtra(
                GeohashPickerActivity.EXTRA_INITIAL_GEOHASH,
                initialGeohash
            )
        )
    }
}
