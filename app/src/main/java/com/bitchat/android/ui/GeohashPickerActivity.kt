package com.bitchat.android.ui

import com.bitchat.android.ui.geohash.GeohashEntry
import com.bitchat.android.ui.geohash.geohashCoverage
import com.bitchat.android.ui.geohash.geohashLevelForLength
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import com.bitchat.android.core.ui.component.sheet.pageTop
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.Layout
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.expandVertically
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import androidx.compose.ui.geometry.Rect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.BasicTextField
import com.bitchat.android.util.RtlBidiHelper
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.res.ResourcesCompat
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.GeohashActivityMonitor
import com.bitchat.android.nostr.GeohashActivitySnapshot
import com.bitchat.android.nostr.GeohashChannelActivity
import com.bitchat.android.nostr.estimateDistinctPeople
import com.bitchat.android.ui.globe.GlobeActivityColors
import com.bitchat.android.ui.globe.GlobeColors
import com.bitchat.android.ui.globe.GlobeMath
import com.bitchat.android.ui.globe.GlobeMarker
import com.bitchat.android.ui.globe.GlobeState
import com.bitchat.android.ui.globe.GlobeView
import com.bitchat.android.ui.globe.LandData
import com.bitchat.android.ui.globe.compactCount
import com.bitchat.android.ui.globe.markerColor
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
                    AnimatedVisibility(
                        visible = land != null,
                        enter = fadeIn(tween(BitchatMotion.EMPHASIZED_MS))
                    ) {
                        GlobeView(
                            obstacles = chromeBounds.values,
                            state = globeState,
                            colors = globeColors,
                            land = land.orEmpty(),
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
                    EdgeScrim(Alignment.TopCenter, palette.paper, 132.dp)
                    EdgeScrim(Alignment.BottomCenter, palette.paper, 220.dp)

                    PickerChrome(
                        topBar = {
                            PickerTopBar(
                                status = activityStatus,
                                snapshot = activity,
                                onClose = { finish() },
                                modifier = Modifier
                                    .windowInsetsPadding(WindowInsets.pageTop)
                                    // Its back button centred where every page header centres its own.
                                    .padding(horizontal = 16.dp, vertical = (PageHeaderHeight - ControlSize) / 2)
                                    .onGloballyPositioned { chromeBounds["top"] = it.boundsInRoot() }
                            )
                        },
                        zoomRail = {
                            ZoomRail(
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
                                        ClusterList(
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
                                        SelectionSummary(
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
                                GestureHints(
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

/**
 * Places the floating controls over the map: the bar on top, the card at the bottom, and the zoom
 * buttons halfway down the side. Where the card would cover the buttons, as on a small phone,
 * they move up above it. Without room for them, as with the keyboard open, they fade out.
 */
@Composable
private fun PickerChrome(
    topBar: @Composable () -> Unit,
    zoomRail: @Composable () -> Unit,
    card: @Composable () -> Unit
) {
    var railFits by remember { mutableStateOf<Boolean?>(null) }
    val railAlpha = remember { Animatable(0f) }
    var isRailSet by remember { mutableStateOf(false) }
    LaunchedEffect(railFits) {
        val target = if (railFits ?: return@LaunchedEffect) 1f else 0f
        // The first layout only finds out whether they are there; that is no change to show.
        if (isRailSet) railAlpha.animateTo(target, tween(BitchatMotion.STANDARD_MS)) else railAlpha.snapTo(target)
        isRailSet = true
    }
    Layout(contents = listOf(topBar, zoomRail, card), modifier = Modifier.fillMaxSize()) { slots, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val bar = slots[0].map { it.measure(loose) }
        val rail = slots[1].map { it.measure(loose) }
        val cards = slots[2].map { it.measure(loose) }
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        layout(width, height) {
            val gap = 12.dp.roundToPx()
            val cardTop = height - (cards.maxOfOrNull { it.height } ?: 0)
            val cardEnd = (width + (cards.maxOfOrNull { it.width } ?: 0)) / 2
            bar.forEach { it.placeRelative(0, 0) }
            cards.forEach { it.placeRelative((width - it.width) / 2, height - it.height) }
            rail.forEach {
                val x = width - it.width
                val lowest = (if (x < cardEnd) cardTop - gap else height) - it.height
                val y = ((height - it.height) / 2).coerceAtMost(lowest)
                val highest = bar.maxOfOrNull { top -> top.height } ?: 0
                railFits = y >= highest
                // Out of room they wait under the bar until they have faded.
                if (y >= highest || railAlpha.value > 0f) {
                    it.placeRelativeWithLayer(x, y.coerceAtLeast(highest)) { alpha = railAlpha.value }
                }
            }
        }
    }
}

private const val CLUSTER_ZOOM_STEP = 2.6f
private val ChromeShape = PaperShapes.Card
private val ControlSize = 44.dp

@Composable
private fun BoxScope.EdgeScrim(alignment: Alignment, color: Color, height: Dp) {
    val top = alignment == Alignment.TopCenter
    Box(
        Modifier
            .align(alignment)
            .fillMaxWidth()
            .height(height)
            .background(
                Brush.verticalGradient(
                    if (top) listOf(color.copy(alpha = 0.72f), Color.Transparent)
                    else listOf(Color.Transparent, color.copy(alpha = 0.78f))
                )
            )
    )
}

/**
 * Floating surface shared by every piece of picker chrome: a white card (lifted charcoal at night)
 * with the Soft Paper floating shadow. Opaque on purpose: a translucent surface lets its own
 * shadow show through as a muddy inner box.
 */
@Composable
private fun ChromeSurface(
    modifier: Modifier = Modifier,
    shape: androidx.compose.ui.graphics.Shape = ChromeShape,
    content: @Composable () -> Unit
) {
    Box(
        modifier = modifier.paperCard(shape = shape, elevation = PaperElevation.Floating),
        propagateMinConstraints = true
    ) {
        content()
    }
}

@Composable
private fun PickerTopBar(
    status: GeohashActivityMonitor.Status,
    snapshot: GeohashActivitySnapshot,
    onClose: () -> Unit,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperIconButton(
            icon = PaperIcons.ArrowLeft,
            contentDescription = stringResource(R.string.back),
            onClick = onClose,
            size = ControlSize,
            iconSize = 20.dp
        )
        Spacer(Modifier.weight(1f))
        LiveActivityChip(status = status, snapshot = snapshot)
    }
}

/** `● LIVE  💬 20  👤 202`, the at-a-glance pulse of the whole map. */
@Composable
private fun LiveActivityChip(
    status: GeohashActivityMonitor.Status,
    snapshot: GeohashActivitySnapshot
) {
    val palette = LocalPaperPalette.current
    val live = status == GeohashActivityMonitor.Status.LIVE
    // Green only when connected; a failure is red; connecting is a breathing neutral.
    val dotColor = when (status) {
        GeohashActivityMonitor.Status.LIVE -> palette.accentGreen
        GeohashActivityMonitor.Status.CONNECTING -> palette.inkFaint
        GeohashActivityMonitor.Status.OFFLINE -> palette.accentRed
    }
    val breathe = if (status != GeohashActivityMonitor.Status.OFFLINE) {
        rememberInfiniteTransition(label = "liveDot").animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(900, easing = FastOutSlowInEasing), RepeatMode.Reverse),
            label = "liveDotAlpha"
        )
    } else {
        null
    }
    val description = stringResource(R.string.cd_globe_activity, snapshot.activeChats, snapshot.totalOnline)
    ChromeSurface(
        shape = PaperShapes.Pill,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description }
    ) {
        Row(
            modifier = Modifier
                .height(ControlSize)
                .padding(horizontal = 16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                Modifier
                    .size(8.dp)
                    .graphicsLayer { alpha = breathe?.value ?: 1f }
                    .background(dotColor, CircleShape)
            )
            Spacer(Modifier.width(10.dp))
            PaperSwap(status) { shown ->
                MonoLabel(
                    text = stringResource(
                        when (shown) {
                            GeohashActivityMonitor.Status.LIVE -> R.string.globe_live
                            GeohashActivityMonitor.Status.CONNECTING -> R.string.globe_connecting
                            GeohashActivityMonitor.Status.OFFLINE -> R.string.globe_offline
                        }
                    ),
                    style = PaperType.monoSection,
                    color = if (shown == GeohashActivityMonitor.Status.LIVE) palette.ink else palette.inkMuted
                )
            }
            PaperReveal(
                snapshot.takeIf { live || it.channels.isNotEmpty() },
                style = PaperRevealStyle.Inline
            ) { shown ->
                Row(
                    modifier = Modifier.padding(start = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    StatValue(PaperIcons.MessageCircle, compactCount(shown.activeChats))
                    StatValue(PaperIcons.User, compactCount(shown.totalOnline))
                }
            }
        }
    }
}

/** A glyph and a count: counts are machine values, so they are mono. */
@Composable
private fun StatValue(
    icon: ImageVector,
    value: String,
    tint: Color = LocalPaperPalette.current.inkFaint,
    textColor: Color = LocalPaperPalette.current.ink
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        // Digits change in place; only a wider or narrower number has to make room.
        PaperSwap(value, contentKey = { it.length }) { shown ->
            Text(
                text = shown,
                style = PaperType.monoValue,
                fontWeight = FontWeight.Medium,
                fontSize = 13.sp,
                color = textColor
            )
        }
    }
}

@Composable
private fun ZoomRail(
    precision: Int,
    canZoomOut: Boolean,
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    onWholeGlobe: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PaperIconButton(
            icon = PaperIcons.Globe,
            contentDescription = stringResource(R.string.cd_show_whole_globe),
            onClick = onWholeGlobe,
            size = ControlSize,
            iconSize = 20.dp
        )
        ChromeSurface(shape = PaperShapes.Pill) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val canZoomIn = precision < GlobeMath.MAX_PRECISION
                IconButton(
                    onClick = onZoomIn,
                    enabled = canZoomIn,
                    modifier = Modifier.size(ControlSize)
                ) {
                    Icon(
                        PaperIcons.Plus,
                        contentDescription = stringResource(R.string.cd_increase_precision),
                        tint = railIconTint(canZoomIn)
                    )
                }
                Box(
                    Modifier
                        .width(18.dp)
                        .height(1.dp)
                        .background(palette.hairline)
                )
                // Current geohash length: the "zoom level" the + and − buttons step through.
                Text(
                    text = precision.toString(),
                    style = PaperType.monoValue,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                    color = palette.ink,
                    modifier = Modifier.padding(vertical = 8.dp)
                )
                Box(
                    Modifier
                        .width(18.dp)
                        .height(1.dp)
                        .background(palette.hairline)
                )
                IconButton(
                    onClick = onZoomOut,
                    enabled = canZoomOut,
                    modifier = Modifier.size(ControlSize)
                ) {
                    Icon(
                        PaperIcons.Minus,
                        contentDescription = stringResource(R.string.cd_decrease_precision),
                        tint = railIconTint(canZoomOut)
                    )
                }
            }
        }
    }
}

/** An explicit tint overrides IconButton's disabled colour, so dim it here. */
@Composable
private fun railIconTint(enabled: Boolean): Color =
    LocalPaperPalette.current.ink.copy(alpha = if (enabled) 1f else DISABLED_ICON_ALPHA)

/** First-run gesture coaching in the card, so it covers none of the map. Gone once it is touched. */
@Composable
private fun GestureHints(visible: Boolean, showTapHint: Boolean) {
    var timedOut by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(GESTURE_HINT_TIMEOUT_MS)
        timedOut = true
    }
    AnimatedVisibility(
        visible = visible && !timedOut,
        enter = fadeIn(tween(BitchatMotion.EMPHASIZED_MS)) + expandVertically(tween(BitchatMotion.EMPHASIZED_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(tween(BitchatMotion.STANDARD_MS))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            GestureHint(PaperIcons.Rotate3d, stringResource(R.string.globe_hint_drag))
            Spacer(Modifier.width(16.dp))
            GestureHint(PaperIcons.ZoomIn, stringResource(R.string.globe_hint_pinch))
            PaperReveal(showTapHint, style = PaperRevealStyle.Inline) {
                Box(Modifier.padding(start = 16.dp)) {
                    GestureHint(PaperIcons.Pointer, stringResource(R.string.globe_hint_tap))
                }
            }
        }
    }
}

private const val GESTURE_HINT_TIMEOUT_MS = 12_000L
/** Material's disabled content alpha. */
private const val DISABLED_ICON_ALPHA = 0.38f

@Composable
private fun GestureHint(icon: ImageVector, label: String) {
    val palette = LocalPaperPalette.current
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Icon(icon, contentDescription = null, tint = palette.ink, modifier = Modifier.size(15.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = palette.inkMuted,
            maxLines = 1
        )
    }
}

@Composable
private fun PickerCard(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    ChromeSurface(modifier = modifier.fillMaxWidth(), shape = PaperShapes.Card) {
        Column(Modifier.padding(PaperSpacing.Card + 2.dp)) { content() }
    }
}

/**
 * The cell under the crosshair: its geohash, which can also be typed, its level and coverage, its
 * activity, and the button that takes you there.
 */
@Composable
private fun SelectionSummary(
    entry: GeohashEntry,
    geohash: String,
    level: GeohashChannelLevel,
    coverage: String,
    channel: GeohashChannelActivity?,
    busiestInside: GeohashChannelActivity?,
    colors: GlobeActivityColors,
    onTeleport: (String) -> Unit,
    /** Shows a typed place on the map. */
    onTyped: (String) -> Unit,
    /** Goes to a place that was tapped. */
    onPick: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    val focusManager = LocalFocusManager.current
    val target = entry.target(geohash)
    LaunchedEffect(entry.typed) {
        val place = entry.typed?.takeIf(Geohash::isValidLowercase) ?: return@LaunchedEffect
        // Turns the globe once the typing pauses, not on every key.
        delay(TYPING_PAUSE_MS)
        onTyped(place)
    }
    Column {
        GeohashField(
            value = entry.text(geohash),
            onValueChange = entry::type,
            onDone = {
                focusManager.clearFocus()
                target?.let(onTeleport)
            },
            modifier = Modifier.padding(bottom = 12.dp)
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                MonoLabel(text = "${levelName(level)} · $coverage")
                val lastChannel = lastShown(channel)
                PaperSwap(channel != null) { isActive ->
                    if (isActive && lastChannel != null) {
                        ChannelActivityLine(lastChannel, colors, Modifier.padding(top = 4.dp))
                    } else {
                        Row(
                            modifier = Modifier.padding(top = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PaperDot(color = palette.inkFaint.copy(alpha = 0.6f), size = 6.dp)
                            Text(
                                text = stringResource(R.string.globe_no_activity),
                                style = MaterialTheme.typography.bodySmall,
                                color = palette.inkMuted
                            )
                        }
                    }
                }
            }
            Spacer(Modifier.width(12.dp))
            PaperButton(
                text = stringResource(R.string.teleport),
                onClick = { target?.let(onTeleport) },
                enabled = target != null
            )
        }
        PaperReveal(busiestInside) { busiest ->
            Column {
                PaperDivider(modifier = Modifier.padding(top = 14.dp, bottom = 4.dp))
                ChannelRow(
                    channel = busiest,
                    colors = colors,
                    leadingIcon = PaperIcons.Flame,
                    onClick = { onPick(busiest.geohash) }
                )
            }
        }
    }
}

private const val TYPING_PAUSE_MS = 500L
private const val MAX_GEOHASH_LENGTH = 12
private const val GEOHASH_ALPHABET = "0123456789bcdefghjkmnpqrstuvwxyz"

/** The selected geohash in a well, so it reads as something to type into. */
@Composable
private fun GeohashField(
    value: String,
    onValueChange: (String) -> Unit,
    onDone: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val style = PaperType.monoValue.copy(
        fontWeight = FontWeight.SemiBold,
        fontSize = 20.sp,
        lineHeight = 26.sp,
        color = palette.ink,
        textDirection = TextDirection.Ltr
    )
    BasicTextField(
        value = value,
        onValueChange = { text ->
            onValueChange(text.lowercase().filter { it in GEOHASH_ALPHABET }.take(MAX_GEOHASH_LENGTH))
        },
        textStyle = style,
        cursorBrush = SolidColor(palette.action),
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.None,
            autoCorrectEnabled = false,
            keyboardType = KeyboardType.Ascii,
            imeAction = ImeAction.Go
        ),
        keyboardActions = KeyboardActions(onGo = { onDone() }),
        decorationBox = { field ->
            // "#" and the geohash are one word, which reads left to right in every language.
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .background(palette.sunken, PaperShapes.Well)
                        .padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val label = stringResource(R.string.geohash_placeholder)
                    // Spoken as the name of the field.
                    Text(
                        text = stringResource(R.string.hash_symbol),
                        style = style,
                        color = palette.inkFaint,
                        modifier = Modifier.clearAndSetSemantics { text = AnnotatedString(label) }
                    )
                    Box(Modifier.weight(1f)) {
                        if (value.isEmpty()) {
                            Text(
                                text = label,
                                style = style,
                                color = palette.inkFaint,
                                modifier = Modifier.clearAndSetSemantics {}
                            )
                        }
                        field()
                    }
                    Icon(
                        imageVector = PaperIcons.Pencil,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = palette.inkFaint
                    )
                }
            }
        },
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
    )
}

