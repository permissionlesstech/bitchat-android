package com.bitchat.android.ui.geohash

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.nostr.geohash.GeohashActivityMonitor
import com.bitchat.android.nostr.geohash.GeohashActivitySnapshot
import com.bitchat.android.ui.globe.GlobeMath
import com.bitchat.android.ui.globe.compactCount
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/**
 * Places the floating controls over the map: the bar on top, the card at the bottom, and the zoom
 * buttons halfway down the side. Where the card would cover the buttons, as on a small phone,
 * they move up above it. Without room for them, as with the keyboard open, they fade out.
 */
@Composable
internal fun PickerChrome(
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

private val ChromeShape = PaperShapes.Card
internal val PickerControlSize = 44.dp

@Composable
internal fun BoxScope.PickerEdgeScrim(alignment: Alignment, color: Color, height: Dp) {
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
internal fun PickerChromeSurface(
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
internal fun PickerTopBar(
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
            size = PickerControlSize,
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
    PickerChromeSurface(
        shape = PaperShapes.Pill,
        modifier = Modifier.semantics(mergeDescendants = true) { contentDescription = description }
    ) {
        Row(
            modifier = Modifier
                .height(PickerControlSize)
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
                    GeohashStat(PaperIcons.MessageCircle, compactCount(shown.activeChats))
                    GeohashStat(PaperIcons.User, compactCount(shown.totalOnline))
                }
            }
        }
    }
}

@Composable
internal fun PickerZoomRail(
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
            size = PickerControlSize,
            iconSize = 20.dp
        )
        PickerChromeSurface(shape = PaperShapes.Pill) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                val canZoomIn = precision < GlobeMath.MAX_PRECISION
                IconButton(
                    onClick = onZoomIn,
                    enabled = canZoomIn,
                    modifier = Modifier.size(PickerControlSize)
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
                    modifier = Modifier.size(PickerControlSize)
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

/** Material's disabled content alpha. */
private const val DISABLED_ICON_ALPHA = 0.38f
