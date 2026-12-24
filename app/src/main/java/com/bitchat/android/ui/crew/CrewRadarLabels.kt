package com.bitchat.android.ui.crew

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.PaperPalette

/**
 * Where labels went last time, so that they stay put while the radar turns. A plain object:
 * updating it while drawing must not redraw.
 */
internal class RadarLabelMemory {
    /** By member fingerprint. */
    val slots = HashMap<String, RadarLabelSlot>()

    /** `NaN` until the ring distances have been placed once. */
    var ringAngle = Float.NaN
}

/** A member's name, measured, and where it goes. */
internal class PlacedRadarName(val text: TextLayoutResult, val rect: Rect)

private val RadarLabelGap = 3.dp

/** Finds a place for the name of each of [markers], in the order in which they are to be drawn. */
internal fun DrawScope.placeRadarNames(
    markers: List<RadarMarker>,
    obstacles: List<RadarObstacle>,
    memory: RadarLabelMemory,
    style: TextStyle,
    textMeasurer: TextMeasurer,
    palette: PaperPalette
): List<PlacedRadarName> {
    // Urgent names first, then from the crowded middle outwards.
    val labelOrder = markers.indices.sortedWith(
        compareByDescending<Int> { markers[it].isUrgent }.thenBy { markers[it].distance }
    )
    val nameTexts = markers.map { marker ->
        textMeasurer.measure(
            marker.pin.nickname.take(12),
            style.copy(
                fontWeight = if (marker.isUrgent) FontWeight.SemiBold else FontWeight.Medium,
                color = if (marker.isUrgent) palette.accentRed else palette.ink
            ),
            maxLines = 1
        )
    }
    val placements = CrewRadarLayout.placeLabels(
        labels = labelOrder.map { index ->
            val text = nameTexts[index]
            RadarLabel(
                markers[index].point,
                markers[index].reach,
                Size(text.size.width.toFloat(), text.size.height.toFloat())
            )
        },
        obstacles = obstacles,
        bounds = Rect(Offset.Zero, size),
        gap = RadarLabelGap.toPx(),
        previous = labelOrder.map { memory.slots[markers[it].pin.fingerprint] }
    )
    memory.slots.clear()
    return labelOrder.mapIndexed { order, index ->
        val (slot, rect) = placements[order]
        memory.slots[markers[index].pin.fingerprint] = slot
        PlacedRadarName(nameTexts[index], rect)
    }
}

/** The distance of each ring, fixed to the screen on the diagonal that is clearest of members. */
internal fun DrawScope.drawRadarRingLabels(
    dial: RadarDial,
    ringLabels: List<String>,
    obstacles: List<RadarObstacle>,
    names: List<PlacedRadarName>,
    memory: RadarLabelMemory,
    textMeasurer: TextMeasurer,
    palette: PaperPalette
) {
    val gap = RadarLabelGap.toPx()
    val ringTexts = ringLabels.map {
        textMeasurer.measure(
            it,
            TextStyle(fontFamily = BitchatFontFamily, fontSize = 9.sp, color = palette.inkFaint)
        )
    }
    fun ringRects(angle: Float) = ringTexts.mapIndexed { index, text ->
        CrewRadarLayout.ringLabelRect(
            dial.center,
            dial.radius * (index + 1) / RADAR_RINGS,
            angle,
            Size(text.size.width.toFloat(), text.size.height.toFloat()),
            gap
        )
    }
    val ringAngle = CrewRadarLayout.ringLabelAngle(
        ::ringRects,
        obstacles,
        names.map { it.rect },
        Rect(Offset.Zero, size),
        memory.ringAngle.takeIf { !it.isNaN() }
    )
    memory.ringAngle = ringAngle
    ringRects(ringAngle).forEachIndexed { index, rect -> drawRadarLabel(ringTexts[index], rect, palette) }
}

/**
 * Labels sit on a small patch of the card, so rings, pulses and other labels never run through
 * their letters.
 */
internal fun DrawScope.drawRadarLabel(text: TextLayoutResult, rect: Rect, palette: PaperPalette) {
    val padX = 3.dp.toPx()
    val padY = 1.dp.toPx()
    drawRoundRect(
        color = palette.card.copy(alpha = 0.92f),
        topLeft = Offset(rect.left - padX, rect.top - padY),
        size = Size(rect.width + padX * 2, rect.height + padY * 2),
        cornerRadius = CornerRadius(4.dp.toPx())
    )
    drawText(text, topLeft = rect.topLeft)
}
