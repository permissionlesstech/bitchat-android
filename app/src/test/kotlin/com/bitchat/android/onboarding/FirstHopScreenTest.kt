package com.bitchat.android.onboarding

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.bitchat.android.R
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FirstHopScreenTest {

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

    private val finished = mutableListOf<Boolean>()

    /** Local JVM tests do not package app resources, so a label is the number of its resource. */
    private fun label(id: Int) = "label $id"

    private fun setContent() {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        val resources = object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = label(id)
        }
        compose.setContent {
            // Material asks the context for its labels.
            val activity = LocalContext.current
            val context = object : ContextWrapper(activity) {
                override fun getResources() = resources
            }
            CompositionLocalProvider(LocalContext provides context, LocalResources provides resources) {
                FirstHopScreen(onFinish = { _, turnOnNearby -> finished += turnOnNearby })
            }
        }
        compose.waitForIdle()
    }

    private fun send() = compose.onNodeWithContentDescription(label(R.string.first_hop_send_action))

    @Test
    fun wordsUnderTheHeadlineChangeInOneNodeThatAScreenReaderFollows() {
        setContent()
        compose.mainClock.autoAdvance = false
        send().performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(100)
        send().performTouchInput { up() }
        compose.mainClock.advanceTimeBy(50)
        compose.onAllNodesWithText(label(R.string.first_hop_send_keep_holding)).assertCountEquals(1)
        compose.onAllNodesWithText(label(R.string.first_hop_send_body)).assertCountEquals(0)
    }

    @Test
    fun skipLeavesTheLastStepOverTimeAndTheMainButtonStaysInPlace() {
        setContent()
        send().performSemanticsAction(SemanticsActions.OnClick)
        compose.waitForIdle()
        send().assertDoesNotExist()
        compose.onNodeWithText(label(R.string.first_hop_next)).performClick()
        compose.waitForIdle()

        val next = label(R.string.first_hop_name_action)
        val mainTop = compose.onNodeWithText(next).getUnclippedBoundsInRoot().top.value
        compose.mainClock.autoAdvance = false
        compose.onNodeWithText(next).performClick()
        val skips = (0 until 30).map {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodesWithText(label(R.string.skip)).fetchSemanticsNodes().size
        }
        assertTrue("fades: $skips", skips.take(5).all { it == 1 })
        assertEquals("gone: $skips", 0, skips.last())
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        val live = compose.onNodeWithText(label(R.string.first_hop_live_action))
        assertEquals(mainTop, live.getUnclippedBoundsInRoot().top.value, 1f)
        live.performClick()
        assertEquals(listOf(true), finished)
    }
}
