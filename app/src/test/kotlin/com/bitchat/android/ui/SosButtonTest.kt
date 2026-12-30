package com.bitchat.android.ui

import com.bitchat.android.ui.crew.SOS_HOLD_MS
import com.bitchat.android.ui.crew.SosButton
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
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

/** SOS goes out after a real hold only, whatever the system's animation speed. 0 is "off". */
@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SosButtonTest {
    private var animationScale = 1f

    private val compose = createComposeRule(
        effectContext = object : MotionDurationScale {
            override val scaleFactor get() = animationScale
        }
    )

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

    private val events = mutableListOf<String>()

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = "sos"
        }
    }

    private fun setContent() {
        compose.setContent {
            CompositionLocalProvider(LocalResources provides labelResources()) {
                SosButton(onHeld = { events += "sent" }, onAccessibilityClick = { events += "asked" })
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun button() = compose.onNodeWithContentDescription("sos")

    private fun hold(millis: Long) {
        button().performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(millis)
        button().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(5_000)
    }

    @Test
    fun `a tap or a short hold does not send`() {
        setContent()
        hold(100)
        repeat(3) { hold(SOS_HOLD_MS - 100L) }
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `a full hold sends once`() {
        setContent()
        hold(SOS_HOLD_MS + 100L)
        assertEquals(listOf("sent"), events)
    }

    @Test
    fun `a tap does not send with animations turned off`() {
        animationScale = 0f
        setContent()
        hold(100)
        hold(SOS_HOLD_MS - 100L)
        assertEquals(emptyList<String>(), events)
        hold(SOS_HOLD_MS + 100L)
        assertEquals(listOf("sent"), events)
    }

    @Test
    fun `slow animations do not make the hold longer`() {
        animationScale = 5f
        setContent()
        hold(SOS_HOLD_MS + 100L)
        assertEquals(listOf("sent"), events)
    }

    @Test
    fun `a screen reader asks first`() {
        setContent()
        button().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("asked"), events)
    }
}
