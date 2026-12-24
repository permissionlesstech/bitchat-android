package com.bitchat.android.ui

import com.bitchat.android.R
import androidx.compose.ui.platform.LocalResources
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Composable
import android.content.res.Resources
import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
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

/** The one composer of every chat, given nothing but who can be mentioned in it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatInputSectionTest {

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

    private var text by mutableStateOf(TextFieldValue(""))
    private var showMediaButtons = false

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence =
                if (id == R.string.mention_suggestion_at) "@%1\$s" else "label"
        }
    }

    @Composable
    private fun Composer() {
        CompositionLocalProvider(LocalResources provides labelResources()) {
            Box(Modifier.size(360.dp, 640.dp)) {
                ChatInputSection(
                    messageText = text,
                    onMessageTextChange = { text = it },
                    onSend = {},
                    onSendVoiceNote = { _, _, _ -> },
                    commandContext = CommandContext(isPrivate = true),
                    mentionCandidates = { listOf("alice", "bob") },
                    selectedPrivatePeer = "synthetic-peer",
                    currentChannel = null,
                    nickname = "me",
                    colorScheme = MaterialTheme.colorScheme,
                    showMediaButtons = showMediaButtons
                )
            }
        }
    }

    private fun setContent() = compose.setContent { Composer() }

    private fun type(value: String) = compose.onNode(hasSetTextAction()).performTextInput(value)

    @Test
    fun `typing an at sign offers people and a tap completes the name`() {
        setContent()
        type("hi @")
        compose.onNodeWithText("@alice").assertIsDisplayed()
        compose.onNodeWithText("@bob").assertIsDisplayed()

        type("b")
        compose.waitForIdle()
        compose.onAllNodesWithText("@alice").fetchSemanticsNodes().let { assertEquals(0, it.size) }
        compose.onNodeWithText("@bob").performClick()
        compose.runOnIdle {
            assertEquals("hi @bob ", text.text)
            assertEquals(TextRange(8), text.selection)
        }
    }

    @Test
    fun `a draft put back into the field opens no suggestions`() {
        text = TextFieldValue("hi @a", TextRange(5))
        setContent()
        compose.onNodeWithText("@alice").assertDoesNotExist()
    }

    @Test
    fun `a name that is still closing cannot refill a cleared field`() {
        setContent()
        type("@a")
        val row = compose.onNodeWithText("@alice")
        row.assertIsDisplayed()

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread {
            text = TextFieldValue("")
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasSetTextAction()).assertTextEquals("")
        val click = row.fetchSemanticsNode().config[SemanticsActions.OnClick].action
        compose.runOnUiThread { click?.invoke() }
        compose.mainClock.autoAdvance = true

        compose.runOnIdle { assertEquals("", text.text) }
        compose.onNodeWithText("@alice").assertDoesNotExist()
    }

    @Test
    fun `the composer buttons are large enough to hit and share no edge`() {
        showMediaButtons = true
        setContent()
        fun buttons() = compose.onAllNodes(hasClickAction() and !hasSetTextAction())
            .fetchSemanticsNodes().map { it.boundsInRoot }.sortedBy { it.left }
        val minimum = with(compose.density) { 48.dp.toPx() }

        type("hi")
        compose.waitForIdle()

        val found = buttons()
        assertEquals(2, found.size)
        found.forEach {
            assertTrue("$it", it.width >= minimum - 1 && it.height >= minimum - 1)
        }
        assertTrue(found[0].right <= found[1].left + 1)
    }
}
