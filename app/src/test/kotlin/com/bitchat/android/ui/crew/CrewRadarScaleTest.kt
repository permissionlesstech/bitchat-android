package com.bitchat.android.ui.crew

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CrewRadarScaleTest {

    @Test
    fun `every ring stands for a round distance`() {
        assertEquals(60.0, radarScaleMeters(0.0), 0.0)
        assertEquals(300.0, radarScaleMeters(250.0), 0.0)
        assertEquals(600.0, radarScaleMeters(300.0), 0.0)
        assertEquals(3_000.0, radarScaleMeters(1_500.0), 0.0)
    }

    @Test
    fun `everyone is inside the outer ring with room to spare`() {
        var farthest = 1.0
        while (farthest < 19_000_000.0) {
            assertTrue("$farthest", radarScaleMeters(farthest) >= farthest * 1.1)
            farthest *= 1.07
        }
        // The other side of the earth.
        assertTrue(radarScaleMeters(20_037_500.0) > 20_037_500.0)
    }
}
