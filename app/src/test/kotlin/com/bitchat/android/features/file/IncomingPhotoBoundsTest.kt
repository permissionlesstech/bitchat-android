package com.bitchat.android.features.file

import android.app.Application
import android.graphics.Bitmap
import com.bitchat.android.features.media.ImageBounds
import com.bitchat.android.features.media.ImageBoundsCache
import com.bitchat.android.model.BitchatFilePacket
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A received photo must have its shape before its message is shown, or the card resizes on screen. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class IncomingPhotoBoundsTest {
    private val context = RuntimeEnvironment.getApplication()

    private fun save(content: ByteArray): String = FileUtils.saveIncomingFile(
        context, BitchatFilePacket("synthetic.png", content.size.toLong(), "image/png", content)
    )

    @Test
    fun `a saved photo has known dimensions until media is cleared`() {
        val photo = ByteArrayOutputStream().also {
            Bitmap.createBitmap(40, 30, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
        }.toByteArray()

        val path = save(photo)
        assertEquals(ImageBounds(40, 30), ImageBoundsCache.get(path))

        FileUtils.clearAllMedia(context)
        assertNull(ImageBoundsCache.get(path))
    }

    @Test
    fun `a broken photo is saved without dimensions`() {
        assertNull(ImageBoundsCache.get(save(ByteArray(64))))
    }
}
