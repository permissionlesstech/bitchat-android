package com.bitchat.android.ui

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.unit.dp
import androidx.core.content.res.ResourcesCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.GeohashActivityMonitor
import com.bitchat.android.ui.globe.GlobeActivityColors
import com.bitchat.android.ui.globe.GlobeColors
import com.bitchat.android.ui.globe.GlobeMarker
import com.bitchat.android.ui.globe.GlobeMath
import com.bitchat.android.ui.globe.GlobeState
import com.bitchat.android.ui.globe.GlobeView
import com.bitchat.android.ui.globe.LandData
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

class GeohashPickerActivity : OrientationAwareActivity() {

    companion object {
        const val EXTRA_INITIAL_GEOHASH = "initial_geohash"
        const val EXTRA_RESULT_GEOHASH = "result_geohash"
    }

    private val activityMonitor by lazy { GeohashActivityMonitor(applicationContext) }

    override fun onStart() {
        super.onStart()
        if (com.bitchat.android.panic.StartupWipe.isIncompleteOnLaunch) {
            finish()
            return
        }
        activityMonitor.start()
    }

    override fun onStop() {
        if (!com.bitchat.android.panic.StartupWipe.isIncompleteOnLaunch) {
            activityMonitor.stop()
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (com.bitchat.android.panic.StartupWipe.isIncompleteOnLaunch) {
            finish()
            return
        }

        val initialGeohash = intent.getStringExtra(EXTRA_INITIAL_GEOHASH)?.trim()?.lowercase()
        var initLat = 20.0
        var initLon = 10.0

        if (!initialGeohash.isNullOrEmpty()) {
            try {
                val (lat, lon) = Geohash.decodeToCenter(initialGeohash)
                initLat = lat
                initLon = lon
            } catch (_: Throwable) {}
        } else {
            // If no initial geohash, try to use the user's coarsest location
            val locationManager = LocationChannelManager.getInstance(applicationContext)
            val channels = locationManager.availableChannels.value
            if (!channels.isNullOrEmpty()) {
                val coarsestChannel = channels.minByOrNull { it.geohash.length }
                if (coarsestChannel != null) {
                    try {
                        val (lat, lon) = Geohash.decodeToCenter(coarsestChannel.geohash)
                        initLat = lat
                        initLon = lon
                    } catch (_: Throwable) {}
                }
            }
        }

        // Always open on the whole globe, turning to face the selected location (if any) rather
        // than diving into it, so the world's activity stays in view.
        val initialPrecision = 1
        val targetLat = initLat
        val targetLon = initLon

        setContent {
            BitchatTheme {
                val context = LocalContext.current
                val scope = rememberCoroutineScope()

                val globeState = remember {
                    GlobeState(
                        targetLat = targetLat,
                        targetLon = targetLon,
                        initialPrecision = initialPrecision,
                        startZoomedOut = true
                    ).apply {
                        introTarget = Triple(targetLat, targetLon, initialPrecision)
                    }
                }

                LaunchedEffect(globeState) { globeState.attach(scope) }

                val land by produceState<List<LandData.Ring>?>(initialValue = null) {
                    value = withContext(Dispatchers.IO) { LandData.load(context) }
                }
                val borders by produceState<List<LandData.Ring>>(initialValue = emptyList()) {
                    value = withContext(Dispatchers.IO) { LandData.loadBorders(context) }
                }
                val cities by produceState<List<LandData.City>>(initialValue = emptyList()) {
                    value = withContext(Dispatchers.IO) { LandData.loadCities(context) }
                }

                val activity by activityMonitor.snapshot.collectAsState()
                val activityStatus by activityMonitor.status.collectAsState()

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

                val palette = LocalPaperPalette.current
                // Soft Paper globe: a white (or lifted charcoal) sphere on the paper, land as a
                // warm ink wash, coastlines and the selection drawn in ink. Green and orange stay
                // reserved for live activity markers.
                val globeColors = remember(palette) {
                    // A warm grey wash, a clear step darker (lighter at night) than the ocean.
                    val land = palette.inkMuted.copy(alpha = if (palette.isDark) 0.16f else 0.22f)
                        .compositeOver(palette.card)
                    GlobeColors(
                        accent = palette.ink,
                        land = land,
                        coastline = palette.ink.copy(alpha = if (palette.isDark) 0.38f else 0.34f),
                        border = palette.inkFaint.copy(alpha = if (palette.isDark) 0.45f else 0.55f),
                        oceanCenter = palette.card,
                        oceanEdge = palette.paper,
                        atmosphere = palette.ink,
                        graticule = palette.ink.copy(alpha = if (palette.isDark) 0.06f else 0.07f),
                        grid = palette.inkMuted.copy(alpha = 0.65f),
                        label = palette.inkMuted,
                        labelHalo = palette.card,
                        star = palette.inkFaint.copy(alpha = if (palette.isDark) 1f else 0.45f),
                        shade = if (palette.isDark) Color.Black else palette.shadow,
                        shadeStrength = if (palette.isDark) 0.85f else 0.28f,
                        atmosphereStrength = if (palette.isDark) 0.35f else 0.4f
                    )
                }
                val activityColors = remember(palette) {
                    GlobeActivityColors(
                        quiet = palette.inkMuted,
                        active = palette.accentGreen,
                        hot = palette.accentOrange,
                        text = palette.onInk,
                        quietText = palette.ink,
                        selection = palette.ink
                    )
                }

                val labelTypeface = remember { ResourcesCompat.getFont(context, R.font.geist_mono_medium) }
                val labelTypefaceBold = remember { ResourcesCompat.getFont(context, R.font.geist_mono_semibold) }

                // Geohashes of a tapped cluster, shown as a pick list until one is chosen.
                var cluster by remember { mutableStateOf<List<String>?>(null) }
                var hasInteracted by remember { mutableStateOf(false) }
                LaunchedEffect(globeState) {
                    snapshotFlow { globeState.isInteracting }.filter { it }.first()
                    hasInteracted = true
                }

                val entry = remember { GeohashEntry() }
                val focusManager = LocalFocusManager.current

                /** For every move of the map that does not come from the text field. */
                fun leaveField() {
                    entry.followMap()
                    focusManager.clearFocus()
                }

                LaunchedEffect(globeState) {
                    snapshotFlow { globeState.isInteracting }.filter { it }.collect { leaveField() }
                }

                fun showOnMap(geohash: String) {
                    val (lat, lon) = Geohash.decodeToCenter(geohash)
                    val zoom = GlobeMath.zoomForPrecision(geohash.length, globeState.baseRadiusPx, globeState.screenMinPx)
                    globeState.animateTo(lat, lon, zoom, geohash.length, durationMs = 650)
                }

                fun focusChannel(geohash: String) {
                    leaveField()
                    showOnMap(geohash)
                }

                fun onMarkerTap(marker: GlobeMarker) {
                    hasInteracted = true
                    if (!marker.isCluster) {
                        cluster = null
                        focusChannel(marker.primary.geohash)
                        return
                    }
                    leaveField()
                    cluster = marker.channels.map { it.geohash }
                    val (lat, lon) = marker.centroid
                    val zoom = (globeState.zoom * CLUSTER_ZOOM_STEP).coerceAtMost(GlobeMath.MAX_ZOOM)
                    globeState.animateTo(lat, lon, zoom, null, durationMs = 600)
                }

                fun join(geohash: String) {
                    if (geohash.isEmpty()) return
                    setResult(Activity.RESULT_OK, Intent().apply { putExtra(EXTRA_RESULT_GEOHASH, geohash) })
                    finish()
                }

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
                    land?.let { rings ->
                        GlobeView(
                            obstacles = chromeBounds.values,
                            state = globeState,
                            colors = globeColors,
                            land = rings,
                            borders = borders,
                            cities = cities,
                            labelTypeface = labelTypeface,
                            labelTypefaceBold = labelTypefaceBold,
                            modifier = Modifier.fillMaxSize(),
                            activity = activity.channels,
                            activityColors = activityColors,
                            onMarkerTap = ::onMarkerTap,
                            onBackgroundTap = {
                                cluster = null
                                leaveField()
                            }
                        )
                    }

                    // Scrims keep the floating chrome legible over bright land.
                    PickerEdgeScrim(Alignment.TopCenter, palette.paper, 132.dp)
                    PickerEdgeScrim(Alignment.BottomCenter, palette.paper, 220.dp)

                    PickerChrome(
                        topBar = {
                            PickerTopBar(
                                status = activityStatus,
                                snapshot = activity,
                                onClose = { finish() },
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
                                onZoomIn = {
                                    leaveField()
                                    globeState.animatePrecision(globeState.precision + 1)
                                },
                                onZoomOut = {
                                    leaveField()
                                    globeState.zoomOut()
                                },
                                onWholeGlobe = {
                                    leaveField()
                                    cluster = null
                                    globeState.animateTo(
                                        globeState.centerLat,
                                        globeState.centerLon,
                                        GlobeMath.MIN_ZOOM,
                                        1,
                                        durationMs = 700
                                    )
                                },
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
                                AnimatedContent(
                                    targetState = cluster,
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
                                            onPick = { geohash ->
                                                cluster = null
                                                focusChannel(geohash)
                                            },
                                            onDismiss = { cluster = null }
                                        )
                                    } else {
                                        PickerSelectionSummary(
                                            entry = entry,
                                            geohash = globeState.selectedGeohash,
                                            level = geohashLevelForLength(globeState.precision),
                                            coverage = geohashCoverage(globeState.precision),
                                            channel = activity.activityWithin(globeState.selectedGeohash),
                                            busiestInside = busiestInside(activity, globeState.selectedGeohash)
                                                    .takeUnless { typing && isShortScreen },
                                            colors = activityColors,
                                            onTeleport = ::join,
                                            onTyped = ::showOnMap,
                                            onPick = ::focusChannel
                                        )
                                    }
                                }
                                PickerGestureHints(
                                    visible = !hasInteracted && !typing,
                                    showTapHint = activity.channels.isNotEmpty()
                                )
                            }
                        }
                    )
                }
            }
        }
    }
}

private const val CLUSTER_ZOOM_STEP = 2.6f
