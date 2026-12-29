package com.bitchat.android.features.media

import android.graphics.Bitmap
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock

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
    fun panoramaRequestUsesCardWidthAndThePhotoAspect() {
        assertEquals(900 to 253, ImageUtils.chatThumbnailRequest(3840, 1080, 900))
    }

    @Test
    fun doesNotSubsampleWhenTheRequestIsUnset() {
        assertEquals(1, ImageUtils.bitmapInSampleSize(4000, 3000, 0, 1080))
    }

    @Test
    fun thumbnailCacheEvictsLeastRecentlyUsedEntriesWithinByteBound() {
        val cache = ImageUtils.ChatThumbnailCache(maxBytes = 100)
        val first = mock<Bitmap> {
            on { allocationByteCount } doReturn 60
            on { isRecycled } doReturn false
        }
        val second = mock<Bitmap> {
            on { allocationByteCount } doReturn 60
            on { isRecycled } doReturn false
        }
        val key1 = ImageUtils.ThumbnailCacheKey("img_1.jpg", 900, 0)
        val key2 = ImageUtils.ThumbnailCacheKey("img_2.jpg", 900, 0)

        cache.put(key1, first)
        assertSame(first, cache.get(key1))

        cache.put(key2, second)
        assertNull("older entry should be evicted once cache exceeds maxBytes", cache.get(key1))
        assertSame(second, cache.get(key2))
    }

    @Test
    fun thumbnailCacheDropsRecycledBitmaps() {
        var recycled = false
        val bitmap = mock<Bitmap> {
            on { allocationByteCount } doReturn 32
            on { isRecycled }.thenAnswer { recycled }
        }
        val cache = ImageUtils.ChatThumbnailCache(maxBytes = 128)
        val key = ImageUtils.ThumbnailCacheKey("img_recycled.jpg", 600, 0)

        cache.put(key, bitmap)
        assertSame(bitmap, cache.get(key))

        recycled = true
        assertNull(cache.get(key))
    }

    @Test
    fun decodeChatThumbnailReturnsNullForBlankOrInvalidInputs() {
        assertNull(ImageUtils.decodeChatThumbnail("", 900))
        assertNull(ImageUtils.decodeChatThumbnail("   ", 900))
        assertNull(ImageUtils.decodeChatThumbnail("nonexistent.jpg", 0))
    }
}
