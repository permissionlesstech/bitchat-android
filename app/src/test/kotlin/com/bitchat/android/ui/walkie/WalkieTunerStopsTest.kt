package com.bitchat.android.ui.walkie

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class WalkieTunerStopsTest {

    @Test
    fun chipsOfDifferentWidthsSitSideBySideWithAnEvenGap() {
        val stops = TunerStops.centers(floatArrayOf(60f, 100f, 40f), gap = 10f)
        // 0; then 30 + 10 + 50; then 90 + 50 + 10 + 20.
        assertArrayEquals(floatArrayOf(0f, 90f, 170f), stops, 0f)
    }

    @Test
    fun aPositionTunesToTheNearestChip() {
        val stops = floatArrayOf(0f, 90f, 170f)
        assertEquals(0, TunerStops.nearest(-40f, stops))
        assertEquals(0, TunerStops.nearest(44f, stops))
        assertEquals(1, TunerStops.nearest(46f, stops))
        assertEquals(2, TunerStops.nearest(131f, stops))
        assertEquals(2, TunerStops.nearest(900f, stops))
    }

    @Test
    fun anEmptyRailHasNothingToTuneTo() {
        assertEquals(0, TunerStops.centers(FloatArray(0), gap = 10f).size)
        assertEquals(0, TunerStops.nearest(12f, FloatArray(0)))
    }
}
