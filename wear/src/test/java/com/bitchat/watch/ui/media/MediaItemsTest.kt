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
}
