package com.bitchat.android.ui.crew

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.bitchat.android.model.avatarInitial
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.cos
import kotlin.math.sin

/** The radar's measures and the colors around it. The defaults are the phone's. */
@Immutable
data class CrewRadarStyle(
    /** What the radar stands on; its labels sit on a small patch of it. */
    val background: Color,
    val nameStyle: TextStyle,
    val markerRadius: Dp = 13.dp,
    /** Around the outer ring, for the compass letters. */
    val margin: Dp = 22.dp,
    /** From the outer ring to the middle of a compass letter. */
    val letterDistance: Dp = 12.dp,
    val letterSize: TextUnit = 11.sp,
    val ringTextSize: TextUnit = 9.sp,
    val initialSize: TextUnit = 12.sp,
    /** Names are cut to this many characters. */
    val nameLength: Int = 12,
    /** On a round display, whose edge would cut labels in the corners. */
    val isRound: Boolean = false
)

internal fun DrawScope.crewRadarRadius(style: CrewRadarStyle): Float =
    size.minDimension / 2 - style.margin.toPx()

/**
 * The radar itself, drawn above its [RadarSweep]: rings, compass letters and everyone's marker.
 *
 * Centered on [centerMark] or, without one, on one of [members]. The direction the device points to
 * by [heading] is up. [cardinals] are the letters for north, east, south and west, [ringLabels] what
 * is written beside the rings, see [radarRingMeters]. Geographic, so it is not mirrored in right-to-left layouts.
 */
