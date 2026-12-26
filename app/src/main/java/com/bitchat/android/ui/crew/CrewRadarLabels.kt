package com.bitchat.android.ui.crew

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.PaperPalette

/** The name of the member at [marker], measured, and where it belongs: at [rect], on side [slot]. */
internal class PlacedRadarName(
    val marker: RadarMarker,
    val text: TextLayoutResult,
    val slot: RadarLabelSlot,
    val rect: Rect
)

private val RadarLabelGap = 3.dp

/** Finds a place for the name of each of [markers], in the order in which they are to be drawn. */
internal fun DrawScope.placeRadarNames(
    markers: List<RadarMarker>,
    obstacles: List<RadarObstacle>,
    motion: CrewRadarMotion,
    style: TextStyle,
    textMeasurer: TextMeasurer
): List<PlacedRadarName> {
    // Urgent names first, then from the crowded middle outwards.
    val labelOrder = markers.indices.sortedWith(
        compareByDescending<Int> { markers[it].member.isUrgent }.thenBy { markers[it].distance }
    )
    val nameTexts = markers.map { marker ->
        textMeasurer.measure(
            marker.member.name.take(12),
            style.copy(
                fontWeight = if (marker.member.isUrgent) FontWeight.SemiBold else FontWeight.Medium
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
        previous = labelOrder.map { motion.labelSlot(markers[it].member.id) }
    )
    return labelOrder.mapIndexed { order, index ->
        val (slot, rect) = placements[order]
        PlacedRadarName(markers[index], nameTexts[index], slot, rect)
    }
}

/** The distance of each ring, fixed to the screen on the diagonal that is clearest of members. */
internal fun DrawScope.drawRadarRingLabels(
    dial: RadarDial,
    ringLabels: List<String>,
    obstacles: List<RadarObstacle>,
    names: List<PlacedRadarName>,
    motion: CrewRadarMotion,
    textMeasurer: TextMeasurer,
    palette: PaperPalette
) {
    val gap = RadarLabelGap.toPx()
    fun ringTexts(labels: List<String>) = labels.map {
        textMeasurer.measure(
            it,
            TextStyle(fontFamily = BitchatFontFamily, fontSize = 9.sp, color = palette.inkFaint)
        )
    }
    fun ringRects(texts: List<TextLayoutResult>, angle: Float) = texts.mapIndexed { index, text ->
        CrewRadarLayout.ringLabelRect(
            dial.center,
            dial.radius * (index + 1) / RADAR_RINGS,
            angle,
            Size(text.size.width.toFloat(), text.size.height.toFloat()),
            gap
        )
    }
    val currentRingTexts = ringTexts(ringLabels)
    val ringAngle = CrewRadarLayout.ringLabelAngle(
        { ringRects(currentRingTexts, it) },
        obstacles,
        names.map { it.rect },
        Rect(Offset.Zero, size),
        motion.ringAngle
    )
    motion.showRingLabels(RadarRingLabels(ringAngle, ringLabels))
    motion.ringLabels.forEach(motion.nowNanos) { labels, alpha ->
        val texts = ringTexts(labels.texts)
        ringRects(texts, labels.angle).forEachIndexed { index, rect ->
            backRadarLabel(rect, alpha, palette)
            drawText(texts[index], topLeft = rect.topLeft, alpha = alpha)
        }
    }
}

/** Draws [name] where [motion] has it on its way to its place. */
internal fun DrawScope.drawRadarName(name: PlacedRadarName, motion: CrewRadarMotion, palette: PaperPalette) {
    val marker = name.marker
    val topLeft = marker.point + motion.labelAt(marker.member.id, name.slot, name.rect.topLeft - marker.point)
    backRadarLabel(Rect(topLeft, name.rect.size), marker.dot.presence, palette)
    drawText(
        name.text,
        color = lerp(palette.ink, palette.accentRed, marker.dot.urgency),
        topLeft = topLeft,
        alpha = marker.dot.presence
    )
}

/**
 * Labels sit on a small patch of the card, so rings, pulses and other labels never run through
 * their letters.
 */
private fun DrawScope.backRadarLabel(rect: Rect, alpha: Float, palette: PaperPalette) {
    val padX = 3.dp.toPx()
    val padY = 1.dp.toPx()
    drawRoundRect(
        color = palette.card.copy(alpha = 0.92f * alpha),
        topLeft = Offset(rect.left - padX, rect.top - padY),
        size = Size(rect.width + padX * 2, rect.height + padY * 2),
        cornerRadius = CornerRadius(4.dp.toPx())
    )
}
