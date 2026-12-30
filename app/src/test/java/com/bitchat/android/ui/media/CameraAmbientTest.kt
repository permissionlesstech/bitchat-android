package com.bitchat.android.ui.media

import com.bitchat.android.ui.media.capture.CameraAmbient
import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer

class CameraAmbientTest {
    /** A landscape 8x6 sensor picture: left half bright, right half dark, neutral chroma. */
    private fun sample(rotation: Int, mirrored: Boolean = false, columns: Int = 4): CameraAmbient.Sample {
        val width = 8
        val height = 6
        val y = ByteBuffer.allocate(width * height)
        for (row in 0 until height) for (column in 0 until width) {
            y.put(row * width + column, (if (column < width / 2) 200 else 40).toByte())
        }
        val chroma = ByteBuffer.allocate((width / 2) * (height / 2)).apply {
            for (i in 0 until capacity()) put(i, 128.toByte())
        }
        return CameraAmbient.sample(
            width = width,
            height = height,
            y = y,
            yRowStride = width,
            yPixelStride = 1,
            u = chroma,
            v = chroma.duplicate(),
            uvRowStride = width / 2,
            uvPixelStride = 1,
            rotationDegrees = rotation,
            mirrored = mirrored,
            columns = columns
        )
    }

    private fun CameraAmbient.Sample.gray(column: Int, row: Int): Int = pixels[row * width + column] and 0xFF

    @Test
    fun keepsSensorOrientationWithoutRotation() {
        val out = sample(rotation = 0)
        assertEquals(4, out.width)
        assertEquals(3, out.height)
        assertEquals(200, out.gray(0, 1))
        assertEquals(40, out.gray(3, 1))
    }

    @Test
    fun rotatesToAnUprightPortraitPicture() {
        // Rotating 90° clockwise moves the sensor's left half to the top.
        val out = sample(rotation = 90, columns = 3)
        assertEquals(3, out.width)
        assertEquals(4, out.height)
        assertEquals(200, out.gray(1, 0))
        assertEquals(40, out.gray(1, out.height - 1))
    }

    @Test
    fun counterRotationMovesTheBrightHalfToTheBottom() {
        val out = sample(rotation = 270, columns = 3)
        assertEquals(40, out.gray(1, 0))
        assertEquals(200, out.gray(1, out.height - 1))
    }

    @Test
    fun mirrorsLikeTheFrontPreview() {
        val out = sample(rotation = 0, mirrored = true)
        assertEquals(40, out.gray(0, 1))
        assertEquals(200, out.gray(3, 1))
    }

    @Test
    fun producesOpaqueNeutralPixelsForNeutralChroma() {
        val pixel = sample(rotation = 0).pixels[0]
        assertEquals(0xFF, pixel ushr 24)
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        assertEquals(r, g)
        assertEquals(g, b)
    }

    @Test
    fun aFinePatternStaysTheSameWhenItMovesByAPixel() {
        val width = 640
        val height = 480
        val chroma = ByteBuffer.allocate((width / 2) * (height / 2)).apply {
            for (i in 0 until capacity()) put(i, 128.toByte())
        }
        // A black and white rug whose lines are far narrower than the patch behind one pixel.
        fun rug(shift: Int): CameraAmbient.Sample {
            val y = ByteBuffer.allocate(width * height)
            for (row in 0 until height) for (column in 0 until width) {
                y.put(row * width + column, (if ((column + shift) / 5 % 2 == 0) 220 else 20).toByte())
            }
            return CameraAmbient.sample(
                width = width, height = height,
                y = y, yRowStride = width, yPixelStride = 1,
                u = chroma, v = chroma, uvRowStride = width / 2, uvPixelStride = 1,
                rotationDegrees = 0, mirrored = false
            )
        }
        val before = rug(shift = 0)
        for (shift in 1..9) {
            val after = rug(shift)
            for (row in 0 until before.height) for (column in 0 until before.width) {
                assertEquals(before.gray(column, row).toFloat(), after.gray(column, row).toFloat(), 40f)
            }
        }
    }
}
