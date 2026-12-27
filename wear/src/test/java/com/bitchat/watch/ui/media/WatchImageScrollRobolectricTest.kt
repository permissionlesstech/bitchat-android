package com.bitchat.watch.ui.media

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.material3.AppScaffold
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.watch.ui.ChatScaffold
import com.bitchat.watch.ui.WearMotionRule
import com.bitchat.watch.ui.rememberVoiceNoteController
import com.bitchat.watch.ui.theme.BitchatWearTheme
import java.io.File
import java.io.FileOutputStream
import java.util.Date
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Regression test for Wear portrait photo opening scroll position on a cold cache.
 *
 * Opening a full chat whose newest message is a portrait photo must reserve the portrait aspect
 * ratio on the first frame so the bottom of the thumbnail is never pushed below the 192dp display.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w192dp-h192dp-round-watch-xhdpi",
    instrumentedPackages = ["com.bitchat.watch.ui.media.scroll.sandbox"],
)
class WatchImageScrollRobolectricTest {

    @get:Rule
    val ui = WearMotionRule()

    private var tempImage: File? = null

    @After
    fun tearDown() {
        WatchImageCache.clearForTesting()
        tempImage?.delete()
        tempImage = null
    }

    @Test
    fun `opening chat with cold-cache portrait photo keeps thumbnail inside the 192dp display`() {
        WatchImageCache.clearForTesting()
        val photoFile = File.createTempFile("wear_portrait_test_", ".jpg").also { tempImage = it }
        val bmp = Bitmap.createBitmap(288, 512, Bitmap.Config.ARGB_8888)
        bmp.eraseColor(Color.DKGRAY)
        FileOutputStream(photoFile).use { out ->
            bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
        }
        bmp.recycle()

        val textMessages = List(12) { idx ->
            BitchatMessage(
                id = "msg-$idx",
                sender = "alice",
                content = "message ${idx + 1}",
                timestamp = Date(1_000L * (idx + 1)),
                senderPeerID = "aaaaaaaaaaaaaaaa",
            )
        }
        val portraitMessage = BitchatMessage(
            id = "msg-portrait",
            sender = "alice",
            content = photoFile.absolutePath,
            type = BitchatMessageType.Image,
            timestamp = Date(13_000L),
            senderPeerID = "aaaaaaaaaaaaaaaa",
        )
        val timeline = textMessages + portraitMessage

        ui.show {
            CompositionLocalProvider(LocalReduceMotion provides true) {
                BitchatWearTheme {
                    AppScaffold {
                        ChatScaffold(
                            timeline = timeline,
                            myPeerID = "me",
                            emptyText = "No messages yet",
                            voice = rememberVoiceNoteController({ mock() }, {}),
                            onOpenImage = {},
                            header = {},
                            actionBar = {},
                        )
                    }
                }
            }
        }

        // Allow async Dispatchers.IO decode to finish and recompose
        var bounds = ui.boundsOf("image")
        var attempts = 0
        while (bounds == null && attempts < 25) {
            Thread.sleep(20)
            ui.frames(4)
            bounds = ui.boundsOf("image")
            attempts++
        }

        assertNotNull("Decoded portrait thumbnail should be rendered", bounds)
        val displayHeightPx = 384f // 192dp at xhdpi (2x)
        assertTrue(
            "Portrait thumbnail bottom (${bounds!!.bottom}px) must stay inside display (${displayHeightPx}px)",
            bounds.bottom <= displayHeightPx
        )
    }
}
