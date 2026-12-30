package com.bitchat.android.groups.crew

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Synthetic coordinates near 0°/0° only. */
class CrewStillnessTest {
    private val stillness = CrewStillness()

    /** [metersNorth] of 0°/0°. */
    private fun at(seconds: Int, metersNorth: Double, accuracy: Float = 5f) =
        stillness.update(CrewFix(metersNorth / 111_195.0, 0.0, accuracy, seconds * 1_000L))

    @Test
    fun `staying in one place for three minutes is still`() {
        assertFalse(at(0, 0.0))
        assertFalse(at(170, 10.0))
        assertTrue(at(180, 20.0))
        assertTrue(at(240, 5.0))
    }

    @Test
    fun `walking slowly is not`() {
        // 12 meters a minute.
        (0..20).forEach { assertFalse(at(it * 30, it * 6.0)) }
    }

    @Test
    fun `leaving ends it at once, and the wait starts over`() {
        at(0, 0.0)
        assertTrue(at(200, 0.0))
        assertFalse(at(260, 40.0))
        assertFalse(at(400, 40.0))
        assertTrue(at(440, 40.0))
    }

    @Test
    fun `vague fixes may scatter, but do not hide that someone left`() {
        at(0, 0.0, accuracy = 60f)
        assertTrue(at(200, 55.0, accuracy = 60f))
        assertFalse(at(260, 150.0, accuracy = 2_000f))
    }
}
