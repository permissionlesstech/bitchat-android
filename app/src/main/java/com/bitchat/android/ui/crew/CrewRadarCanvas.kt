package com.bitchat.android.ui.crew

import androidx.compose.foundation.Canvas
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRelativeVector
import com.bitchat.android.ui.people.avatarInitial
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperPalette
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
}

/** A member with a place on the canvas, [distance] pixels from the center. */
internal class RadarMarker(
    val pin: CrewMemberPin,
    val color: Color,
    val isUrgent: Boolean,
    val point: Offset,
    val distance: Float,
    /** How far around [point] labels stay clear. */
    val reach: Float
)

/** The letter of a cardinal direction and its bearing. */
private typealias RadarCardinal = Pair<String, Int>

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
    val textMeasurer = rememberTextMeasurer()
    val cardinals = listOf(
        stringResource(R.string.crew_direction_n) to 0,
        stringResource(R.string.crew_direction_e) to 90,
        stringResource(R.string.crew_direction_s) to 180,
        stringResource(R.string.crew_direction_w) to 270
    )
    val ringLabels = (1..RADAR_RINGS).map { formatCrewDistance(scaleMeters * it / RADAR_RINGS) }
    val labelMemory = remember { RadarLabelMemory() }
    val nameLabelStyle = MaterialTheme.typography.labelSmall
    Canvas(modifier = modifier) {
        val dial = RadarDial(
            center = Offset(size.width / 2, size.height / 2),
            radius = crewRadarRadius(),
            turn = heading() ?: 0f
        )
        drawDial(dial, palette)
        drawCardinals(dial, cardinals, textMeasurer, palette)

        val markers = placeMarkers(dial, members, centerMark, scaleMeters)
        val obstacles = labelObstacles(dial, markers, centerMark, cardinals)
        val names = placeRadarNames(markers, obstacles, labelMemory, nameLabelStyle, textMeasurer, palette)
        drawRadarRingLabels(dial, ringLabels, obstacles, names, labelMemory, textMeasurer, palette)

        drawCenterMark(centerMark, dial.center, palette)
        // The member at the center last, on top, so that it stays readable when someone is close.
        markers.forEach { drawMarker(it, textMeasurer, palette) }
        // Names on top of every marker.
        names.forEach { drawRadarLabel(it.text, it.rect, palette) }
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
private fun DrawScope.placeMarkers(
    dial: RadarDial,
    members: List<RadarMember>,
    centerMark: RadarCenterMark,
    scaleMeters: Double
): List<RadarMarker> {
    val disc = CrewRadarMarkerRadius.toPx()
    // Labels clear an urgent member's ring, not only its disc.
    fun reach(isUrgent: Boolean) = if (isUrgent) disc * 1.55f else disc + 2.dp.toPx()
    return members.map { member ->
        val distance = member.fraction(scaleMeters) * dial.radius
        RadarMarker(
            member.pin,
            member.color,
            member.isUrgent,
            dial.at(member.vector.bearingDegrees.toFloat(), distance),
            distance,
            reach(member.isUrgent)
        )
    } + listOfNotNull(
        (centerMark as? RadarCenterMark.Member)?.let {
            RadarMarker(it.pin, it.color, it.isUrgent, dial.center, 0f, reach(it.isUrgent))
        }
    )
}

/** What labels keep clear of. */
private fun DrawScope.labelObstacles(
    dial: RadarDial,
    markers: List<RadarMarker>,
    centerMark: RadarCenterMark,
    cardinals: List<RadarCardinal>
): List<RadarObstacle> = markers.map { RadarObstacle(it.point, it.reach) } + listOfNotNull(
    when (centerMark) {
        is RadarCenterMark.Self -> RadarObstacle(dial.center, 14.dp.toPx())
        RadarCenterMark.Middle -> RadarObstacle(dial.center, 9.dp.toPx())
        is RadarCenterMark.Member -> null
    }
) + cardinals.map { (_, degrees) ->
    // The compass letters turn with the radar.
    RadarObstacle(dial.at(degrees.toFloat(), dial.radius + 12.dp.toPx()), 8.dp.toPx())
}

private fun DrawScope.drawCenterMark(centerMark: RadarCenterMark, center: Offset, palette: PaperPalette) {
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
            val tint = palette.instrument.copy(alpha = 0.7f)
            drawLine(tint, Offset(center.x - arm, center.y), Offset(center.x + arm, center.y), 1.5.dp.toPx())
            drawLine(tint, Offset(center.x, center.y - arm), Offset(center.x, center.y + arm), 1.5.dp.toPx())
        }
    }
}

private fun DrawScope.drawMarker(marker: RadarMarker, textMeasurer: TextMeasurer, palette: PaperPalette) {
    val disc = CrewRadarMarkerRadius.toPx()
    val urgentAccent = palette.accentRed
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
