package com.bitchat.android.ui.reactions

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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
 * One gesture: press and hold a message, slide to an emoji, let go. The emoji bar itself is drawn
 * by the overlay; here it is a fixed row of slots so only the gesture is under test.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReactionHoldGestureRobolectricTest {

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
    private val chosen = mutableListOf<Int>()
    private val message = BitchatMessage(id = "m1", sender = "alice", content = "hi", timestamp = Date(0))

    /** Slots 40 px apart along a bar spanning y 0..48 px; the message sits well below it. */
    private fun setContent() {
        compose.setContent {
            Box(Modifier.fillMaxSize().trackReactionHold(state)) {
                Box(
                    Modifier
                        .align(Alignment.BottomCenter)
                        .size(200.dp, 60.dp)
                        .testTag("message")
                        .pointerInput(Unit) {
                            detectTapGestures(onLongPress = { state.open(message, alignEnd = false) })
                        }
                )
            }
        }
        compose.waitForIdle()
        state.onSlotChosen = { index ->
            chosen += index
            state.dismiss()
        }
    }

    private fun holdMessage() {
        compose.onNodeWithTag("message").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
            moveBy(Offset(0f, 0.1f))
        }
        compose.waitForIdle()
        // Laid out by the overlay once the picker opens.
        state.slots = ReactionSlots(Rect(0f, 0f, 280f, 48f), List(7) { 20f + it * 40f })
    }

    /** Moves to [target] in root coordinates, the space the slots are described in. */
    private fun slideTo(target: Offset) {
        val node = compose.onNodeWithTag("message").fetchSemanticsNode().positionInRoot
        compose.onNodeWithTag("message").performTouchInput {
            val start = currentPosition()!!
            val end = target - node
            for (step in 1..12) moveTo(start + (end - start) * (step / 12f))
        }
        compose.waitForIdle()
    }

    private fun release() {
        compose.onNodeWithTag("message").performTouchInput { up() }
        compose.waitForIdle()
    }

    @Test
    fun `sliding to an emoji and letting go reacts with it`() {
        setContent()
        holdMessage()
        assertTrue(state.isHolding)

        slideTo(Offset(100f, 24f))
        assertEquals(2, state.hovered)
        release()

        assertEquals(listOf(2), chosen)
        assertNull(state.target)
    }

    @Test
    fun `letting go without moving leaves the bar open to tap`() {
        setContent()
        holdMessage()
        release()

        assertTrue(chosen.isEmpty())
        assertEquals(message, state.target)
        assertFalse(state.isHolding)
    }

    @Test
    fun `reaching the bar and backing away again closes it`() {
        setContent()
        holdMessage()
        slideTo(Offset(100f, 24f))
        slideTo(Offset(100f, 600f))
        assertEquals(-1, state.hovered)
        release()

        assertTrue(chosen.isEmpty())
        assertNull(state.target)
    }
}
