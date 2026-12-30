package com.bitchat.android.ui.chat

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.sheet.headerFade
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The fade reaches past the header, but neither its layout nor its touches do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HeaderFadeTest {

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

    @Test
    fun `a message under the fade can be tapped, one behind the header cannot`() {
        var taps = 0
        compose.setContent {
            Box(Modifier.size(200.dp).testTag("chat")) {
                Box(Modifier.size(200.dp).clickable { taps++ })
                Box(
                    Modifier
                        .testTag("header")
                        .fillMaxWidth()
                        .headerFade(Color.White)
                        .pointerInput(Unit) {}
                        .height(52.dp)
                )
            }
        }
        compose.onNodeWithTag("header").assertHeightIsEqualTo(52.dp)

        compose.onNodeWithTag("chat").performTouchInput { click(Offset(centerX, 26.dp.toPx())) }
        compose.runOnIdle { assertEquals(0, taps) }

        compose.onNodeWithTag("chat").performTouchInput { click(Offset(centerX, 60.dp.toPx())) }
        compose.runOnIdle { assertEquals(1, taps) }
    }
}
