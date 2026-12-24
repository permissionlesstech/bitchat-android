package com.bitchat.android.ui.crew

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.animatePaperColorAsState

/**
 * The track that segments to choose from sit in, drawn as `PaperSegmented`. Not a pill, because
 * its segments can take two lines.
 */
@Composable
internal fun Modifier.crewSegmentTrack(color: Color = LocalPaperPalette.current.segmentedTrack): Modifier {
    val palette = LocalPaperPalette.current
    return this
        .background(color, SegmentTrackShape)
        .then(
            if (palette.useCardHairline) Modifier.border(1.dp, palette.hairline, SegmentTrackShape) else Modifier
        )
        .padding(4.dp)
}

private val SegmentShape = RoundedCornerShape(24.dp)
private val SegmentTrackShape = RoundedCornerShape(28.dp)

/** One choice in the track; the selected one is lifted as a card. */
@Composable
internal fun Modifier.crewSegment(isSelected: Boolean): Modifier {
    val palette = LocalPaperPalette.current
    return if (isSelected) {
        paperSurface(palette, SegmentShape, palette.segmentedThumb, PaperElevation.Raised)
    } else {
        clip(SegmentShape)
    }
}

@Composable
internal fun crewSegmentTint(isSelected: Boolean): Color {
    val palette = LocalPaperPalette.current
    val tint by animatePaperColorAsState(
        targetValue = if (isSelected) palette.onSegmentedThumb else palette.inkMuted,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "crewSegment"
    )
    return tint
}
