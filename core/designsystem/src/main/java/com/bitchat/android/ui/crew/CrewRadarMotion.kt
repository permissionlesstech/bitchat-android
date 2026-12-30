package com.bitchat.android.ui.crew

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import com.bitchat.android.ui.theme.BitchatMotion
import kotlin.math.atan2
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext

/** Someone on the radar, [east] and [north] of its middle in meters. */
@Immutable
data class RadarMember(
    val id: String,
    val name: String,
    val color: Color,
    val isUrgent: Boolean,
    val east: Float,
    val north: Float,
    /** The radar is centered on them. */
    val isCenter: Boolean = false,
    /** This is where they were some time ago, not where they are. */
    val isPast: Boolean = false
)

/** What sits in the middle of the radar while that is not a member. */
enum class RadarMark {
    /** Us, with our position shared. */
    SELF,

    /** Us, with our position only on this device. */
    SELF_LOCAL,
    MIDDLE
}

/** The distances written beside the rings, all at [angle]. */
data class RadarRingLabels(val angle: Float, val texts: List<String>)

/** A number on its way to its target, on the clock of [CrewRadarMotion]. */
private class RadarEase(initial: Float) {
    private var from = initial
    private var startNanos = 0L
    private var durationMs = 0
    var target = initial
        private set

    fun at(nowNanos: Long): Float {
        val elapsedMs = (nowNanos - startNanos) / NANOS_PER_MS
        if (elapsedMs >= durationMs) return target
        return from + (target - from) * FastOutSlowInEasing.transform(elapsedMs / durationMs)
    }

    fun isAtRest(nowNanos: Long): Boolean = (nowNanos - startNanos) / NANOS_PER_MS >= durationMs

    fun easeTo(next: Float, nowNanos: Long, durationMs: Int) {
        if (next == target) return
        from = at(nowNanos)
        target = next
        startNanos = nowNanos
        this.durationMs = durationMs
    }

    /** Fades in, or out a little faster. */
    fun fadeTo(isShown: Boolean, nowNanos: Long) =
        easeTo(if (isShown) 1f else 0f, nowNanos, if (isShown) BitchatMotion.STANDARD_MS else BitchatMotion.QUICK_MS)

    private companion object {
        const val NANOS_PER_MS = 1_000_000f
    }
}

/** The latest of the things that take one another's place, and those still fading out. */
class RadarCrossFade<T : Any> {
    private val layers = LinkedHashMap<T, RadarEase>()

    /** The first one, with [isAtOnce], is simply there. */
    fun show(shown: T?, nowNanos: Long, isAtOnce: Boolean) {
        layers.values.removeAll { it.target == 0f && it.isAtRest(nowNanos) }
        if (shown != null) layers.getOrPut(shown) { RadarEase(if (isAtOnce) 1f else 0f) }
        layers.forEach { (layer, alpha) -> alpha.fadeTo(layer == shown, nowNanos) }
    }

    fun forEach(nowNanos: Long, draw: (T, alpha: Float) -> Unit) =
        layers.forEach { (layer, alpha) -> draw(layer, alpha.at(nowNanos)) }

    fun isAtRest(nowNanos: Long): Boolean = layers.values.all { it.isAtRest(nowNanos) }
}

/** A member as drawn right now. */
class RadarDot(
    val member: RadarMember,
    /** From the middle, `1` being the outer ring; east and south are positive. */
    val offset: Offset,
    /** How far they have come in, `0..1`. */
    val presence: Float,
    /** How far they have turned into someone asking for help, `0..1`. */
    val urgency: Float
)

/**
 * Lets everything on the radar glide: members to their next pin, in and out, the zoom, and the
 * names and ring distances to their next place. Kept by member, and only read while drawing.
 *
 * It has a clock of its own, which [run] moves while something is under way and which otherwise
 * stands still, so that a resting radar is not drawn again.
 */
class CrewRadarMotion {
    private class Track(var member: RadarMember, isThere: Boolean) {
        val east = RadarEase(member.east)
        val north = RadarEase(member.north)
        val presence = RadarEase(if (isThere) 1f else 0f)
        val urgency = RadarEase(if (member.isUrgent) 1f else 0f)

        var labelSlot: RadarLabelSlot? = null
        /** How far the name was from its place when it set out for it. */
        var labelDetour = Offset.Zero
        var labelShown = Offset.Zero
        val labelArrival = RadarEase(1f)

        fun eases() = arrayOf(east, north, presence, urgency, labelArrival)
    }

    private val tracks = LinkedHashMap<String, Track>()
    private var logScale: RadarEase? = null
    private val wakes = Channel<Unit>(Channel.CONFLATED)

    val marks = RadarCrossFade<RadarMark>()
    val ringLabels = RadarCrossFade<RadarRingLabels>()

    /** Where the ring distances went last time. */
    var ringAngle: Float? = null
        private set

    /** Reading it while drawing draws again as long as something moves. */
    var nowNanos by mutableLongStateOf(0L)
        private set

    /**
     * Whether the radar has only just opened. Our own position reaches it a moment after the pins
     * and moves its middle; gliding there would show everyone where they are not.
     */
    var isOpening = false

    /** Goes up with everything [show] takes in. */
    private var version = 0
    private var targets: Targets? = null

