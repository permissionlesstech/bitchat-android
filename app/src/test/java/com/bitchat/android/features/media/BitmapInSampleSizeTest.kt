package com.bitchat.android.features.media

import org.junit.Assert.assertEquals
import org.junit.Test

class BitmapInSampleSizeTest {
    @Test
    fun keepsFullResolutionWhenTheBitmapAlreadyFits() {
        assertEquals(1, ImageUtils.bitmapInSampleSize(800, 600, 1080, 1080))
    }

    @Test
    fun subsamplesUntilBothSidesFitTheRequest() {
        assertEquals(4, ImageUtils.bitmapInSampleSize(8000, 6000, 1080, 1080))
    }

    @Test
    fun doesNotSubsampleWhenTheRequestIsUnset() {
        assertEquals(1, ImageUtils.bitmapInSampleSize(4000, 3000, 0, 1080))
    }
}
