package com.bitchat.android.ui.media

import com.bitchat.android.ui.media.capture.CameraSession
import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class AmbientBackdropTest {
    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(compose)

    private fun snapshot(gray: Int) = Bitmap.createBitmap(
        IntArray(12 * 16) { (0xFF shl 24) or (gray shl 16) or (gray shl 8) or gray }, 12, 16, Bitmap.Config.ARGB_8888
    ).asImageBitmap()

    @Test
    fun `the backdrop holds still while the scene does`() {
        val session = CameraSession()
        lateinit var view: View
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            AmbientBackdrop(session, Modifier.size(120.dp, 160.dp))
        }
        val picture = Bitmap.createBitmap(120, 160, Bitmap.Config.ARGB_8888)
        fun brightness(): Int {
            compose.runOnUiThread { view.draw(Canvas(picture)) }
            return picture.getPixel(60, 80) and 0xFF
        }

        val seen = mutableListOf<Int>()
        // The camera takes a snapshot at most every 300 ms.
        repeat(300) { frame ->
            if (frame % 18 == 0) compose.runOnUiThread { session.ambient.value = snapshot(200) }
            compose.mainClock.advanceTimeByFrame()
            // Leave out the first second, in which it comes out of the black.
            if (frame >= 60) seen += brightness()
        }

        assertTrue("Nothing was drawn: $seen", seen.min() > 50)
        assertTrue("Brightness went from ${seen.min()} to ${seen.max()}", seen.max() - seen.min() <= 2)
    }
}
