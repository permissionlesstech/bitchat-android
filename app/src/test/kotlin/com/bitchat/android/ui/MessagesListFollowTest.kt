package com.bitchat.android.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.unit.dp
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.reactions.ReactionPickerState
import java.util.Date
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The message list follows new arrivals while the reader is at the latest message.
 *
 * Public, channel and geohash timelines are capped, so once one is full every arrival evicts the
 * oldest message and the list size stays constant. Following must not depend on the size changing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MessagesListFollowTest {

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

    private val meshService = mock<MeshService> { on { myPeerID } doReturn "0000000000000000" }
    private var messages by mutableStateOf(List(TimelineSize) { msg(it) })
    private var scrolledUp: Boolean? = null

    private fun setContent(reactionPicker: ReactionPickerState? = null) {
        compose.setContent {
            MessagesList(
                timeline = messages,
                currentUserNickname = "me",
                meshService = meshService,
                modifier = Modifier.size(360.dp, 640.dp),
                conversationKey = "geo:test",
                onScrolledUpChanged = { scrolledUp = it },
                reactionPicker = reactionPicker,
            )
        }
        compose.waitForIdle()
    }

    /** Mirrors the timeline retention cap: the oldest message makes room for the new one. */
    private fun arriveAtCapacity(count: Int, startIndex: Int = TimelineSize) {
        repeat(count) {
            messages = messages.drop(1) + msg(startIndex + it)
            compose.waitForIdle()
        }
    }

    @Test
    fun `a full timeline keeps following arrivals that evict the oldest message`() {
        setContent()

        arriveAtCapacity(10)

        assertFalse("following stopped once the size stopped changing", scrolledUp ?: false)
        compose.onNodeWithText(body(TimelineSize + 9), substring = true).assertIsDisplayed()
    }

    @Test
    fun `a full timeline does not pull a reader back down after they scroll away`() {
        setContent()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(TimelineSize - 1)
        compose.waitForIdle()

        arriveAtCapacity(3)

        assertTrue("reader was yanked back to the latest message", scrolledUp ?: false)
    }

    @Test
    fun `a multi-message burst flood keeps following when the reader is at the latest message`() {
        setContent()

        // More than 3 messages arrive in a single state update, shifting the anchored item past
        // the isAtLatest threshold before scrollToItem(0) catches up.
        val burstSize = 6
        messages = messages.drop(burstSize) + List(burstSize) { msg(TimelineSize + it) }
        compose.waitForIdle()

        assertFalse("burst flood cleared sticky follow", scrolledUp ?: false)
        compose.onNodeWithText(body(TimelineSize + burstSize - 1), substring = true).assertIsDisplayed()

        // Follow must remain armed for subsequent arrivals too.
        arriveAtCapacity(2, startIndex = TimelineSize + burstSize)
        assertFalse("follow did not stay armed after burst", scrolledUp ?: false)
        compose.onNodeWithText(body(TimelineSize + burstSize + 1), substring = true).assertIsDisplayed()
    }

    @Test
    fun `a multi-message burst flood keeps following when layout precedes scroll catch-up`() {
        val reactionPicker = ReactionPickerState()
        setContent(reactionPicker = reactionPicker)

        // Hold scrollToItem(0) while the burst lays out so firstVisibleIndex deterministically
        // shifts past the isAtLatest <= 2 threshold before the auto-scroll catches up.
        reactionPicker.open(messages.last(), alignEnd = false)
        compose.waitForIdle()

        val burstSize = 6
        messages = messages.drop(burstSize) + List(burstSize) { msg(TimelineSize + it) }
        compose.waitForIdle()

        assertFalse("data prepend falsely flagged the reader as scrolled up", scrolledUp ?: false)

        reactionPicker.dismiss()
        compose.waitForIdle()

        assertFalse("burst flood cleared sticky follow", scrolledUp ?: false)
        compose.onNodeWithText(body(TimelineSize + burstSize - 1), substring = true).assertIsDisplayed()

        // Follow must remain armed for subsequent arrivals too.
        arriveAtCapacity(2, startIndex = TimelineSize + burstSize)
        assertFalse("follow did not stay armed after burst", scrolledUp ?: false)
        compose.onNodeWithText(body(TimelineSize + burstSize + 1), substring = true).assertIsDisplayed()
    }

    @Test
    fun `scrolling away after a multi-message burst still pauses following`() {
        setContent()

        val burstSize = 6
        messages = messages + List(burstSize) { msg(TimelineSize + it) }
        compose.waitForIdle()

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(messages.lastIndex)
        compose.waitForIdle()

        val secondBurst = 5
        messages = messages + List(secondBurst) { msg(TimelineSize + burstSize + it) }
        compose.waitForIdle()

        assertTrue("reader was pulled back down after scrolling away", scrolledUp ?: false)
    }

    private fun msg(index: Int) = BitchatMessage(
        id = "m$index",
        sender = "alice",
        content = body(index),
        timestamp = Date(index * 1_000L),
    )

    private fun body(index: Int) = "synthetic message $index"

    private companion object {
        const val TimelineSize = 40
    }
}
