package com.bitchat.android.ui.media

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.pinch
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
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

/** The first touch counts: nothing touched these photos before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhotoZoomGestureTest {

    // Version 2, in which coroutines wait for their turn, as they do on a phone.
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

    private val zoom = PhotoZoom(Size(300f, 300f))

    private fun showPhoto() = compose.setContent {
        Box(Modifier.size(300.dp).testTag("photo").zoomable(zoom))
    }

    @Test
    fun `the first pinch zooms a photo that was just opened`() {
        showPhoto()

        compose.onNodeWithTag("photo").performTouchInput {
            pinch(
                start0 = center - Offset(20f, 0f),
                end0 = center - Offset(60f, 0f),
                start1 = center + Offset(20f, 0f),
                end1 = center + Offset(60f, 0f)
            )
        }

        compose.runOnIdle { assertTrue("scale ${zoom.scale}", zoom.scale > 1.5f) }
    }

    @Test
    fun `the first double tap zooms a photo that was just opened`() {
        showPhoto()

        compose.onNodeWithTag("photo").performTouchInput { doubleClick() }

        compose.runOnIdle { assertEquals(DOUBLE_TAP_ZOOM, zoom.scale) }
    }
}