    /** Takes in what the radar should show. What is there while it opens does not come in. */
    fun show(members: List<RadarMember>, scaleMeters: Double, mark: RadarMark?) {
        val now = nowNanos
        val isAtOnce = isOpening || logScale == null
        val moveMs = if (isAtOnce) 0 else MOVE_MS
        version++
        val scale = logScale ?: RadarEase(ln(scaleMeters).toFloat()).also { logScale = it }
        scale.easeTo(ln(scaleMeters).toFloat(), now, moveMs)
        marks.show(mark, now, isAtOnce = isAtOnce)

        tracks.values.removeAll { it.presence.target == 0f && it.presence.isAtRest(now) }
        val present = members.mapTo(HashSet()) { it.id }
        members.forEach { member ->
            val track = tracks.getOrPut(member.id) { Track(member, isThere = isAtOnce) }
            track.member = member
            track.east.easeTo(member.east, now, moveMs)
            track.north.easeTo(member.north, now, moveMs)
            track.urgency.easeTo(if (member.isUrgent) 1f else 0f, now, BitchatMotion.STANDARD_MS)
        }
        tracks.forEach { (id, track) -> track.presence.fadeTo(id in present, now) }
    }

    /** The members as they are now, the one at the center last, so that it is drawn on top. */
    fun dots(): List<RadarDot> {
        val now = nowNanos
        val scaleMeters = exp((logScale ?: return emptyList()).at(now))
        return tracks.values.map { track ->
            var offset = Offset(track.east.at(now), -track.north.at(now)) / scaleMeters
            val distance = hypot(offset.x, offset.y)
            // Nobody leaves the radar while it still zooms out to reach them.
            if (distance > 1f) offset /= distance
            RadarDot(track.member, offset, track.presence.at(now), track.urgency.at(now))
        }.sortedBy { it.member.isCenter }
    }

    private class Targets(val nowNanos: Long, val version: Int, val urgentColor: Color, val list: List<RadarTarget>)

    /** Whom the beam finds, where they are now, which leaves out who was there earlier. Asked every frame, so kept until something moves. */
    fun targets(urgentColor: Color): List<RadarTarget> {
        val now = nowNanos
        targets?.takeIf { it.nowNanos == now && it.version == version && it.urgentColor == urgentColor }
            ?.let { return it.list }
        val list = dots().filterNot { it.member.isCenter || it.member.isPast }.map { dot ->
            RadarTarget(
                id = dot.member.id,
                bearing = Math.toDegrees(atan2(dot.offset.x, -dot.offset.y).toDouble()).toFloat(),
                fraction = hypot(dot.offset.x, dot.offset.y),
                color = lerp(dot.member.color, urgentColor, dot.urgency).copy(alpha = dot.presence)
            )
        }
        targets = Targets(now, version, urgentColor, list)
        return list
    }

    /** On which side of the member's marker the name went last time. */
    fun labelSlot(id: String): RadarLabelSlot? = tracks[id]?.labelSlot

    /**
     * Where the name of member [id] is drawn, from its marker, when it belongs at [place]. It
     * keeps up with a place that moves, and eases over when it changes to another [slot].
     */
    fun labelAt(id: String, slot: RadarLabelSlot, place: Offset): Offset {
        val track = tracks[id] ?: return place
        val now = nowNanos
        if (track.labelSlot != null && track.labelSlot != slot) {
            track.labelDetour = track.labelShown - place
            track.labelArrival.easeTo(0f, now, 0)
            track.labelArrival.easeTo(1f, now, BitchatMotion.STANDARD_MS)
        }
        track.labelSlot = slot
        return (place + track.labelDetour * (1f - track.labelArrival.at(now))).also { track.labelShown = it }
    }

    fun showRingLabels(labels: RadarRingLabels) {
        ringLabels.show(labels, nowNanos, isAtOnce = ringAngle == null)
        ringAngle = labels.angle
    }

    /** To be called at the end of drawing: has [run] move the clock on if there is more to come. */
    fun keepGoing() {
        if (!isAtRest()) wakes.trySend(Unit)
    }

    fun isAtRest(): Boolean {
        val now = nowNanos
        return logScale?.isAtRest(now) != false && marks.isAtRest(now) && ringLabels.isAtRest(now) &&
            tracks.values.all { track -> track.eases().all { it.isAtRest(now) } }
    }

    /** Moves the clock, at the system's animation speed, whenever something is under way. */
    suspend fun run() {
        val motionScale = currentCoroutineContext()[MotionDurationScale]
        for (wake in wakes) {
            var lastNanos: Long? = null
            while (!isAtRest()) {
                withFrameNanos { frameNanos ->
                    val scale = motionScale?.scaleFactor ?: 1f
                    val passed = frameNanos - (lastNanos ?: frameNanos)
                    lastNanos = frameNanos
                    advance(if (scale > 0f) (passed / scale).toLong() else ALL_DONE_NANOS)
                }
            }
        }
    }

    fun advance(nanos: Long) {
        nowNanos += nanos
    }

    private companion object {
        /** The way to a new pin; longer than a fade, as the eye follows it. */
        const val MOVE_MS = 400

        /** With animations off, everything is over in one step. */
        const val ALL_DONE_NANOS = 1_000_000_000L
    }
}
