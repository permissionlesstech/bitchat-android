package com.bitchat.android.ui.walkie

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import kotlinx.coroutines.flow.MutableStateFlow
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WalkieKeyGestureTest {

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

    private val releases = mutableListOf<Boolean>()

    private fun setContent() {
        releases.clear()
        compose.setContent {
            WalkieKey(
                mode = KeyMode.ON_AIR,
                accent = Color.Green,
                level = MutableStateFlow(0f),
                progress = { 0f },
                start = KeyReadout("", ""),
                end = KeyReadout("", ""),
                hint = "HOLD TO TALK",
                sentPulse = { 1f },
                shakeOffset = { 0f },
                colors = WalkieDeckColors.Dark,
                haptics = rememberWalkieHaptics(),
                a11yLabel = "Hold to talk",
                a11yOnAir = "On air",
                a11yTalk = "Talk",
                a11ySend = "Send",
                onPress = { true },
                onCancelArmedChange = {},
                onRelease = { cancel -> releases += cancel },
                modifier = Modifier.testTag("walkie_key")
            )
        }
        compose.waitForIdle()
    }

    @Test
    fun `lifting the finger cleanly releases to send`() {
        setContent()
        compose.onNodeWithTag("walkie_key").performTouchInput {
            down(center)
            advanceEventTime(200)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf(false), releases)
    }

    @Test
    fun `cancelling the touch mid-hold releases as canceled instead of sending`() {
        setContent()
        compose.onNodeWithTag("walkie_key").performTouchInput {
            down(center)
            advanceEventTime(200)
            cancel()
        }
        compose.waitForIdle()
        assertEquals(listOf(true), releases)
    }
}
