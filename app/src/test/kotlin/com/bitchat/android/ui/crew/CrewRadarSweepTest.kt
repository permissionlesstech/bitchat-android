package com.bitchat.android.ui.crew

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CrewRadarSweepTest {
    private val pings = CrewRadarPings()

    @Test
    fun `the beam turns clockwise once per turn`() {
        val start = CrewRadarSweep.START_DEGREES
        assertEquals(start, CrewRadarSweep.beamAt(0), 0.001f)
        assertEquals(start + 90f, CrewRadarSweep.beamAt(CrewRadarSweep.TURN_MS / 4), 0.001f)
        assertEquals(start, CrewRadarSweep.beamAt(CrewRadarSweep.TURN_MS), 0.001f)
    }

    @Test
    fun `a member pings once each time the beam comes round`() {
        val passes = passesDuring(CrewRadarSweep.TURN_MS * 2) { mapOf("a" to 100f) }

        assertEquals(2, passes.size)
        // The beam starts at 40 degrees, so it is at 100 after a sixth of a turn.
        assertEquals(CrewRadarSweep.TURN_MS / 6f, passes[0].toFloat(), FRAME_MS.toFloat())
        assertEquals(CrewRadarSweep.TURN_MS.toFloat(), (passes[1] - passes[0]).toFloat(), FRAME_MS.toFloat())
    }

    @Test
    fun `a member straight up pings although angles wrap there`() {
        assertEquals(1, passesDuring(CrewRadarSweep.TURN_MS) { mapOf("a" to 0f) }.size)
    }

    @Test
    fun `nothing pings when the radar opens or a member appears`() {
        pings.advance(beam = 40f, angles = mapOf("a" to 39f), nowMs = 0)
        pings.advance(beam = 41f, angles = mapOf("a" to 39f, "b" to 40f), nowMs = 16)

        assertNull(pings.sincePassed("a", 16))
        assertNull(pings.sincePassed("b", 16))
    }

    @Test
    fun `compass jitter under the beam does not restart a ping`() {
        pings.advance(beam = 40f, angles = mapOf("a" to 41f), nowMs = 0)
        pings.advance(beam = 41f, angles = mapOf("a" to 40.5f), nowMs = 16)
        pings.advance(beam = 41f, angles = mapOf("a" to 41.5f), nowMs = 32)
        pings.advance(beam = 41.5f, angles = mapOf("a" to 41f), nowMs = 48)

        assertEquals(84L, pings.sincePassed("a", 100))
    }

    @Test
    fun `a ping runs on while the compass turns the member away`() {
        pings.advance(beam = 40f, angles = mapOf("a" to 41f), nowMs = 0)
        pings.advance(beam = 42f, angles = mapOf("a" to 41f), nowMs = 16)
        pings.advance(beam = 43f, angles = mapOf("a" to 160f), nowMs = 32)

        assertEquals(16L, pings.sincePassed("a", 32))
    }

    @Test
    fun `a member who left the radar is forgotten`() {
        pings.advance(beam = 40f, angles = mapOf("a" to 41f), nowMs = 0)
        pings.advance(beam = 42f, angles = mapOf("a" to 41f), nowMs = 16)
        assertNotNull(pings.sincePassed("a", 16))

        pings.advance(beam = 43f, angles = emptyMap(), nowMs = 32)

        assertNull(pings.sincePassed("a", 32))
    }

    @Test
    fun `rings spread and fade until the ping is over`() {
        assertEquals(1, CrewRadarSweep.rings(0).size)
        val early = CrewRadarSweep.rings(400)
        val late = CrewRadarSweep.rings(1_200)

        assertEquals(2, early.size)
        assertTrue(late[0].spread > early[0].spread)
        assertTrue(late[0].alpha < early[0].alpha)
        assertTrue(CrewRadarSweep.rings(CrewRadarSweep.PING_MS).isEmpty())
    }

    /** When "a" pinged while the beam turned for [durationMs]. */
    private fun passesDuring(durationMs: Long, angles: () -> Map<String, Float>): List<Long> {
        val passes = mutableListOf<Long>()
        for (nowMs in 0..durationMs step FRAME_MS) {
            pings.advance(CrewRadarSweep.beamAt(nowMs), angles(), nowMs)
            if (pings.sincePassed("a", nowMs) == 0L) passes += nowMs
        }
        return passes
    }

    private companion object {
        const val FRAME_MS = 16L
    }
}
