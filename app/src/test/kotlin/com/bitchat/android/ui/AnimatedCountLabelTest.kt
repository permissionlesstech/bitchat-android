package com.bitchat.android.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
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
class AnimatedCountLabelTest {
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

    private var count by mutableStateOf(2)
    private var label by mutableStateOf("2 people")

    private fun show() = compose.setContent { AnimatedCountLabel(count = count, text = label) }

    @Test
    fun `a new count shows its label`() {
        show()
        count = 3
        label = "3 people"
        compose.onNodeWithText("3 people").assertExists()
        compose.onNodeWithText("2 people").assertDoesNotExist()
    }

    @Test
    fun `a label that changes under the same count is redrawn`() {
        show()
        label = "2 Personen"
        compose.onNodeWithText("2 Personen").assertExists()
        compose.onNodeWithText("2 people").assertDoesNotExist()
    }

    @Test
    fun `the outgoing label keeps its own text while the new one fades in`() {
        compose.mainClock.autoAdvance = false
        show()
        compose.mainClock.advanceTimeByFrame()
        compose.runOnUiThread {
            count = 3
            label = "3 people"
            Snapshot.sendApplyNotifications()
        }
        repeat(4) { compose.mainClock.advanceTimeByFrame() }
        compose.onNodeWithText("2 people").assertExists()
        compose.onNodeWithText("3 people").assertExists()
    }

    @Test
    fun `returning to an earlier count shows its latest label`() {
        show()
        count = 3
        label = "3 people"
        compose.waitForIdle()
        count = 2
        label = "2 Personen"
        compose.onNodeWithText("2 Personen").assertExists()
    }
}
