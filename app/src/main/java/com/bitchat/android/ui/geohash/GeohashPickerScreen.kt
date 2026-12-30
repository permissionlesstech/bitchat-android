package com.bitchat.android.ui.geohash

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.nostr.geohash.GeohashActivityMonitor
import com.bitchat.android.nostr.geohash.GeohashActivitySnapshot
import com.bitchat.android.ui.globe.GlobeActivityColors
import com.bitchat.android.ui.globe.GlobeState
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first

/**
 * The map picker: the globe with its live activity, and floating over it the controls and the card
 * for the place under the crosshair. It opens facing [targetLat], [targetLon].
 */
@Composable
internal fun GeohashPickerScreen(
    targetLat: Double,
    targetLon: Double,
    activityMonitor: GeohashActivityMonitor,
    onClose: () -> Unit,
    onTeleport: (String) -> Unit
) {
    val focusManager = LocalFocusManager.current
    val scope = rememberCoroutineScope()
    val state = remember { GeohashPickerState(openingGlobe(targetLat, targetLon), focusManager) }
    val globeState = state.globe
    LaunchedEffect(globeState) { globeState.attach(scope) }

    val map = rememberPickerMapData()
    val activity by activityMonitor.snapshot.collectAsState()
    val activityStatus by activityMonitor.status.collectAsState()
    PickerGlobeEffects(state, activityMonitor)

    val palette = LocalPaperPalette.current
    val activityColors = remember(palette) { pickerActivityColors(palette) }

    // The keyboard leaves little room on a small phone, so the card keeps to the field.
    val typing = WindowInsets.ime.getBottom(LocalDensity.current) > 0
    val isShortScreen = LocalConfiguration.current.screenHeightDp < 640

    // The floating controls, so the map keeps its names out from under them.
    val chromeBounds = remember { mutableStateMapOf<String, Rect>() }
    Box(
        Modifier
            .fillMaxSize()
            .background(palette.paper)
    ) {
        PickerMap(state, map, activity.channels, activityColors, obstacles = chromeBounds.values)

        // Scrims keep the floating chrome legible over bright land.
        PickerEdgeScrim(Alignment.TopCenter, palette.paper, 132.dp)
        PickerEdgeScrim(Alignment.BottomCenter, palette.paper, 220.dp)

        PickerChrome(
            topBar = {
                PickerTopBar(
                    status = activityStatus,
                    snapshot = activity,
                    onClose = onClose,
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.pageTop)
                        // Its back button centred where every page header centres its own.
                        .padding(horizontal = 16.dp, vertical = (PageHeaderHeight - PickerControlSize) / 2)
                        .onGloballyPositioned { chromeBounds["top"] = it.boundsInRoot() }
                )
            },
            zoomRail = {
                PickerZoomRail(
                    precision = globeState.precision,
                    canZoomOut = globeState.canZoomOut,
                    onZoomIn = state::zoomIn,
                    onZoomOut = state::zoomOut,
                    onWholeGlobe = state::showWholeGlobe,
                    modifier = Modifier
                        .padding(end = 16.dp)
                        .onGloballyPositioned { chromeBounds["zoom"] = it.boundsInRoot() }
                )
            },
            card = {
                PickerCard(
                    modifier = Modifier
                        .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
                        .padding(start = 16.dp, end = 16.dp, bottom = 16.dp)
                        .widthIn(max = 520.dp)
                        .onGloballyPositioned { chromeBounds["bottom"] = it.boundsInRoot() }
                ) {
                    PickerCardContent(
                        state = state,
                        activity = activity,
                        activityColors = activityColors,
                        showsBusiest = !(typing && isShortScreen),
                        onTeleport = onTeleport
                    )
                    PickerGestureHints(
                        visible = !state.hasInteracted && !typing,
                        showTapHint = activity.channels.isNotEmpty()
                    )
                }
            }
        )
    }
}

/**
 * Always opens on the whole globe, turning to face the selected location (if any) rather than
 * diving into it, so the world's activity stays in view.
 */
private fun openingGlobe(targetLat: Double, targetLon: Double): GlobeState {
    val initialPrecision = 1
    return GlobeState(
        targetLat = targetLat,
        targetLon = targetLon,
        initialPrecision = initialPrecision,
        startZoomedOut = true
    ).apply {
        introTarget = Triple(targetLat, targetLon, initialPrecision)
    }
}

/** What follows when the globe is moved by hand or comes to rest. */
@Composable
private fun PickerGlobeEffects(state: GeohashPickerState, activityMonitor: GeohashActivityMonitor) {
    val globeState = state.globe
    // Pull in the relays nearest wherever the user parks the globe.
    LaunchedEffect(globeState) {
        snapshotFlow {
            if (globeState.isInMotion) null
            else globeState.centerLat to globeState.centerLon
        }.collect { center ->
            if (center != null) {
                activityMonitor.focusOn(center.first, center.second)
            }
        }
    }
    LaunchedEffect(globeState) {
        snapshotFlow { globeState.isInteracting }.filter { it }.first()
        state.onTouched()
    }
    LaunchedEffect(globeState) {
        snapshotFlow { globeState.isInteracting }.filter { it }.collect { state.leaveField() }
    }
}

/** The channels of a tapped cluster or, without one, the place under the crosshair. */
@Composable
private fun PickerCardContent(
    state: GeohashPickerState,
    activity: GeohashActivitySnapshot,
    activityColors: GlobeActivityColors,
    showsBusiest: Boolean,
    onTeleport: (String) -> Unit
) {
    val globeState = state.globe
    AnimatedContent(
        targetState = state.cluster,
        transitionSpec = {
            fadeIn(tween(BitchatMotion.EMPHASIZED_MS)) togetherWith
                fadeOut(tween(BitchatMotion.QUICK_MS))
        },
        label = "pickerCard"
    ) { clusterGeohashes ->
        if (clusterGeohashes != null) {
            PickerClusterList(
                geohashes = clusterGeohashes,
                snapshot = activity,
                colors = activityColors,
                onPick = state::pickFromCluster,
                onDismiss = state::closeCluster
            )
        } else {
            PickerSelectionSummary(
                entry = state.entry,
                geohash = globeState.selectedGeohash,
                level = geohashLevelForLength(globeState.precision),
                coverage = geohashCoverage(globeState.precision),
                channel = activity.activityWithin(globeState.selectedGeohash),
                busiestInside = busiestInside(activity, globeState.selectedGeohash)
                    .takeIf { showsBusiest },
                colors = activityColors,
                onTeleport = onTeleport,
                onTyped = state::showOnMap,
                onPick = state::focusChannel
            )
        }
    }
}
