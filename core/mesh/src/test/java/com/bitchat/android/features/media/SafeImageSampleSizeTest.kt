package com.bitchat.android.features.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SafeImageSampleSizeTest {
    @Test
    fun rejectsInvalidOrOversizedDimensions() {
        assertNull(safeImageSampleSize(0, 100, 4, 4_096, 1_024, 4_000_000L))
        assertNull(safeImageSampleSize(100, -1, 4, 4_096, 1_024, 4_000_000L))
        assertNull(safeImageSampleSize(4_097, 100, 4, 4_096, 1_024, 4_000_000L))
        assertNull(safeImageSampleSize(100, 16_385, 8, 16_384, 4_096, 48_000_000L))
    }

    @Test
    fun returnsNullWhenByteBudgetCannotHoldOnePixel() {
        assertNull(safeImageSampleSize(10, 10, 8, 4_096, 1_024, 4L))
    }

    @Test
    fun hardCapsWinOverTargetMaxSide() {
        val viewerMaxBytes = 48L * 1024L * 1024L
        assertEquals(4, safeImageSampleSize(5_119, 5_119, 8, 16_384, 4_096, viewerMaxBytes, 2_560))
        assertEquals(4, safeImageSampleSize(1_080, 10_000, 4, 16_384, 4_096, viewerMaxBytes, 2_560))
    }

    @Test
    fun usesCeilingDivisionForOddDimensions() {
        // 1001x1001 at sample=2: floor yields 500x500 (250_000 px, fits), while ceil yields
        // 501x501 (251_001 px > 250_000), so ceiling division must step up to sample=4.
        assertEquals(4, safeImageSampleSize(1_001, 1_001, 1, 4_096, 4_096, 250_000L, 4_096))
    }

    @Test
    fun returnsNullWhenSamplingWouldOverflowInt() {
        assertNull(safeImageSampleSize(Int.MAX_VALUE, 1, 1, Int.MAX_VALUE, 1, 1L, 1))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveMaxBytes() {
        safeImageSampleSize(100, 100, 4, 4_096, 1_024, 0L)
    }
}
