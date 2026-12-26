package com.bitchat.android.ui.crew

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.bitchat.android.R
import com.bitchat.android.ui.people.avatarInitial
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
import kotlin.math.cos
import kotlin.math.sin

internal val CrewRadarMarkerRadius = 13.dp

/** The outer ring, leaving room around it for the compass letters. */
internal fun DrawScope.crewRadarRadius(): Float = size.minDimension / 2 - 22.dp.toPx()

/** The radar's face in one frame. [turn] is the bearing that points up. */
internal class RadarDial(val center: Offset, val radius: Float, private val turn: Float) {
    /** The point [distance] pixels out from the center toward [bearing]. */
    fun at(bearing: Float, distance: Float): Offset {
        val angle = Math.toRadians((bearing - turn).toDouble())
        return Offset(
            center.x + (sin(angle) * distance).toFloat(),
            center.y - (cos(angle) * distance).toFloat()
        )
    }

    /** Where [dot] is on the dial as it is turned now. */
    fun at(dot: RadarDot): Offset {
        val turned = Math.toRadians(turn.toDouble())
        return center + Offset(
            (dot.offset.x * cos(turned) + dot.offset.y * sin(turned)).toFloat(),
            (dot.offset.y * cos(turned) - dot.offset.x * sin(turned)).toFloat()
        ) * radius
    }
}

/** A member with a place on the canvas. */
internal class RadarMarker(
    val dot: RadarDot,
    val point: Offset,
    /** How far around [point] labels stay clear. */
    val reach: Float
) {
    val member = dot.member

    /** From the center, `1` being the outer ring. */
    val distance = dot.offset.getDistance()
}

/** The letter of a cardinal direction and its bearing. */
private typealias RadarCardinal = Pair<String, Int>

/**
 * Centered on [centerMark] or, without one, on one of [members]. The direction the phone points to
 * by [heading] is up. Geographic, so it is not mirrored in right-to-left layouts.
 */
@Composable
internal fun CrewRadarCanvas(
    motion: CrewRadarMotion,
    members: List<RadarMember>,
    scaleMeters: Double,
    centerMark: RadarMark?,
    heading: () -> Float,
    modifier: Modifier
) {
    val palette = LocalPaperPalette.current
    // Room for every text on the radar, which is drawn again each frame while something moves.
    val textMeasurer = rememberTextMeasurer(cacheSize = 32)
    val cardinals = listOf(
        stringResource(R.string.crew_direction_n) to 0,
        stringResource(R.string.crew_direction_e) to 90,
        stringResource(R.string.crew_direction_s) to 180,
        stringResource(R.string.crew_direction_w) to 270
    )
    val ringLabels = (1..RADAR_RINGS).map { formatCrewDistance(scaleMeters * it / RADAR_RINGS) }
    val nameLabelStyle = MaterialTheme.typography.labelSmall
    Canvas(modifier = modifier) {
        motion.show(members, scaleMeters, centerMark)
        val dial = RadarDial(
            center = Offset(size.width / 2, size.height / 2),
            radius = crewRadarRadius(),
            turn = heading()
        )
        drawDial(dial, palette)
        drawCardinals(dial, cardinals, textMeasurer, palette)

        val markers = placeMarkers(dial, motion)
        val obstacles = labelObstacles(dial, markers, centerMark, cardinals)
        val names = placeRadarNames(markers, obstacles, motion, nameLabelStyle, textMeasurer)
        drawRadarRingLabels(dial, ringLabels, obstacles, names, motion, textMeasurer, palette)

        motion.marks.forEach(motion.nowNanos) { mark, alpha -> drawCenterMark(mark, alpha, dial.center, palette) }
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { drawMarker(it, textMeasurer, palette) }
        // Names on top of every marker.
        names.forEach { drawRadarName(it, motion, palette) }
        motion.keepGoing()
    }
}

/** The face itself: its rings, and a tick every 15 degrees. */
private fun DrawScope.drawDial(dial: RadarDial, palette: PaperPalette) {
    val radarAccent = palette.instrument
    drawCircle(radarAccent.copy(alpha = if (palette.isDark) 0.08f else 0.05f), dial.radius, dial.center)
    for (ring in 1..RADAR_RINGS) {
        drawCircle(
            radarAccent.copy(alpha = if (ring == RADAR_RINGS) 0.30f else 0.16f),
            dial.radius * ring / RADAR_RINGS,
            dial.center,
            style = Stroke(1.dp.toPx())
        )
    }
    for (degrees in 0 until 360 step 15) {
        val isMajor = degrees % 90 == 0
        drawLine(
            radarAccent.copy(alpha = if (isMajor) 0.6f else 0.25f),
            dial.at(degrees.toFloat(), dial.radius - (if (isMajor) 9.dp else 4.dp).toPx()),
            dial.at(degrees.toFloat(), dial.radius),
            1.dp.toPx()
        )
    }
}

