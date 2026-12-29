package com.bitchat.android.ui

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealEach
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.ui.reactions.ReactionChips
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

/** What comes, goes or turns into something else moves its neighbours over several frames. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PaperMotionTest {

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

    /** Where the thing below stands on every frame from the [change] until all is still. */
    private fun framesOf(content: @Composable () -> Unit, change: () -> Unit): List<Float> {
        compose.setContent {
            Column(Modifier.width(200.dp)) {
                content()
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        compose.waitForIdle()
        return framesOf(change)
    }

    private fun framesOf(change: () -> Unit): List<Float> {
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(below())
        compose.runOnUiThread(change)
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            frames += below()
        }
        compose.mainClock.autoAdvance = true
        return frames
    }

    private fun below() = compose.onNodeWithTag("below").getUnclippedBoundsInRoot().top.value

    private fun assertGlides(frames: List<Float>, from: Float, to: Float) {
        assertEquals("starts at", from, frames.first(), 1f)
        assertEquals("ends at", to, frames.last(), 1f)
        val largest = frames.zipWithNext { a, b -> kotlin.math.abs(b - a) }.max()
        assertTrue("largest step $largest of ${to - from}: $frames", largest < kotlin.math.abs(to - from) * 0.3f)
    }

    private fun isShown(text: String) = compose.onNodeWithText(text).let {
        runCatching { it.assertExists() }.isSuccess
    }

    @Test
    fun plainIfJumpsInOneFrame() {
        var visible by mutableStateOf(false)
        val frames = framesOf({ if (visible) Box(Modifier.size(100.dp)) }) { visible = true }
        assertEquals(100f, frames.zipWithNext { a, b -> b - a }.max(), 1f)
    }

    @Test
    fun revealMakesRoomOverTime() {
        var visible by mutableStateOf(false)
        assertGlides(framesOf({ PaperReveal(visible) { Box(Modifier.size(100.dp)) } }) { visible = true }, 0f, 100f)
        assertGlides(framesOf { visible = false }, 100f, 0f)
    }

    @Test
    fun buttonTallerThanItsRowMakesRoomBothWays() {
        var visible by mutableStateOf(false)
        val row = @Composable {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(5.dp))
                PaperReveal(visible, style = PaperRevealStyle.Inline) { Box(Modifier.size(50.dp)) }
            }
        }
        assertGlides(framesOf(row) { visible = true }, 5f, 50f)
        assertGlides(framesOf { visible = false }, 50f, 5f)
    }

    @Test
    fun fromTheRightAGlyphOpensAwayFromWhatIsBeforeIt() {
        var visible by mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Row(Modifier.width(200.dp)) {
                    Box(Modifier.size(20.dp).testTag("before"))
                    PaperReveal(visible, style = PaperRevealStyle.Inline) {
                        Box(Modifier.size(40.dp).testTag("glyph"))
                    }
                }
            }
        }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { visible = true }
        repeat(20) {
            compose.mainClock.advanceTimeByFrame()
            val glyph = compose.onNodeWithTag("glyph")
            if (runCatching { glyph.assertExists() }.isSuccess) {
                val before = compose.onNodeWithTag("before").getUnclippedBoundsInRoot().left.value
                assertEquals(before, glyph.getUnclippedBoundsInRoot().right.value, 0.5f)
            }
        }
        compose.onNodeWithTag("glyph").assertExists()
    }

    @Test
    fun barMakesRoomOverTime() {
        var visible by mutableStateOf(false)
        assertGlides(
            framesOf({ PaperReveal(visible, style = PaperRevealStyle.Bar) { Box(Modifier.size(100.dp)) } }) {
                visible = true
            },
            0f,
            100f,
        )
    }

    @Test
    fun leavingValueStaysReadableUntilItHasLeft() {
        var value by mutableStateOf<String?>("alice needs help")
        compose.setContent { PaperReveal(value) { Text(it) } }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { value = null }
        compose.mainClock.advanceTimeBy(60)
        assertTrue(isShown("alice needs help"))
        compose.mainClock.advanceTimeBy(500)
        assertTrue(!isShown("alice needs help"))
    }

    @Test
    fun swapEasesFromOneSizeToTheOther() {
        var isLoaded by mutableStateOf(false)
        val content = @Composable {
            PaperSwap(isLoaded) { Box(Modifier.fillMaxWidth().height(if (it) 140.dp else 40.dp)) }
        }
        assertGlides(framesOf(content) { isLoaded = true }, 40f, 140f)
    }

    @Test
    fun rowsOfAGroupComeGoAndTradePlacesOverTime() {
        var names by mutableStateOf(listOf("alice", "bob", "carol"))
        val content = @Composable {
            PaperRevealEach(names, itemKey = { it }, container = { rows -> Column { rows() } }) {
                Box(Modifier.size(100.dp).testTag(it))
            }
        }
        assertGlides(framesOf(content) { names = listOf("alice", "carol") }, 300f, 200f)
        assertGlides(framesOf { names = listOf("dave", "alice", "carol") }, 200f, 300f)

        fun top(name: String) = compose.onNodeWithTag(name).getUnclippedBoundsInRoot().top.value
        compose.mainClock.autoAdvance = false
        val tops = mutableListOf(top("carol"))
        compose.runOnUiThread { names = listOf("carol", "dave", "alice") }
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            tops += top("carol")
        }
        assertGlides(tops, 200f, 0f)
    }

    @Test
    fun reactionThatWrapsOpensItsLineOverTime() {
        fun reactions(count: Int) = listOf("👍", "❤️", "😂", "🔥", "🎉", "👀").take(count).map {
            MessageReaction(emoji = it, count = 1, isMine = false)
        }
        var shown by mutableStateOf(reactions(4))
        val frames = framesOf({ ReactionChips(reactions = shown, onToggle = {}) }) { shown = reactions(6) }
        assertTrue("wraps: $frames", frames.last() - frames.first() > 20f)
        assertGlides(frames, frames.first(), frames.last())
        val back = framesOf { shown = reactions(4) }
        assertGlides(back, frames.last(), frames.first())
    }

    /** Rows measure themselves at the shown and at the final height there, and must come to rest. */
    @Test
    fun rowInAGroupMakesRoomForItsSecondLineAndComesToRest() {
        var subtitle by mutableStateOf<String?>(null)
        val content = @Composable {
            PaperRevealRows(listOf("alice", "bob"), itemKey = { it }) { PaperRow(title = it, subtitle = subtitle) }
        }
        val frames = framesOf(content) { subtitle = "one\ntwo\nthree" }
        assertTrue("grows: $frames", frames.last() - frames.first() > 20f)
        assertGlides(frames, frames.first(), frames.last())
        val back = framesOf { subtitle = null }
        assertGlides(back, frames.last(), frames.first())
    }

    @Test
    fun buttonChangesItsWidthOverTime() {
        var text by mutableStateOf("Turn on")
        compose.setContent {
            Row {
                PaperButton(text = text, onClick = {})
                Box(Modifier.size(10.dp).testTag("beside"))
            }
        }
        compose.waitForIdle()
        fun beside() = compose.onNodeWithTag("beside").getUnclippedBoundsInRoot().left.value
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(beside())
        compose.runOnUiThread { text = "Open the settings" }
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            frames += beside()
        }
        assertTrue("widens: $frames", frames.last() - frames.first() > 5f)
        assertGlides(frames, frames.first(), frames.last())
    }

    @Test
    fun rowInAGroupShowsItsNewLineWhileItGrows() {
        var subtitle by mutableStateOf<String?>(null)
        compose.setContent {
            Column(Modifier.width(200.dp)) {
                PaperRevealRows(listOf("alice", "bob"), itemKey = { it }) { name ->
                    PaperRow(title = name, subtitle = subtitle.takeIf { name == "alice" })
                }
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        compose.waitForIdle()
        val heights = mutableListOf<Float>()
        framesOf {
            subtitle = "one\ntwo"
        }.also { frames ->
            assertTrue("grows once: $frames", frames.zipWithNext { a, b -> b - a }.all { it >= -0.5f })
            assertEquals("at rest after a standard move: $frames", frames.last(), frames[15], 1f)
        }
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { subtitle = null }
        repeat(30) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread { subtitle = "one\ntwo" }
        repeat(16) {
            compose.mainClock.advanceTimeByFrame()
            val node = compose.onAllNodesWithText("one\ntwo").fetchSemanticsNodes().firstOrNull()
            heights += node?.boundsInRoot?.height ?: 0f
        }
        assertTrue("shown bit by bit: $heights", heights.zipWithNext { a, b -> b - a }.all { it >= -1f })
        assertTrue("there with its room: $heights", heights[8] > heights.last() * 0.3f)
        assertTrue("there in the end: $heights", heights.last() > 30f)
    }

    @Test
    fun easedTextGivesItsOwnSizeWhenOnlyAsked() {
        var text by mutableStateOf("one")
        val frames = framesOf({
            Column(Modifier.width(IntrinsicSize.Max)) { Text(text, Modifier.easedTextHeight()) }
        }) { text = "one\ntwo" }
        assertGlides(frames, frames.first(), frames.first() * 2)
    }

    @Test
    fun whatComesInDoesNotLieOverWhatIsBelowIt() {
        var visible by mutableStateOf(false)
        compose.setContent {
            Column(Modifier.width(200.dp)) {
                PaperReveal(visible) { Box(Modifier.size(100.dp).testTag("block")) }
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        listOf(true, false).forEach { isIn ->
            compose.runOnUiThread { visible = isIn }
            repeat(20) {
                compose.mainClock.advanceTimeByFrame()
                val block = compose.onAllNodesWithTag("block").fetchSemanticsNodes().firstOrNull() ?: return@repeat
                val over = with(block.layoutInfo.density) { block.boundsInRoot.bottom.toDp().value } - below()
                assertTrue("$over dp over what is below", block.boundsInRoot.isEmpty || over <= 12.5f)
            }
        }
    }

    @Test
    fun rowsThatLeaveOneAfterTheOtherKeepTheirPlaces() {
        var names by mutableStateOf(listOf("alice", "bob", "carol"))
        compose.setContent {
            Column(Modifier.width(200.dp)) {
                PaperRevealEach(names, itemKey = { it }, container = { rows -> Column { rows() } }) {
                    Box(Modifier.size(100.dp).testTag(it))
                }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { names = listOf("alice", "carol") }
        repeat(11) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread { names = listOf("alice") }
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            val carol = compose.onAllNodesWithTag("carol").fetchSemanticsNodes()
            if (carol.isNotEmpty()) {
                val top = compose.onNodeWithTag("carol").getUnclippedBoundsInRoot().top.value
                assertTrue("frame $it: carol at $top, over alice", top >= 99f)
            }
        }
    }
}
