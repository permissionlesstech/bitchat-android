package com.bitchat.android.ui.crew

import androidx.compose.animation.core.withInfiniteAnimationFrameMillis
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest

/** Someone the beam can pass: at [bearing] degrees, [fraction] of the way to the outer ring. */
@Immutable
data class RadarTarget(val id: String, val bearing: Float, val fraction: Float, val color: Color)

/** Where the radar's beam is, and how the ping it sets off grows and fades. */
object CrewRadarSweep {
    const val TURN_MS = 8_000L
    /** Where the beam starts, and where it rests while animations are off. */
    const val START_DEGREES = 40f
    const val PING_MS = 2_000L

    private const val SECOND_RING_DELAY_MS = 300L

    /** One ring of a ping: how far it has spread and how visible it still is, both `0..1`. */
    data class Ring(val spread: Float, val alpha: Float)

    /** The beam on screen, in degrees clockwise from up. */
    fun beamAt(elapsedMs: Long): Float =
        CrewHeading.normalize(START_DEGREES + (elapsedMs % TURN_MS) * 360f / TURN_MS)

    /** The rings to draw [sinceMs] after the beam passed: two, the second a little fainter. */
    fun rings(sinceMs: Long): List<Ring> = listOfNotNull(
        ring(sinceMs, durationMs = PING_MS - SECOND_RING_DELAY_MS, peakAlpha = 0.95f),
        ring(sinceMs - SECOND_RING_DELAY_MS, PING_MS - SECOND_RING_DELAY_MS, peakAlpha = 0.6f)
    )

    private fun ring(sinceMs: Long, durationMs: Long, peakAlpha: Float): Ring? {
        if (sinceMs !in 0 until durationMs) return null
        val left = 1f - sinceMs.toFloat() / durationMs
        return Ring(spread = 1f - left * left * left, alpha = left * peakAlpha)
    }
}

/**
 * Remembers when the beam last passed each member. Kept rather than derived from the angle
 * between them, so that a ping runs its course while the compass turns the radar under the beam.
 */
class CrewRadarPings {
    private val beamAhead = HashMap<String, Float>()
    private val passedAtMs = HashMap<String, Long>()

    /** Moves the beam to [beam] with members at [angles] on screen, by id. */
    fun advance(beam: Float, angles: Map<String, Float>, nowMs: Long) {
        beamAhead.keys.retainAll(angles.keys)
        passedAtMs.keys.retainAll(angles.keys)
        angles.forEach { (id, angle) ->
            val ahead = CrewHeading.shortestTurn(angle, beam)
            val before = beamAhead.put(id, ahead) ?: return@forEach
            // From just behind a member to just past; the jump opposite the beam is no pass.
            val hasPassed = before < 0f && ahead >= 0f && ahead - before < 180f
            // Compass jitter can take the beam back and forth over the same member.
            if (hasPassed && sincePassed(id, nowMs)?.let { it < CrewRadarSweep.PING_MS } != true) {
                passedAtMs[id] = nowMs
            }
        }
    }

    fun sincePassed(id: String, nowMs: Long): Long? = passedAtMs[id]?.let { nowMs - it }
}

/**
 * The slowly turning beam and the pings it sets off, drawn beneath the radar itself. Purely
 * decorative. Runs only while composed and in the foreground; with animations turned off in the
 * system settings the beam rests and nothing pings.
 *
 * The beam is drawn once and turned by its layer, so that a frame only draws the pings.
 */
@Composable
fun RadarSweep(
    /** Read every frame, as members glide from place to place. */
    targets: () -> List<RadarTarget>,
    color: Color,
    heading: () -> Float,
    style: CrewRadarStyle,
    modifier: Modifier = Modifier
) {
    val currentTargets by rememberUpdatedState(targets)
    val currentHeading by rememberUpdatedState(heading)
    val pings = remember { CrewRadarPings() }
    val elapsedMs = remember { mutableLongStateOf(0L) }

    LaunchedEffect(Unit) {
        val motion = currentCoroutineContext()[MotionDurationScale]
        // The first read starts observing the system setting, which writes state: that throws
        // inside snapshotFlow, whose snapshot is read-only, on any scale other than 1.
        motion?.scaleFactor
        snapshotFlow { motion?.scaleFactor != 0f }.collectLatest { isAnimated ->
            if (!isAnimated) return@collectLatest
            val resumedAtMs = elapsedMs.longValue
            var startMs: Long? = null
            while (true) {
                withInfiniteAnimationFrameMillis { frameMs ->
                    val start = startMs ?: frameMs.also { startMs = it }
                    val nowMs = resumedAtMs + frameMs - start
                    val turn = currentHeading()
                    pings.advance(
                        beam = CrewRadarSweep.beamAt(nowMs),
                        angles = currentTargets().associate {
                            it.id to CrewHeading.onScreen(it.bearing.toDouble(), turn)
                        },
                        nowMs = nowMs
                    )
                    elapsedMs.longValue = nowMs
                }
            }
        }
    }

    Spacer(modifier.graphicsLayer { rotationZ = CrewRadarSweep.beamAt(elapsedMs.longValue) }.drawBehind {
        val radius = crewRadarRadius(style)
        // Sweep gradients start at three o'clock: turned back so that the beam points up.
        rotate(-90f) {
            drawCircle(
                Brush.sweepGradient(
                    0f to Color.Transparent,
                    BEAM_TAIL_START to Color.Transparent,
                    BEAM_TAIL_MIDDLE to color.copy(alpha = 0.10f),
                    1f to color.copy(alpha = 0.34f),
                    center = center
                ),
                radius
            )
        }
        val tip = Offset(center.x, center.y - radius)
        drawLine(
            Brush.linearGradient(
                listOf(color.copy(alpha = 0.2f), color.copy(alpha = 0.85f)),
                start = center,
                end = tip
            ),
            center,
            tip,
            1.5.dp.toPx()
        )
    })
    Spacer(modifier.graphicsLayer().drawBehind {
        val nowMs = elapsedMs.longValue
        val turn = currentHeading()
        val radius = crewRadarRadius(style)
        val disc = style.markerRadius.toPx()
        currentTargets().forEach { target ->
            val sinceMs = pings.sincePassed(target.id, nowMs) ?: return@forEach
            val angle = Math.toRadians(CrewHeading.onScreen(target.bearing.toDouble(), turn).toDouble())
            val point = Offset(
                center.x + (sin(angle) * target.fraction * radius).toFloat(),
                center.y - (cos(angle) * target.fraction * radius).toFloat()
            )
            CrewRadarSweep.rings(sinceMs).forEach { ring ->
                drawCircle(
                    target.color.copy(alpha = target.color.alpha * ring.alpha),
                    disc * (1f + ring.spread * PING_REACH),
                    point,
                    style = Stroke(1.75.dp.toPx())
                )
            }
        }
    })
}

/** How far a ping spreads beyond the marker, in marker radii. */
private const val PING_REACH = 1.9f

/** The beam's tail fades out over 110 degrees behind it. */
private const val BEAM_TAIL_START = 1f - 110f / 360f
private const val BEAM_TAIL_MIDDLE = 1f - 50f / 360f
