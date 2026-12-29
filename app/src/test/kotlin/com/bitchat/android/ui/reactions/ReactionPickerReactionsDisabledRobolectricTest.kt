package com.bitchat.android.ui.reactions

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import java.util.Date
import org.junit.Assert.assertNull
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

/**
 * Chats whose other side cannot receive reactions keep the message menu but lose the emoji bar.
 * JVM tests have no app string resources, so the bar, which loads its labels, is only checked absent.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReactionPickerReactionsDisabledRobolectricTest {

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

    private val state = ReactionPickerState()
    private val reacted = mutableListOf<String>()
    private val message = BitchatMessage(
        id = "m1",
        sender = "alice",
        content = "hi",
        timestamp = Date(0),
        isPrivate = true,
    )
    private val firstEmoji = MessageReactionCodec.QUICK_REACTIONS.first()

    private fun openPicker(reactionsEnabled: Boolean) {
        // The open bar keeps requesting frames under Robolectric, so the clock is stepped by hand.
        compose.mainClock.autoAdvance = false
        state.open(message, alignEnd = false)
        state.rowBounds = Rect(0f, 400f, 300f, 460f)
        compose.setContent {
            Box(Modifier.fillMaxSize()) {
                ReactionPickerHost(
                    state = state,
                    menuActions = { listOf(PaperMenuAction("Copy", onClick = {})) },
                    onReact = { _, emoji -> reacted += emoji },
                    reactionsEnabled = reactionsEnabled,
                )
            }
        }
        compose.mainClock.advanceTimeBy(1_000)
    }

    @Test
    fun `with reactions off only the menu opens`() {
        openPicker(reactionsEnabled = false)

        compose.onNodeWithText("Copy").assertExists()
        compose.onNodeWithContentDescription("React with $firstEmoji").assertDoesNotExist()
    }

    @Test
    fun `with reactions off a released slot reacts with nothing`() {
        openPicker(reactionsEnabled = false)

        compose.runOnUiThread { state.onSlotChosen(0) }
        compose.mainClock.advanceTimeBy(1_000)

        // The picker's own handler took the choice: it closed, and nothing was sent.
        assertNull(state.target)
        assertTrue(reacted.isEmpty())
    }
}