/**
 * The liveliest conversation nested inside [geohash], offered as a one-tap jump when the
 * selection itself is quieter. Chats rank above heartbeats.
 */
private fun busiestInside(snapshot: GeohashActivitySnapshot, geohash: String): GeohashChannelActivity? {
    if (geohash.isEmpty()) return null
    val selectedMessages = snapshot.channel(geohash)?.messages ?: 0
    return snapshot.channels
        .filter { it.geohash.length > geohash.length && it.geohash.startsWith(geohash) && it.messages > selectedMessages }
        .maxWithOrNull(compareBy<GeohashChannelActivity> { it.messages }.thenBy { it.people })
}

/** `41/h`, in the units of the user's language. */
@Composable
private fun messagesPerHour(count: Int): String =
    RtlBidiHelper.isolate(stringResource(R.string.globe_messages_per_hour, compactCount(count)))

/** Heat dot, people and messages/hour — the same encoding as the marker on the globe. */
@Composable
private fun ChannelActivityLine(
    channel: GeohashChannelActivity,
    colors: GlobeActivityColors,
    modifier: Modifier = Modifier
) {
    val description = stringResource(R.string.cd_channel_activity, channel.people, channel.messages)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) { contentDescription = description },
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperDot(color = markerColor(channel.messages, colors))
        Spacer(Modifier.width(10.dp))
        StatValue(PaperIcons.User, compactCount(channel.people))
        MessagesValue(channel.messages)
    }
}

