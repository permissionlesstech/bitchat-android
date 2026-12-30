package com.bitchat.android.ui

import com.bitchat.android.ui.message.MessagesList
import com.bitchat.android.ui.message.arrivals
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalResources
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.ui.media.VoiceNotePlayback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.geometry.Offset
import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasText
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
    private var unseen = 0

    private var forceScroll by mutableStateOf(false)
    private var conversation by mutableStateOf("geo:test")
    private val replies = mutableListOf<String>()

    private fun setContent(reactionPicker: ReactionPickerState? = null) {
        compose.setContent {
            CompositionLocalProvider(LocalResources provides EnglishResources(RuntimeEnvironment.getApplication().resources)) {
                MessagesList(
                    timeline = messages,
                    currentUserNickname = "me",
                    meshService = meshService,
                    modifier = Modifier.size(360.dp, 640.dp),
                    conversationKey = conversation,
                    onScrolledUpChanged = { scrolledUp = it },
                    onUnseenCountChanged = { unseen = it },
                    reactionPicker = reactionPicker,
                    forceScrollToBottom = forceScroll,
                    onReply = { replies += it.id },
                )
            }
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
    fun `what arrives while the reader is further up is counted until they come back`() {
        setContent()
        arriveAtCapacity(2)
        assertEquals("the reader saw these arrive", 0, unseen)

        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(TimelineSize - 1)
        compose.waitForIdle()
        assertEquals("messages read before are not news", 0, unseen)

        arriveAtCapacity(3, startIndex = TimelineSize + 2)
        assertEquals(3, unseen)

        forceScroll = !forceScroll
        compose.waitForIdle()
        assertEquals(0, unseen)
    }

    @Test
    fun `nothing counts as new because the newest message was removed`() {
        setContent()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(TimelineSize - 1)
        compose.waitForIdle()

        // As when its sender is blocked.
        messages = messages.dropLast(2)
        compose.waitForIdle()
        assertEquals(0, unseen)

        messages = messages + msg(TimelineSize)
        compose.waitForIdle()
        assertEquals(1, unseen)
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

    @Test
    fun `an arrival pushes the conversation up from where it stood`() {
        setContent()
        val lastBefore = top(TimelineSize - 1)

        compose.mainClock.autoAdvance = false
        messages = messages + msg(TimelineSize)
        // The new message has been laid out. Nothing may have jumped yet.
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        val lastAtStart = top(TimelineSize - 1)
        assertTrue("the conversation jumped by ${lastBefore - lastAtStart}", lastBefore - lastAtStart < 12f)

        // Then both move together: the new message stays right below the one before it.
        val start = top(TimelineSize - 1)
        compose.mainClock.advanceTimeBy(64)
        assertTrue("the conversation did not move", top(TimelineSize - 1) < start)

        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals("the new message ends where the last one was", lastBefore, top(TimelineSize), 1f)
        assertTrue(top(TimelineSize - 1) < lastBefore)
    }

    @Test
    fun `dragging a message to the left replies to it`() {
        setContent()
        val message = compose.onNodeWithText(body(TimelineSize - 1), substring = true)

        message.performTouchInput { swipeLeft(startX = centerX, endX = centerX - 90.dp.toPx()) }
        compose.waitForIdle()
        assertEquals(listOf("m${TimelineSize - 1}"), replies)

        // Not far enough, or the other way.
        message.performTouchInput { swipeLeft(startX = centerX, endX = centerX - 40.dp.toPx()) }
        message.performTouchInput { swipeRight(startX = centerX, endX = centerX + 90.dp.toPx()) }
        compose.waitForIdle()
        assertEquals(1, replies.size)
    }

    @Test
    fun `scrolling the conversation starts no reply`() {
        setContent()
        compose.onNodeWithText(body(TimelineSize - 1), substring = true).performTouchInput {
            swipe(start = center, end = center + Offset(-90.dp.toPx(), 200.dp.toPx()))
        }
        compose.waitForIdle()
        assertTrue(replies.isEmpty())
    }

    @Test
    fun `sending from far up comes back to the newest message`() {
        setContent()
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(TimelineSize - 1)
        compose.waitForIdle()

        messages = messages + msg(TimelineSize)
        forceScroll = !forceScroll
        compose.waitForIdle()

        compose.onNodeWithText(body(TimelineSize), substring = true).assertIsDisplayed()
        assertFalse(scrolledUp ?: true)
    }

    @Test
    fun `sending while reading a little further up glides to the message without a stop`() {
        // The newest message is far taller than the rest, so once out of view its height cannot be
        // guessed from the rows on screen.
        val tall = msg(TimelineSize).copy(content = List(10) { "line $it" }.joinToString("\n"))
        messages = messages + tall
        setContent()
        compose.onNode(hasScrollToIndexAction()).performTouchInput {
            swipe(Offset(centerX, 100f), Offset(centerX, 100f + 400.dp.toPx()), durationMillis = 2_000)
        }
        compose.waitForIdle()
        compose.onNodeWithText("line 0", substring = true).assertDoesNotExist()

        compose.mainClock.autoAdvance = false
        messages = messages + msg(TimelineSize + 1)
        forceScroll = !forceScroll
        val tops = List(90) {
            compose.mainClock.advanceTimeByFrame()
            visibleTops()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        compose.onNodeWithText(body(TimelineSize + 1), substring = true).assertIsDisplayed()
        // Rows come and go on the way, and those that left stand still until they are dropped.
        val steps = tops.zipWithNext { before, after ->
            before.keys.filter { it in after }.maxOf { before.getValue(it) - after.getValue(it) }
        }
        val moving = steps.dropWhile { it < 2f }.dropLastWhile { it < 2f }
        assertTrue("never moved: $steps", moving.isNotEmpty())
        assertTrue("stopped on the way: $steps", moving.all { it >= 1f })
    }

    @Test
    fun `another message by the same sender raises the ones before it without sinking back`() {
        setContent()
        val before = visibleTops()
        val last = body(TimelineSize - 1)

        compose.mainClock.autoAdvance = false
        messages = messages + msg(TimelineSize)
        val frames = List(60) {
            compose.mainClock.advanceTimeByFrame()
            visibleTops()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()

        // The time label under the last message moves on to the new one, and that room closes as
        // part of the same movement.
        val path = frames.map { it.getValue(last) }
        val previous = frames.map { it.getValue(body(TimelineSize - 2)) }
        val sunk = (listOf(before.getValue(last)) + path).zipWithNext { a, b -> b - a }.max()
        assertTrue("sank back by $sunk: $path", sunk <= 1f)
        val gaps = path.zip(previous) { a, b -> a - b }
        assertTrue("the two drifted apart: $gaps", gaps.max() - gaps.min() <= 2f)
        assertTrue(path.last() < path.first())
    }

    /** By row, in dp and including those partly out of view. */
    private fun visibleTops(): Map<String, Float> =
        compose.onAllNodes(hasText("synthetic message", substring = true) or hasText("line 0", substring = true))
            .fetchSemanticsNodes()
            .associate { it.config[SemanticsProperties.Text].joinToString() to it.positionInRoot.y }

    private fun top(index: Int): Float =
        compose.onNodeWithText(body(index), substring = true).getUnclippedBoundsInRoot().top.value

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

    /** A playback that never touches the phone's speaker. */
    private fun silentPlayback() = VoiceNotePlayback(
        scope = CoroutineScope(Dispatchers.Unconfined),
        speaker = { {} },
        open = { awaitCancellation() },
    ).also(VoiceNotePlayback::setInstanceForTest)

    private fun withVoiceNote(test: (VoiceNotePlayback, String) -> Unit) {
        val playback = silentPlayback()
        try {
            val path = "/synthetic/note.m4a"
            messages = messages + msg(TimelineSize).copy(content = path, type = BitchatMessageType.Audio)
            setContent()
            playback.play(path)
            compose.waitForIdle()
            test(playback, path)
        } finally {
            VoiceNotePlayback.setInstanceForTest(null)
        }
    }

    @Test
    fun `a voice note keeps playing while its message is scrolled away`() = withVoiceNote { playback, path ->
        compose.onNode(hasScrollToIndexAction()).performScrollToIndex(TimelineSize - 1)
        compose.waitForIdle()

        assertEquals(path, playback.playing)
    }

    @Test
    fun `a voice note stops when its conversation is left`() = withVoiceNote { playback, _ ->
        conversation = "geo:other"
        compose.waitForIdle()

        assertEquals(null, playback.playing)
    }

    @Test
    fun `a voice note stops when its message is gone`() = withVoiceNote { playback, _ ->
        messages = messages.dropLast(1)
        compose.waitForIdle()

        assertEquals(null, playback.playing)
    }
}
