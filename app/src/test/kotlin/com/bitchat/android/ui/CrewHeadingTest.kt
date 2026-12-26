package com.bitchat.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CrewHeadingTest {
    @Test
    fun `angles wrap into a full turn`() {
        assertEquals(350f, CrewHeading.normalize(-10f), 0.001f)
        assertEquals(10f, CrewHeading.normalize(370f), 0.001f)
        assertEquals(0f, CrewHeading.normalize(360f), 0.001f)
    }

    @Test
    fun `the shortest turn crosses north when that is shorter`() {
        assertEquals(20f, CrewHeading.shortestTurn(350f, 10f), 0.001f)
        assertEquals(-20f, CrewHeading.shortestTurn(10f, 350f), 0.001f)
        assertEquals(90f, CrewHeading.shortestTurn(0f, 90f), 0.001f)
    }

    @Test
    fun `smoothing eases toward a reading across north instead of spinning round`() {
        assertEquals(10f, CrewHeading.smooth(null, 10f), 0.001f)
        val eased = CrewHeading.smooth(350f, 10f)
        assertEquals(354f, eased, 0.001f)
    }

    @Test
    fun `a member ahead of the phone is drawn at the top`() {
        // Facing east, someone to the east is straight ahead and someone to the north is on the left.
        assertEquals(0f, CrewHeading.onScreen(90.0, 90f), 0.001f)
        assertEquals(270f, CrewHeading.onScreen(0.0, 90f), 0.001f)
        // Without a compass the radar stays north up.
        assertEquals(135f, CrewHeading.onScreen(135.0, null), 0.001f)
    }

    @Test
    fun `the first reading is shown as it is and a still phone is left alone`() {
        val filter = CrewHeadingFilter()
        assertEquals(10f, filter.next(10f)!!, 0.001f)
        assertNull(filter.next(10f))
    }

    @Test
    fun `a turn smaller than the old dead band still arrives`() {
        val filter = CrewHeadingFilter()
        var shown = filter.next(0f)!!
        repeat(100) { shown = filter.next(2f) ?: shown }
        assertEquals(2f, shown, CrewHeading.MIN_CHANGE_DEGREES)
    }

    @Test
    fun `jitter around one heading is not shown`() {
        val filter = CrewHeadingFilter()
        filter.next(90f)
        repeat(50) { assertNull(filter.next(if (it % 2 == 0) 90.4f else 89.6f)) }
    }

    @Test
    fun `a slow turn across north is followed the short way`() {
        val filter = CrewHeadingFilter()
        var shown = filter.next(359f)!!
        repeat(100) { shown = filter.next(1f) ?: shown }
        assertEquals(0f, CrewHeading.shortestTurn(shown, 1f), CrewHeading.MIN_CHANGE_DEGREES)
    }
}
