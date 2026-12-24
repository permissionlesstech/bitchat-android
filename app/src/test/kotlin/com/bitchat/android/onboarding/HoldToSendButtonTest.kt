package com.bitchat.android.onboarding

import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.bitchat.android.ui.theme.ChatUiMode
import com.bitchat.android.ui.theme.paperPaletteFor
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

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HoldToSendButtonTest {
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

    private var sent = 0

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = "send"
        }
    }

    private fun setContent(enabled: Boolean = true) {
        compose.setContent {
            CompositionLocalProvider(LocalResources provides labelResources()) {
                HoldToSendButton(enabled = enabled, onHoldChange = {}, onSend = { sent++ })
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun button() = compose.onNodeWithContentDescription("send")

    private fun hold(millis: Long) {
        button().performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(millis)
        button().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun `only a full hold sends`() {
        setContent()
        hold(100)
        hold(FIRST_HOP_HOLD_MS - 100)
        assertEquals(0, sent)
        hold(FIRST_HOP_HOLD_MS + 100)
        assertEquals(1, sent)
    }

    @Test
    fun `a tap does not send with animations turned off`() {
        animationScale = 0f
        setContent()
        hold(100)
        assertEquals(0, sent)
        hold(FIRST_HOP_HOLD_MS + 100)
        assertEquals(1, sent)
    }

    @Test
    fun `a screen reader sends with one press`() {
        setContent()
        button().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(1, sent)
    }

    @Test
    fun `nothing is sent twice`() {
        setContent(enabled = false)
        hold(FIRST_HOP_HOLD_MS + 100)
        button().performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(0, sent)
    }

    @Test
    fun `accessibility services hear when it cannot be pressed`() {
        setContent(enabled = false)
        button().assertIsNotEnabled()
    }

    @Test
    fun `the label stays readable on the filled part in every theme`() {
        fun contrast(a: Color, b: Color): Float {
            val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
            return (light + 0.05f) / (dark + 0.05f)
        }
        ChatUiMode.entries.forEach { mode ->
            listOf(false, true).forEach { dark ->
                val palette = paperPaletteFor(dark, mode)
                val filled = palette.actionHoldFill.compositeOver(palette.action)
                assertTrue("$mode dark=$dark label", contrast(filled, palette.onAction) >= 4.5f)
                assertTrue("$mode dark=$dark fill", contrast(filled, palette.action) >= 1.3f)
            }
        }
    }
}
