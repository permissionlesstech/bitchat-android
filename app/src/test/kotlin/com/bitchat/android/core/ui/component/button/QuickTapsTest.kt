package com.bitchat.android.core.ui.component.button

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.TouchInjectionScope
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class QuickTapsTest {

    private val compose = createComposeRule()

    // Unit tests run without merged Android resources, so Robolectric does not know the host
    // activity the compose rule launches. Register it before the rule starts.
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

    private val spot = Rect(0f, 0f, 50f, 50f)
    private val onSpot = Offset(20f, 20f)
    private val taps = QuickTaps()
    private var tripleTaps = 0
    private var pageTaps = 0

    @Test
    fun `counts three taps in quick succession on one spot`() {
        assertFalse("nothing was started", taps.continuesAt(onSpot, 0))
        taps.start(spot, nowMs = 1_000)

        assertTrue(taps.continuesAt(onSpot, 1_200))
        assertFalse(taps.add(1_250))
        assertTrue(taps.continuesAt(onSpot, 1_500))
        assertTrue(taps.add(1_540))
        assertFalse("a fourth tap starts nothing", taps.continuesAt(onSpot, 1_600))
    }

    @Test
    fun `a pause or another place ends the count`() {
        taps.start(spot, nowMs = 1_000)

        assertFalse(taps.continuesAt(onSpot, 1_000 + QUICK_TAP_WINDOW_MS + 1))
        assertFalse(taps.continuesAt(Offset(80f, 20f), 1_100))
    }

    @Test
    fun `the page that opened under the finger gets none of the quick taps`() {
        showPage()
        compose.onNodeWithTag(PAGE).performTouchInput {
            taps.start(spot, nowMs = compose.mainClock.currentTime)
            quickTap(onSpot)
            quickTap(onSpot)
        }
        compose.waitForIdle()

        assertEquals(1, tripleTaps)
        assertEquals(0, pageTaps)
    }

    @Test
    fun `any other tap goes to the page`() {
        showPage()
        compose.onNodeWithTag(PAGE).performTouchInput { quickTap(onSpot) }
        compose.onNodeWithTag(PAGE).performTouchInput {
            taps.start(spot, nowMs = compose.mainClock.currentTime)
            quickTap(Offset(200f, 200f))
            advanceEventTime(QUICK_TAP_WINDOW_MS + 100)
            quickTap(onSpot)
        }
        compose.waitForIdle()

        assertEquals(0, tripleTaps)
        assertEquals(3, pageTaps)
    }

    private fun showPage() = compose.setContent {
        Box(Modifier.fillMaxSize().catchQuickTaps(taps) { tripleTaps++ }) {
            Box(Modifier.fillMaxSize().testTag(PAGE).clickable { pageTaps++ })
        }
    }

    private fun TouchInjectionScope.quickTap(position: Offset) {
        advanceEventTime(50)
        click(position)
    }

    private companion object {
        const val PAGE = "page"
    }
}