private fun DrawScope.drawCardinals(
    dial: RadarDial,
    cardinals: List<RadarCardinal>,
    textMeasurer: TextMeasurer,
    palette: PaperPalette
) {
    cardinals.forEachIndexed { index, (label, degrees) ->
        val text = textMeasurer.measure(
            label,
            TextStyle(
                fontFamily = BitchatFontFamily,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (index == 0) palette.instrument else palette.inkFaint
            )
        )
        val point = dial.at(degrees.toFloat(), dial.radius + 12.dp.toPx())
        drawText(
            text,
            topLeft = Offset(point.x - text.size.width / 2, point.y - text.size.height / 2)
        )
    }
}

/** Everything with a place on the radar; the member at the center, if any, comes last. */
private fun DrawScope.placeMarkers(dial: RadarDial, motion: CrewRadarMotion): List<RadarMarker> {
    val disc = CrewRadarMarkerRadius.toPx()
    return motion.dots().map { dot ->
        RadarMarker(
            dot,
            dial.at(dot),
            // Labels clear an urgent member's ring, not only its disc.
            reach = lerp(disc + 2.dp.toPx(), disc * 1.55f, dot.urgency)
        )
    }
}

/** What labels keep clear of. */
private fun DrawScope.labelObstacles(
    dial: RadarDial,
    markers: List<RadarMarker>,
    centerMark: RadarMark?,
    cardinals: List<RadarCardinal>
): List<RadarObstacle> = markers.map { RadarObstacle(it.point, it.reach) } + listOfNotNull(
    when (centerMark) {
        RadarMark.SELF, RadarMark.SELF_LOCAL -> RadarObstacle(dial.center, 14.dp.toPx())
        RadarMark.MIDDLE -> RadarObstacle(dial.center, 9.dp.toPx())
        null -> null
    }
) + cardinals.map { (_, degrees) ->
    // The compass letters turn with the radar.
    RadarObstacle(dial.at(degrees.toFloat(), dial.radius + 12.dp.toPx()), 8.dp.toPx())
}

private fun DrawScope.drawCenterMark(mark: RadarMark, alpha: Float, center: Offset, palette: PaperPalette) {
    when (mark) {
        RadarMark.SELF -> {
            drawCircle(palette.accentOrange.copy(alpha = 0.22f * alpha), 14.dp.toPx(), center)
            drawCircle(palette.accentOrange.copy(alpha = alpha), 6.dp.toPx(), center)
        }
        // Hollow while our position stays on this device.
        RadarMark.SELF_LOCAL -> {
            drawCircle(palette.accentOrange.copy(alpha = 0.22f * alpha), 14.dp.toPx(), center)
            drawCircle(palette.card.copy(alpha = alpha), 6.dp.toPx(), center)
            drawCircle(
                palette.accentOrange.copy(alpha = alpha), 6.dp.toPx(), center, style = Stroke(2.5.dp.toPx())
            )
        }
        RadarMark.MIDDLE -> {
            val arm = 7.dp.toPx()
            val tint = palette.instrument.copy(alpha = 0.7f * alpha)
            drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
            drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
        }
    }
}

private fun DrawScope.drawMarker(marker: RadarMarker, textMeasurer: TextMeasurer, palette: PaperPalette) {
    val disc = CrewRadarMarkerRadius.toPx()
    val urgentAccent = palette.accentRed
    val urgency = marker.dot.urgency
    val alpha = marker.dot.presence
    val initial = textMeasurer.measure(
        avatarInitial(marker.member.name),
        TextStyle(
            fontFamily = BitchatFontFamily,
            fontSize = 12.sp,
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
        drawCircle(palette.card.copy(alpha = alpha), disc + 2.dp.toPx(), marker.point)
        drawCircle(lerp(marker.member.color, urgentAccent, urgency).copy(alpha = alpha), disc, marker.point)
        drawText(
            initial,
            color = lerp(if (palette.isDark) palette.onInk else Color.White, palette.onAccentRed, urgency),
            topLeft = Offset(
                marker.point.x - initial.size.width / 2,
                marker.point.y - initial.size.height / 2
            ),
            alpha = alpha
        )
    }
}

/** How large a member's marker is when it starts to come in. */
private const val RADAR_MARKER_FROM_SCALE = 0.6f

/**
 * The outer of the three rings, a little beyond the farthest member. The rings are evenly spaced,
 * so it is three times a round distance: then each of them has a round one.
 */
internal fun radarScaleMeters(farthestMeters: Double): Double =
    RADAR_RINGS * (RADAR_RING_STEPS_METERS.firstOrNull { it * RADAR_RINGS >= farthestMeters * 1.1 }
        ?: RADAR_RING_STEPS_METERS.last())

internal const val RADAR_RINGS = 3

private val RADAR_RING_STEPS_METERS = listOf(
    20.0, 50.0, 100.0, 200.0, 500.0, 1_000.0, 2_000.0, 5_000.0, 10_000.0, 20_000.0, 50_000.0,
    100_000.0, 200_000.0, 500_000.0, 1_000_000.0, 2_000_000.0, 5_000_000.0,
    // Reaches the other side of the earth.
    7_000_000.0
)
