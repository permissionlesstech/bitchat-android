package com.bitchat.watch.ui.media

import org.junit.Assert.assertEquals
import org.junit.Test

class MediaItemsTest {

    @Test
    fun `clampWatchImageAspect clamps extreme aspect ratios and falls back on invalid bounds`() {
        assertEquals(4f / 3f, clampWatchImageAspect(0, 0), 0.0001f)
        assertEquals(4f / 3f, clampWatchImageAspect(-10, 100), 0.0001f)
        assertEquals(0.6f, clampWatchImageAspect(100, 1000), 0.0001f)
        assertEquals(1.8f, clampWatchImageAspect(1000, 100), 0.0001f)
        assertEquals(1.5f, clampWatchImageAspect(600, 400), 0.0001f)
    }

    @Test
    fun `computeWatchSampleSize preserves sharpness across portrait, high-res, and panoramic photos`() {
        // 288x512 drawn at 240x400 (2x density): must stay full-res (sampleSize=1)
        assertEquals(1, computeWatchSampleSize(srcWidth = 288, srcHeight = 512, reqWidthPx = 240, reqHeightPx = 400))
        // 1080x1920 drawn at 240x400: 1080/4=270 >= 240 and 1920/4=480 >= 400 -> sampleSize=4
        assertEquals(4, computeWatchSampleSize(srcWidth = 1080, srcHeight = 1920, reqWidthPx = 240, reqHeightPx = 400))
        // 1000x100 panorama drawn at 240x133: height already < reqHeight -> must not downsample
        assertEquals(1, computeWatchSampleSize(srcWidth = 1000, srcHeight = 100, reqWidthPx = 240, reqHeightPx = 133))
    }
}
