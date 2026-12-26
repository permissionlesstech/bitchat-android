package com.bitchat.android.ui.media

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhotoZoomTest {

    private val middle = Offset(500f, 1000f)

    /** A wide photo on a tall screen: as wide as the screen and a quarter as high. */
    private fun wide() = PhotoZoom(Size(2000f, 1000f)).apply { onScreen(Size(1000f, 2000f)) }

    @Test
    fun `zooming keeps the spot between the fingers in place`() {
        val zoom = PhotoZoom(Size(1000f, 2000f)).apply { onScreen(Size(1000f, 2000f)) }
        val fingers = Offset(700f, 1200f)

        zoom.transform(fingers, Offset.Zero, 2f)

        // The photo point that was under the fingers, at 200/200 from the middle, now lies there.
        val spot = middle + zoom.offset + (fingers - middle) * zoom.scale
        assertEquals(fingers, spot)
    }

    @Test
    fun `the photo is never smaller than the screen nor closer than the limit`() {
        val zoom = wide()

        zoom.transform(middle, Offset.Zero, 0.2f)
        assertEquals(1f, zoom.scale)
        assertFalse(zoom.isZoomedIn)

        zoom.transform(middle, Offset.Zero, 100f)
        assertEquals(MAX_PHOTO_ZOOM, zoom.scale)
        assertTrue(zoom.isZoomedIn)
    }

    @Test
    fun `a zoomed photo moves up to its edge and no further`() {
        val zoom = wide()
        zoom.transform(middle, Offset.Zero, 2f)

        zoom.transform(middle, Offset(10_000f, 10_000f), 1f)

        // Twice the screen's width has half a screen to spare on each side. Its height still fits.
        assertEquals(Offset(500f, 0f), zoom.offset)
        assertFalse(zoom.canPanSideways(1f))
        assertTrue(zoom.canPanSideways(-1f))
    }

    @Test
    fun `a photo that fits leaves the swipe to the next one`() {
        val zoom = wide()
        assertFalse(zoom.canPanSideways(50f))
        assertFalse(zoom.canPanSideways(-50f))

        zoom.transform(middle, Offset.Zero, 3f)
        zoom.reset()
        assertEquals(1f, zoom.scale)
        assertEquals(Offset.Zero, zoom.offset)
    }

    @Test
    fun `turning the phone brings the photo back within its new edges`() {
        val zoom = wide()
        zoom.transform(middle, Offset.Zero, 2f)
        zoom.transform(middle, Offset(500f, 0f), 1f)

        zoom.onScreen(Size(2000f, 1000f))

        assertEquals(Offset(500f, 0f), zoom.offset)
        zoom.onScreen(Size(4000f, 100f))
        assertEquals(Offset.Zero, zoom.offset)
    }
}
