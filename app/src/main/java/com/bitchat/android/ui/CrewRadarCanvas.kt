package com.bitchat.android.ui

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewRelativeVector
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.cos
import kotlin.math.sin

/** A member as the radar shows them, seen from its center. */
@Immutable
internal class RadarMember(
    val pin: CrewMemberPin,
    val vector: CrewRelativeVector,
    val color: Color,
    val isUrgent: Boolean
) {
    /** How far out it is drawn, `1` being the outer ring. */
    fun fraction(scaleMeters: Double): Float =
        (vector.distanceMeters / scaleMeters).coerceAtMost(1.0).toFloat()

    fun target(scaleMeters: Double, urgentColor: Color) = RadarTarget(
        id = pin.fingerprint,
        bearing = vector.bearingDegrees.toFloat(),
        fraction = fraction(scaleMeters),
        color = if (isUrgent) urgentColor else color
    )
}

internal val CrewRadarMarkerRadius = 13.dp

/** The outer ring, leaving room around it for the compass letters. */
internal fun DrawScope.crewRadarRadius(): Float = size.minDimension / 2 - 22.dp.toPx()

/** What sits in the middle of the radar. */
@Immutable
internal sealed interface RadarCenterMark {
    /** Us; hollow while our position stays on this device. */
    class Self(val color: Color, val isShared: Boolean) : RadarCenterMark
    class Member(val pin: CrewMemberPin, val color: Color, val isUrgent: Boolean) : RadarCenterMark
    data object Middle : RadarCenterMark
}

/**
 * Centered on [centerMark]. North is up, or, while [heading] is known, the direction the phone
 * points to. Geographic, so it is not mirrored in right-to-left layouts.
 */
