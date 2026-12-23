package com.bitchat.android.ui.globe

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LabelPlacerTest {

    @Test
    fun `a label that overlaps one already placed is left out`() {
        val placer = LabelPlacer().apply { reset(emptyList(), Offset.Zero, padding = 2f) }

        assertTrue(placer.claim(0f, 0f, 50f, 10f))
        assertFalse(placer.claim(40f, 5f, 90f, 15f))
        assertFalse("too close, within the padding", placer.claim(51f, 0f, 90f, 10f))
        assertTrue(placer.claim(60f, 0f, 90f, 10f))
    }

    @Test
    fun `labels stay out from under the controls`() {
        val zoomButtons = Rect(left = 300f, top = 100f, right = 340f, bottom = 220f)
        // The map starts 20px down in root coordinates; obstacles are given in root coordinates.
        val placer = LabelPlacer().apply { reset(listOf(zoomButtons), Offset(0f, 20f), padding = 0f) }

        assertFalse(placer.claim(280f, 90f, 320f, 100f))
        assertTrue("above the buttons once the offset is applied", placer.claim(280f, 60f, 320f, 75f))
    }

    @Test
    fun `reset starts a new frame`() {
        val placer = LabelPlacer().apply { reset(emptyList(), Offset.Zero, padding = 0f) }
        assertTrue(placer.claim(0f, 0f, 10f, 10f))
        placer.reset(emptyList(), Offset.Zero, padding = 0f)
        assertTrue(placer.claim(0f, 0f, 10f, 10f))
    }

    @Test
    fun `a name may touch its own dot but no other`() {
        val placer = LabelPlacer().apply { reset(emptyList(), Offset.Zero, padding = 3f) }
        val ownDot = placer.block(0f, 0f, 4f, 4f)
        placer.block(60f, 0f, 64f, 4f)

        assertFalse("runs into the next city's dot", placer.claim(6f, 0f, 62f, 6f, own = ownDot))
        assertTrue(placer.claim(6f, 0f, 50f, 6f, own = ownDot))
    }

    @Test
    fun `more boxes than fit at first are all kept`() {
        val placer = LabelPlacer().apply { reset(emptyList(), Offset.Zero, padding = 0f) }
        repeat(200) { placer.block(it * 10f, 0f, it * 10f + 5f, 5f) }

        assertFalse(placer.claim(1_991f, 1f, 1_994f, 4f))
        assertTrue(placer.claim(1_996f, 1f, 1_999f, 4f))
    }
}
