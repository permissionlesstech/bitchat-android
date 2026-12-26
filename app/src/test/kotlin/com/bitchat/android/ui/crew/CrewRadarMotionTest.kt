package com.bitchat.android.ui.crew

import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** The radar on synthetic meters from its middle. */
@OptIn(ExperimentalCoroutinesApi::class)
class CrewRadarMotionTest {
    private val motion = CrewRadarMotion()

    private fun member(id: String, east: Float, north: Float = 0f, isUrgent: Boolean = false) =
        RadarMember(id, id, Color.Blue, isUrgent, east, north)

    /** What [value] is on every frame until everything rests. */
    private fun framesOf(value: () -> Float): List<Float> {
        val frames = mutableListOf(value())
        while (!motion.isAtRest()) {
            motion.advance(FRAME_NANOS)
            frames += value()
            assertTrue("comes to rest", frames.size < 60)
        }
        return frames
    }

    private fun dot(id: String) = motion.dots().firstOrNull { it.member.id == id }

    private fun assertGlides(frames: List<Float>, from: Float, to: Float) {
        assertEquals(from, frames.first(), 0.001f)
        assertEquals(to, frames.last(), 0.001f)
        val largest = frames.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest: $frames", largest < abs(to - from) * 0.4f)
    }

    @Test
    fun `whoever is there first is simply there`() {
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)