@Composable
internal fun CrewRadarCanvas(
    members: List<RadarMember>,
    scaleMeters: Double,
    centerMark: RadarCenterMark,
    heading: () -> Float?,
    modifier: Modifier
) {
    val palette = LocalPaperPalette.current
    val radarAccent = palette.instrument
    val urgentAccent = palette.accentRed
    val textMeasurer = rememberTextMeasurer()
    val cardinals = listOf(
        stringResource(R.string.crew_direction_n) to 0,
        stringResource(R.string.crew_direction_e) to 90,
        stringResource(R.string.crew_direction_s) to 180,
        stringResource(R.string.crew_direction_w) to 270
    )
    val ringLabels = (1..RADAR_RINGS).map { formatCrewDistance(scaleMeters * it / RADAR_RINGS) }
    // Where labels went last time, so that they stay put while the radar turns. Plain objects:
    // updating them while drawing must not redraw.
    val labelSlots = remember { HashMap<String, RadarLabelSlot>() }
    val ringLabelAngle = remember { floatArrayOf(Float.NaN) }
    val nameLabelStyle = MaterialTheme.typography.labelSmall
    Canvas(modifier = modifier) {
        val turn = heading() ?: 0f
        val center = Offset(size.width / 2, size.height / 2)
        val radius = crewRadarRadius()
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
        cardinals.forEachIndexed { index, (label, degrees) ->
            val text = textMeasurer.measure(
                label,
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = if (index == 0) radarAccent else palette.inkFaint
                )
            )
            val point = at(degrees.toFloat(), radius + 12.dp.toPx())
            drawText(
                text,
                topLeft = Offset(point.x - text.size.width / 2, point.y - text.size.height / 2)
            )
        }
        val disc = CrewRadarMarkerRadius.toPx()
        val gap = 3.dp.toPx()
        val bounds = Rect(Offset.Zero, size)

        // Everything with a place on the radar; the member at the center, if any, comes last.
        class Marker(
            val pin: CrewMemberPin,
            val color: Color,
            val isUrgent: Boolean,
            val point: Offset,
            val distance: Float
        ) {
            // Labels clear an urgent member's ring, not only its disc.
            val reach: Float get() = if (isUrgent) disc * 1.55f else disc + 2.dp.toPx()
        }
        val markers = members.map { member ->
            val distance = member.fraction(scaleMeters) * radius
            Marker(
                member.pin,
                member.color,
                member.isUrgent,
                at(member.vector.bearingDegrees.toFloat(), distance),
                distance
            )
        } + listOfNotNull(
            (centerMark as? RadarCenterMark.Member)?.let { Marker(it.pin, it.color, it.isUrgent, center, 0f) }
        )
        val obstacles = markers.map { RadarObstacle(it.point, it.reach) } + listOfNotNull(
            when (centerMark) {
                is RadarCenterMark.Self -> RadarObstacle(center, 14.dp.toPx())
                RadarCenterMark.Middle -> RadarObstacle(center, 9.dp.toPx())
                is RadarCenterMark.Member -> null
            }
        ) + cardinals.map { (_, degrees) ->
            // The compass letters turn with the radar.
            RadarObstacle(at(degrees.toFloat(), radius + 12.dp.toPx()), 8.dp.toPx())
        }

        // Urgent names first, then from the crowded middle outwards.
        val labelOrder = markers.indices.sortedWith(
            compareByDescending<Int> { markers[it].isUrgent }.thenBy { markers[it].distance }
        )
        val nameTexts = markers.map { marker ->
            textMeasurer.measure(
                marker.pin.nickname.take(12),
                nameLabelStyle.copy(
                    fontWeight = if (marker.isUrgent) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (marker.isUrgent) urgentAccent else palette.ink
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
            previous = labelOrder.map { labelSlots[markers[it].pin.fingerprint] }
        )
        labelSlots.clear()
        labelOrder.forEachIndexed { order, index ->
            labelSlots[markers[index].pin.fingerprint] = placements[order].first
        }

        val ringTexts = ringLabels.map {
            textMeasurer.measure(
                it,
                TextStyle(fontFamily = BitchatFontFamily, fontSize = 9.sp, color = palette.inkFaint)
            )
        }
        fun ringRects(angle: Float) = ringTexts.mapIndexed { index, text ->
            CrewRadarLayout.ringLabelRect(
                center,
                radius * (index + 1) / RADAR_RINGS,
                angle,
                Size(text.size.width.toFloat(), text.size.height.toFloat()),
                gap
            )
        }
        // Fixed to the screen, on the diagonal that is clearest of members.
        val ringAngle = CrewRadarLayout.ringLabelAngle(
            ::ringRects,
            obstacles,
            placements.map { it.second },
            bounds,
            ringLabelAngle[0].takeIf { !it.isNaN() }
        )
        ringLabelAngle[0] = ringAngle
        // Labels sit on a small patch of the card, so rings, pulses and other labels never
        // run through their letters.
        val labelPadX = 3.dp.toPx()
        val labelPadY = 1.dp.toPx()
        val labelCorner = CornerRadius(4.dp.toPx())
        val labelBacking = palette.card.copy(alpha = 0.92f)
        fun backLabel(rect: Rect) = drawRoundRect(
            color = labelBacking,
            topLeft = Offset(rect.left - labelPadX, rect.top - labelPadY),
            size = Size(rect.width + labelPadX * 2, rect.height + labelPadY * 2),
            cornerRadius = labelCorner
        )
        ringRects(ringAngle).forEachIndexed { index, rect ->
            backLabel(rect)
            drawText(ringTexts[index], topLeft = rect.topLeft)
        }

        when (centerMark) {
            is RadarCenterMark.Self -> {
                drawCircle(centerMark.color.copy(alpha = 0.22f), 14.dp.toPx(), center)
                if (centerMark.isShared) {
                    drawCircle(centerMark.color, 6.dp.toPx(), center)
                } else {
                    drawCircle(palette.card, 6.dp.toPx(), center)
                    drawCircle(centerMark.color, 6.dp.toPx(), center, style = Stroke(2.5.dp.toPx()))
                }
            }
            is RadarCenterMark.Member -> Unit
            RadarCenterMark.Middle -> {
                val arm = 7.dp.toPx()
                val tint = radarAccent.copy(alpha = 0.7f)
                drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
                drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
            }
        }
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { marker ->
            val fill = if (marker.isUrgent) urgentAccent else marker.color
            val initialColor = when {
                marker.isUrgent -> palette.onAccentRed
                palette.isDark -> palette.onInk
                else -> Color.White
            }
            if (marker.isUrgent) {
                drawCircle(urgentAccent.copy(alpha = 0.18f), disc * 2.1f, marker.point)
                drawCircle(urgentAccent.copy(alpha = 0.35f), disc * 1.55f, marker.point)
            }
            drawCircle(palette.card, disc + 2.dp.toPx(), marker.point)
            drawCircle(fill, disc, marker.point)
            val initial = textMeasurer.measure(
                avatarInitial(marker.pin.nickname),
                TextStyle(
                    fontFamily = BitchatFontFamily,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    color = initialColor
                )
            )
            drawText(
                initial,
                topLeft = Offset(
                    marker.point.x - initial.size.width / 2,
                    marker.point.y - initial.size.height / 2
                )
            )
        }
        // Names on top of every marker.
        labelOrder.forEachIndexed { order, index ->
            backLabel(placements[order].second)
            drawText(nameTexts[index], topLeft = placements[order].second.topLeft)
        }
    }
}

/**
 * The outer of the three rings, a little beyond the farthest member. The rings are evenly spaced,
 * so it is three times a round distance: then each of them has a round one.
 */
internal fun radarScaleMeters(farthestMeters: Double): Double =
    RADAR_RINGS * (RADAR_RING_STEPS_METERS.firstOrNull { it * RADAR_RINGS >= farthestMeters * 1.1 }
        ?: RADAR_RING_STEPS_METERS.last())

private const val RADAR_RINGS = 3

private val RADAR_RING_STEPS_METERS = listOf(
    20.0, 50.0, 100.0, 200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 20_000.0, 50_000.0,
    100_000.0, 200_000.0, 500_000.0, 1_000_000.0, 2_000_000.0, 5_000_000.0,
    // Reaches the other side of the earth.
    7_000_000.0
)