@Composable
fun RadarCanvas(
    motion: CrewRadarMotion,
    members: List<RadarMember>,
    scaleMeters: Double,
    centerMark: RadarMark?,
    cardinals: List<String>,
    ringLabels: List<String>,
    heading: () -> Float,
    style: CrewRadarStyle,
    modifier: Modifier = Modifier,
    /** Where something else stands over the radar, for names to keep clear of. */
    taken: () -> Rect? = { null }
) {
    val palette = LocalPaperPalette.current
    val radarAccent = palette.instrument
    val urgentAccent = palette.accentRed
    // Room for every text on the radar, which is drawn again each frame while something moves.
    val textMeasurer = rememberTextMeasurer(cacheSize = 32)
    Spacer(modifier.drawBehind {
        motion.show(members, scaleMeters, centerMark)
        val turn = heading()
        val center = Offset(size.width / 2, size.height / 2)
        val radius = crewRadarRadius(style)
        fun at(bearing: Float, distance: Float): Offset {
            val angle = Math.toRadians((bearing - turn).toDouble())
            return Offset(
                center.x + (sin(angle) * distance).toFloat(),
                center.y - (cos(angle) * distance).toFloat()
            )
        }

        drawCircle(radarAccent.copy(alpha = if (palette.isDark) 0.08f else 0.05f), radius, center)
        for (ring in 1..RADAR_RINGS) {
            drawCircle(
                radarAccent.copy(alpha = if (ring == RADAR_RINGS) 0.30f else 0.16f),
                radius * ring / RADAR_RINGS,
                center,
                style = Stroke(1.dp.toPx())
            )
        }
        for (degrees in 0 until 360 step 15) {
            val isMajor = degrees % 90 == 0
            drawLine(
                radarAccent.copy(alpha = if (isMajor) 0.6f else 0.25f),
                at(degrees.toFloat(), radius - (if (isMajor) 9.dp else 4.dp).toPx()),
                at(degrees.toFloat(), radius),
                1.dp.toPx()
            )
        }
        cardinals.forEachIndexed { index, label ->
            val text = textMeasurer.measure(
                label,
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = style.letterSize,
                    fontWeight = FontWeight.SemiBold,
                    color = if (index == 0) radarAccent else palette.inkFaint
                )
            )
            val point = at(index * 90f, radius + style.letterDistance.toPx())
            drawText(
                text,
                topLeft = Offset(point.x - text.size.width / 2, point.y - text.size.height / 2)
            )
        }
        val disc = style.markerRadius.toPx()
        val gap = 3.dp.toPx()
        val bounds = Rect(Offset.Zero, size)

        // Everything with a place on the radar; the member at the center, if any, comes last.
        val turned = Math.toRadians(turn.toDouble())
        class Marker(val dot: RadarDot) {
            val member = dot.member
            val distance = dot.offset.getDistance()
            val point = center + Offset(
                (dot.offset.x * cos(turned) + dot.offset.y * sin(turned)).toFloat(),
                (dot.offset.y * cos(turned) - dot.offset.x * sin(turned)).toFloat()
            ) * radius
            // Labels clear an urgent member's ring, not only its disc.
            val reach = lerp(disc + 2.dp.toPx(), disc * 1.55f, dot.urgency)
        }
        val markers = motion.dots().map { Marker(it) }
        val obstacles = markers.map { RadarObstacle(it.point, it.reach) } + listOfNotNull(
            when (centerMark) {
                RadarMark.SELF, RadarMark.SELF_LOCAL -> RadarObstacle(center, 14.dp.toPx())
                RadarMark.MIDDLE -> RadarObstacle(center, 9.dp.toPx())
                null -> null
            }
        ) + cardinals.indices.map { index ->
            // The compass letters turn with the radar.
            RadarObstacle(at(index * 90f, radius + style.letterDistance.toPx()), 8.dp.toPx())
        }

        // Urgent names first, then from the crowded middle outwards.
        val labelOrder = markers.indices.sortedWith(
            compareByDescending<Int> { markers[it].member.isUrgent }.thenBy { markers[it].distance }
        )
        val nameTexts = markers.map { marker ->
            textMeasurer.measure(
                marker.member.name.take(style.nameLength),
                style.nameStyle.copy(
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
            bounds = bounds,
            gap = gap,
            previous = labelOrder.map { motion.labelSlot(markers[it].member.id) },
            taken = listOfNotNull(taken()),
            isRound = style.isRound
        )

        fun ringTexts(labels: List<String>) = labels.map {
            textMeasurer.measure(
                it,
                TextStyle(fontFamily = BitchatFontFamily, fontSize = style.ringTextSize, color = palette.inkFaint)
            )
        }
        fun ringRects(texts: List<TextLayoutResult>, angle: Float) = texts.mapIndexed { index, text ->
            val rect = CrewRadarLayout.ringLabelRect(
                center,
                radius * (index + 1) / RADAR_RINGS,
                angle,
                Size(text.size.width.toFloat(), text.size.height.toFloat()),
                gap
            )
            if (style.isRound) CrewRadarLayout.intoCircle(rect, center, size.minDimension / 2 - gap) else rect
        }
        // Fixed to the screen, on the diagonal that is clearest of members.
        val currentRingTexts = ringTexts(ringLabels)
        val ringAngle = CrewRadarLayout.ringLabelAngle(
            { ringRects(currentRingTexts, it) },
            obstacles,
            placements.map { it.second } + listOfNotNull(taken()),
            bounds,
            motion.ringAngle
        )
        motion.showRingLabels(RadarRingLabels(ringAngle, ringLabels))
        // Labels sit on a small patch of the card, so rings, pulses and other labels never
        // run through their letters.
        val labelPadX = 3.dp.toPx()
        val labelPadY = 1.dp.toPx()
        val labelCorner = CornerRadius(4.dp.toPx())
        fun backLabel(rect: Rect, alpha: Float) = drawRoundRect(
            color = style.background.copy(alpha = 0.92f * alpha),
            topLeft = Offset(rect.left - labelPadX, rect.top - labelPadY),
            size = Size(rect.width + labelPadX * 2, rect.height + labelPadY * 2),
            cornerRadius = labelCorner
        )
        motion.ringLabels.forEach(motion.nowNanos) { labels, alpha ->
            val texts = ringTexts(labels.texts)
            ringRects(texts, labels.angle).forEachIndexed { index, rect ->
                backLabel(rect, alpha)
                drawText(texts[index], topLeft = rect.topLeft, alpha = alpha)
            }
        }

        motion.marks.forEach(motion.nowNanos) { mark, alpha ->
            when (mark) {
                RadarMark.SELF -> {
                    drawCircle(palette.accentOrange.copy(alpha = 0.22f * alpha), 14.dp.toPx(), center)
                    drawCircle(palette.accentOrange.copy(alpha = alpha), 6.dp.toPx(), center)
                }
                // Hollow while our position stays on this device.
                RadarMark.SELF_LOCAL -> {
                    drawCircle(palette.accentOrange.copy(alpha = 0.22f * alpha), 14.dp.toPx(), center)
                    drawCircle(style.background.copy(alpha = alpha), 6.dp.toPx(), center)
                    drawCircle(
                        palette.accentOrange.copy(alpha = alpha), 6.dp.toPx(), center, style = Stroke(2.5.dp.toPx())
                    )
                }
                RadarMark.MIDDLE -> {
                    val arm = 7.dp.toPx()
                    val tint = radarAccent.copy(alpha = 0.7f * alpha)
                    drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
                    drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
                }
            }
        }
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { marker ->
            val urgency = marker.dot.urgency
            val alpha = marker.dot.presence
            val initial = textMeasurer.measure(
                avatarInitial(marker.member.name),
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = style.initialSize,
                    fontWeight = FontWeight.Bold
                )
            )
            scale(lerp(RADAR_MARKER_FROM_SCALE, 1f, alpha), marker.point) {
                if (urgency > 0f) {
                    drawCircle(
                        urgentAccent.copy(alpha = 0.18f * urgency * alpha), disc * (1f + 1.1f * urgency), marker.point
                    )
                    drawCircle(
                        urgentAccent.copy(alpha = 0.35f * urgency * alpha), disc * (1f + 0.55f * urgency), marker.point
                    )
                }
                drawCircle(style.background.copy(alpha = alpha), disc + 2.dp.toPx(), marker.point)
                val color = lerp(marker.member.color, urgentAccent, urgency)
                if (marker.member.isPast) {
                    // Hollow: they were here, and may have moved on.
                    val line = 2.dp.toPx()
                    drawCircle(color.copy(alpha = alpha), disc - line / 2, marker.point, style = Stroke(line))
                } else {
                    drawCircle(color.copy(alpha = alpha), disc, marker.point)
                }
                drawText(
                    initial,
                    color = when {
                        marker.member.isPast -> color
                        else -> lerp(if (palette.isDark) palette.onInk else Color.White, palette.onAccentRed, urgency)
                    },
                    topLeft = Offset(
                        marker.point.x - initial.size.width / 2,
                        marker.point.y - initial.size.height / 2
                    ),
                    alpha = alpha
                )
            }
        }
        // Names on top of every marker.
        labelOrder.forEachIndexed { order, index ->
            val marker = markers[index]
            val (slot, place) = placements[order]
            val topLeft = marker.point + motion.labelAt(marker.member.id, slot, place.topLeft - marker.point)
            backLabel(Rect(topLeft, place.size), marker.dot.presence)
            drawText(
                nameTexts[index],
                color = lerp(palette.ink, urgentAccent, marker.dot.urgency),
                topLeft = topLeft,
                alpha = marker.dot.presence
            )
        }
        motion.keepGoing()
    })
}

/** How large a member's marker is when it starts to come in. */
private const val RADAR_MARKER_FROM_SCALE = 0.6f

/**
 * The outer of the three rings, a little beyond the farthest member. The rings are evenly spaced,
 * so it is three times a round distance: then each of them has a round one.
 */
fun radarScaleMeters(farthestMeters: Double): Double =
    RADAR_RINGS * (RADAR_RING_STEPS_METERS.firstOrNull { it * RADAR_RINGS >= farthestMeters * 1.1 }
        ?: RADAR_RING_STEPS_METERS.last())

/** What each ring stands for, from the inside out, on a radar that reaches [scaleMeters]. */
fun radarRingMeters(scaleMeters: Double): List<Double> =
    (1..RADAR_RINGS).map { scaleMeters * it / RADAR_RINGS }

private const val RADAR_RINGS = 3

private val RADAR_RING_STEPS_METERS = listOf(
    20.0, 50.0, 100.0, 200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 20_000.0, 50_000.0,
    100_000.0, 200_000.0, 500_000.0, 1_000_000.0, 2_000_000.0, 5_000_000.0,
    // Reaches the other side of the earth.
    7_000_000.0
)