        assertTrue(motion.isAtRest())
        assertEquals(1f, dot("a")!!.presence, 0f)
        assertEquals(0.5f, dot("a")!!.offset.x, 0.001f)
    }

    @Test
    fun `a member travels to the next pin and so does the beam's target`() {
        motion.show(listOf(member("a", 0f, 50f)), 100.0, RadarMark.SELF)
        motion.show(listOf(member("a", 50f, 0f)), 100.0, RadarMark.SELF)

        assertGlides(framesOf { dot("a")!!.offset.x }, 0f, 0.5f)
        val target = motion.targets(Color.Red).single()
        assertEquals(90f, target.bearing, 0.01f)
        assertEquals(0.5f, target.fraction, 0.001f)
    }

    @Test
    fun `showing the same again keeps the radar at rest`() {
        repeat(3) { motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF) }
        assertTrue(motion.isAtRest())
    }

    @Test
    fun `the zoom eases and nobody leaves the radar meanwhile`() {
        motion.show(listOf(member("a", 100f)), 100.0, RadarMark.SELF)
        motion.show(listOf(member("a", 100f), member("b", 900f)), 1_000.0, RadarMark.SELF)

        assertEquals(1f, dot("b")!!.offset.x, 0.001f)
        assertGlides(framesOf { dot("a")!!.offset.x }, 1f, 0.1f)
        assertEquals(0.9f, dot("b")!!.offset.x, 0.001f)
    }

    @Test
    fun `members and marks fade in and out before they are gone`() {
        val show = { ids: List<String>, mark: RadarMark -> motion.show(ids.map { member(it, 50f) }, 100.0, mark) }
        show(listOf("a"), RadarMark.MIDDLE)
        show(listOf("a", "b"), RadarMark.SELF)
        assertGlides(framesOf { dot("b")!!.presence }, 0f, 1f)

        show(listOf("a"), RadarMark.SELF)
        assertGlides(framesOf { dot("b")!!.presence }, 1f, 0f)
        show(listOf("a"), RadarMark.SELF)
        assertNull(dot("b"))
        val marks = mutableListOf<RadarMark>()
        motion.marks.forEach(motion.nowNanos) { mark, _ -> marks += mark }
        assertEquals(listOf(RadarMark.SELF), marks)
    }

    @Test
    fun `the halo of someone asking for help grows`() {
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)
        motion.show(listOf(member("a", 50f, isUrgent = true)), 100.0, RadarMark.SELF)
        assertGlides(framesOf { dot("a")!!.urgency }, 0f, 1f)
    }

    @Test
    fun `a name eases to another side but keeps up with a place that moves`() {
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)
        val below = Offset(0f, 20f)
        val above = Offset(0f, -30f)
        assertEquals(below, motion.labelAt("a", RadarLabelSlot.BELOW, below))
        assertEquals(below + Offset(3f, 0f), motion.labelAt("a", RadarLabelSlot.BELOW, below + Offset(3f, 0f)))
        assertTrue(motion.isAtRest())

        assertEquals(below.y, motion.labelAt("a", RadarLabelSlot.ABOVE, above).y, 0.001f)
        assertGlides(framesOf { motion.labelAt("a", RadarLabelSlot.ABOVE, above).y }, below.y, above.y)
    }

    @Test
    fun `ring distances cross over to another angle`() {
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)
        val old = RadarRingLabels(135f, listOf("50 m"))
        val new = RadarRingLabels(45f, listOf("50 m"))
        motion.showRingLabels(old)
        assertTrue(motion.isAtRest())

        fun alphaOf(labels: RadarRingLabels): Float {
            var found = 0f
            motion.ringLabels.forEach(motion.nowNanos) { shown, alpha -> if (shown == labels) found = alpha }
            return found
        }
        motion.showRingLabels(new)
        assertEquals(1f, alphaOf(old), 0f)
        assertGlides(framesOf { alphaOf(new) }, 0f, 1f)
        assertEquals(0f, alphaOf(old), 0f)
    }

    @Test
    fun `while the radar opens nobody glides through places where they are not`() {
        motion.isOpening = true
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.MIDDLE)
        motion.show(listOf(member("a", -40f), member("b", 20f)), 200.0, RadarMark.SELF)
        assertEquals(-0.2f, dot("a")!!.offset.x, 0.001f)
        assertEquals(1f, dot("b")!!.presence, 0.001f)

        motion.isOpening = false
        motion.show(listOf(member("a", 60f), member("b", 20f)), 200.0, RadarMark.SELF)
        assertEquals(-0.2f, dot("a")!!.offset.x, 0.001f)
    }

    @Test
    fun `whom the beam passes is worked out again only when it changed`() {
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)
        val resting = motion.targets(Color.Red)
        assertSame(resting, motion.targets(Color.Red))

        motion.show(listOf(member("a", 100f)), 100.0, RadarMark.SELF)
        motion.advance(1_000_000_000L)
        assertEquals(1f, motion.targets(Color.Red).single().fraction, 0.001f)
    }

    @Test
    fun `the clock asks for frames only while something moves`() = withFrames(scale = 1f) { clock ->
        assertFalse(clock.hasAwaiters)
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)
        motion.keepGoing()
        assertFalse(clock.hasAwaiters)

        motion.show(listOf(member("a", 90f)), 100.0, RadarMark.SELF)
        motion.keepGoing()
        var frames = 0
        while (clock.hasAwaiters) clock.sendFrame(1_000_000_000L + FRAME_NANOS * frames++)
        assertTrue("$frames frames", frames in 20..30)
        assertEquals(0.9f, dot("a")!!.offset.x, 0.001f)
    }

    @Test
    fun `with animations off everything is there with the first frame`() = withFrames(scale = 0f) { clock ->
        motion.show(listOf(member("a", 50f)), 100.0, RadarMark.SELF)
        motion.show(listOf(member("a", 90f)), 100.0, RadarMark.SELF)
        motion.keepGoing()
        clock.sendFrame(1_000_000_000L)
        assertEquals(0.9f, dot("a")!!.offset.x, 0.001f)
        assertFalse(clock.hasAwaiters)
    }

    private fun withFrames(scale: Float, block: TestScope.(BroadcastFrameClock) -> Unit) = runTest {
        val clock = BroadcastFrameClock()
        val motionScale = object : MotionDurationScale {
            override val scaleFactor = scale
        }
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler) + clock + motionScale) { motion.run() }
        block(clock)
    }

    @Test
    fun `the compass takes over and lets go the shorter way round`() = runTest {
        val clock = BroadcastFrameClock()
        val turn = CrewTurn(CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler) + clock))
        var frame = 1L
        fun turnsOf(change: () -> Unit): List<Float> {
            val turns = mutableListOf(CrewHeading.shortestTurn(0f, turn.value))
            change()
            while (clock.hasAwaiters) {
                clock.sendFrame(FRAME_NANOS * frame++)
                turns += CrewHeading.shortestTurn(0f, turn.value)
            }
            return turns
        }
        // West of north rather than three quarters round, and back.
        assertGlides(turnsOf { turn.easeTo(270f) }, 0f, -90f)
        turn.follow(272f)
        assertEquals(272f, turn.value, 0.001f)
        assertGlides(turnsOf { turn.easeTo(0f) }, -88f, 0f)
    }

    private companion object {
        const val FRAME_NANOS = 16_000_000L
    }
}