/** How much is written in a channel, after its people. Nothing at all while nobody writes. */
@Composable
private fun MessagesValue(messages: Int) {
    PaperReveal(messages.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
        Box(Modifier.padding(start = 10.dp)) {
            StatValue(PaperIcons.MessageCircle, messagesPerHour(count))
        }
    }
}

@Composable
private fun ClusterList(
    geohashes: List<String>,
    snapshot: GeohashActivitySnapshot,
    colors: GlobeActivityColors,
    onPick: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val channels = remember(geohashes, snapshot) {
        geohashes.mapNotNull(snapshot::channel).sortedByDescending { it.people }
    }
    Column {
        Row(verticalAlignment = Alignment.CenterVertically) {
            StatValue(
                PaperIcons.Layers,
                compactCount(channels.size),
                tint = palette.ink
            )
            Spacer(Modifier.width(14.dp))
            StatValue(PaperIcons.User, compactCount(estimateDistinctPeople(channels)))
            Spacer(Modifier.weight(1f))
            PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_close),
                onClick = onDismiss,
                size = 36.dp,
                iconSize = 18.dp,
                elevated = false,
                container = palette.sunken
            )
        }
        Spacer(Modifier.height(8.dp))
        PaperRevealRows(channels.take(MAX_CLUSTER_ROWS), itemKey = { it.geohash }, dividerInset = 28.dp) { channel ->
            ChannelRow(channel, colors, onClick = { onPick(channel.geohash) })
        }
    }
}

private const val MAX_CLUSTER_ROWS = 4

@Composable
private fun ChannelRow(
    channel: GeohashChannelActivity,
    colors: GlobeActivityColors,
    leadingIcon: ImageVector? = null,
    onClick: () -> Unit
) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(PaperShapes.Well)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leadingIcon != null) {
            Icon(leadingIcon, contentDescription = null, tint = markerColor(channel.messages, colors), modifier = Modifier.size(16.dp))
        } else {
            PaperDot(color = markerColor(channel.messages, colors), size = 10.dp)
        }
        Text(
            text = RtlBidiHelper.isolateLtr("#${channel.geohash}"),
            style = PaperType.monoValue,
            fontWeight = FontWeight.Medium,
            fontSize = 15.sp,
            color = palette.ink,
            modifier = Modifier
                .weight(1f)
                .padding(horizontal = 10.dp),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        StatValue(PaperIcons.User, compactCount(channel.people))
        MessagesValue(channel.messages)
        Spacer(Modifier.width(10.dp))
        Icon(
            PaperIcons.ArrowRight,
            contentDescription = null,
            tint = palette.inkFaint,
            modifier = Modifier.size(16.dp)
        )
    }
}
