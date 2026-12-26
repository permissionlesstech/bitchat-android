package com.bitchat.android.ui.crew

import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.animateBounds
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LookaheadScope
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState

/**
 * The track that segments to choose from sit in, drawn as `PaperSegmented`: a lifted card slides to
 * the one at [selectedIndex], and fades where there is none. Not a pill, because its segments can
 * take two lines.
 *
 * [rowWidths] says how wide the segments of each row are, given the width each one would like, the
 * width of the track and the gap between them.
 */
@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
internal fun CrewSegmentTrack(
    selectedIndex: Int,
    rowWidths: (natural: List<Int>, width: Int, gap: Int) -> List<List<Int>>,
    modifier: Modifier = Modifier,
    trackColor: Color = LocalPaperPalette.current.segmentedTrack,
    segments: @Composable () -> Unit
) {
    val palette = LocalPaperPalette.current
    val held = remember { intArrayOf(0) }
    if (selectedIndex >= 0) held[0] = selectedIndex
    val thumbIndex = held[0]
    LookaheadScope {
        val thumb = @Composable {
            // Without a choice it leaves, so that it comes in at the next one instead of sliding there.
            PaperReveal(visible = selectedIndex >= 0, style = PaperRevealStyle.Overlay) {
                Box(
                    modifier = Modifier
                        .animateBounds(this@LookaheadScope, boundsTransform = { _, _ ->
                            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                        })
                        .fillMaxSize()
                        .paperSurface(palette, CrewSegmentShape, palette.segmentedThumb, PaperElevation.Raised)
                )
            }
        }
        Layout(
            modifier = modifier
                .fillMaxWidth()
                .background(trackColor, SegmentTrackShape)
                .then(
                    if (palette.useCardHairline) {
                        Modifier.border(1.dp, palette.hairline, SegmentTrackShape)
                    } else {
                        Modifier
                    }
                )
                .padding(4.dp),
            contents = listOf(thumb, segments)
        ) { (thumbs, measurables), constraints ->
            val gap = 4.dp.roundToPx()
            val width = constraints.maxWidth
            val remaining = measurables.iterator()
            val rows = rowWidths(measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }, width, gap).map { row ->
                val sized = row.map { remaining.next() to it }
                val height = sized.maxOf { (segment, segmentWidth) -> segment.minIntrinsicHeight(segmentWidth) }
                sized.map { (segment, segmentWidth) -> segment.measure(Constraints.fixed(segmentWidth, height)) }
            }
            val places = buildList {
                var y = 0
                rows.forEach { row ->
                    var x = 0
                    row.forEach {
                        add(IntOffset(x, y))
                        x += it.width + gap
                    }
                    y += row.first().height + gap
                }
            }
            val placeables = rows.flatten()
            val lifted = thumbs.map {
                it.measure(Constraints.fixed(placeables[thumbIndex].width, placeables[thumbIndex].height))
            }
            layout(width, rows.sumOf { it.first().height } + gap * (rows.size - 1)) {
                lifted.forEach { it.placeRelative(places[thumbIndex]) }
                placeables.forEachIndexed { index, segment -> segment.placeRelative(places[index]) }
            }
        }
    }
}

internal val CrewSegmentShape = RoundedCornerShape(24.dp)
private val SegmentTrackShape = RoundedCornerShape(28.dp)

@Composable
internal fun crewSegmentTint(isSelected: Boolean): Color {
    val palette = LocalPaperPalette.current
    return crewEasedColor(if (isSelected) palette.onSegmentedThumb else palette.inkMuted)
}

@Composable
internal fun crewEasedColor(target: Color): Color = animatePaperColorAsState(
    targetValue = target,
    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
    label = "crewColor"
).value

/** A label that takes the room of its bold self either way, so that nothing beside it moves. */
@Composable
internal fun CrewSteadyLabel(text: String, isBold: Boolean, color: Color, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        val style = MaterialTheme.typography.labelMedium.copy(textAlign = TextAlign.Center)
        Text(
            text = text,
            style = style.copy(fontWeight = FontWeight.SemiBold),
            color = Color.Transparent,
            modifier = Modifier.clearAndSetSemantics { }
        )
        Text(
            text = text,
            style = style.copy(fontWeight = if (isBold) FontWeight.SemiBold else FontWeight.Medium),
            color = color
        )
    }
}
