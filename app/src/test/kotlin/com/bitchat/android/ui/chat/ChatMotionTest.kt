package com.bitchat.android.ui.chat

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.chat.actionLineOf
import com.bitchat.android.language.EnglishResources
import com.bitchat.android.language.EnglishStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.ui.message.MessageItem
import com.bitchat.android.ui.message.MessageRowKeys
import com.bitchat.android.ui.message.MessagesList
import com.bitchat.android.ui.message.PaperMessageMeta
import com.bitchat.android.ui.people.PeerUnreadBadge
import com.bitchat.android.ui.reactions.ReactionChips
import com.bitchat.android.ui.reactions.emoji.EmojiCatalog
import com.bitchat.android.ui.reactions.emoji.EmojiCategory
import com.bitchat.android.ui.reactions.emoji.EmojiChoice
import com.bitchat.android.ui.reactions.emoji.EmojiPicker
import com.bitchat.android.ui.reactions.emoji.EmojiSection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import org.junit.Assert.assertEquals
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

/** What a message goes through while it is on screen moves its neighbours over several frames. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatMotionTest {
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

    private val meshService = mock<MeshService> { on { myPeerID } doReturn "0000000000000000" }
    private val retried = mutableListOf<String>()
    private var messages by mutableStateOf(List(20) { other("m$it", "synthetic $it.", it * 1_000L) })

    private fun other(id: String, content: String, at: Long, type: BitchatMessageType = BitchatMessageType.Message) =
        BitchatMessage(
            id = id, sender = "alice", content = content, type = type, timestamp = Date(at), senderPeerID = "peer"
        )

    private fun mine(content: String) = BitchatMessage(
        id = "mine", sender = "me", content = content, timestamp = Date(21_000), isPrivate = true,
        deliveryStatus = DeliveryStatus.Sent, author = MessageAuthor.Me,
    )

    private fun setContent(content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides EnglishResources(RuntimeEnvironment.getApplication().resources),
                content = content,
            )
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun setList() = setContent {
        MessagesList(
            timeline = messages,
            currentUserNickname = "me",
            meshService = meshService,
            modifier = Modifier.size(360.dp, 640.dp),
            conversationKey = "peer",
            onRetryFailed = { retried += it.id },
        )
    }

    private fun top(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().top.value
    private fun left(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().left.value

    /** Lets what the last frame changed take effect before the next one. */
    private fun advance(frames: Int) = repeat(frames) {
        compose.mainClock.advanceTimeByFrame()
        compose.onRoot().fetchSemanticsNode()
    }

    private fun framesOf(position: () -> Float, change: () -> Unit): List<Float> {
        val frames = mutableListOf(position())
        compose.runOnUiThread(change)
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            frames += position()
        }
        return frames
    }

    /** One movement from where it was to where it ends, without a jump or a way back. */
    private fun assertGlides(frames: List<Float>, atLeast: Float) {
        val steps = frames.zipWithNext { a, b -> b - a }
        val way = frames.last() - frames.first()
        assertTrue("moved by $way: $frames", abs(way) >= atLeast)
        assertTrue("jumped: $frames", steps.maxOf { abs(it) } < abs(way) * 0.35f + 1f)
        assertTrue("went back: $frames", steps.all { it * way >= -1f * abs(way) })
    }

    private fun setStatus(status: DeliveryStatus) {
        messages = messages.dropLast(1) + messages.last().copy(deliveryStatus = status)
    }

    private fun retryLabel() = compose.onNodeWithText(
        EnglishStrings.get(R.string.message_not_delivered_retry).uppercase(Locale.ENGLISH)
    )

    private fun above() = top(compose.onNodeWithText("synthetic 19."))

    @Test
    fun emojiThatCouldNotBeSentGetTheirCardOverTime() {
        messages = messages + mine("🔥🔥")
        setList()
        assertGlides(framesOf(::above) { setStatus(DeliveryStatus.Failed("synthetic")) }, atLeast = 25f)
        assertGlides(framesOf(::above) { setStatus(DeliveryStatus.Sending) }, atLeast = 25f)
    }

    @Test
    fun actionThatCouldNotBeSentTurnsIntoABubbleOverTime() {
        val action = mine("* 🫂 me hugs alice *")
        assertTrue("not an action line", actionLineOf(action) != null)
        messages = messages + action
        setList()
        assertGlides(framesOf(::above) { setStatus(DeliveryStatus.Failed("synthetic")) }, atLeast = 30f)
        assertGlides(framesOf(::above) { setStatus(DeliveryStatus.Sending) }, atLeast = 30f)
    }

    @Test
    fun retryThatIsFadingOutSendsNothingAgain() {
        messages = messages + mine("synthetic text")
        setList()
        framesOf(::above) { setStatus(DeliveryStatus.Failed("synthetic")) }
        val label = retryLabel()
        label.performSemanticsAction(SemanticsActions.OnClick)
        compose.runOnUiThread { setStatus(DeliveryStatus.Sending) }
        advance(6)
        label.performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("mine"), retried)
    }

    @Test
    fun nameAndDayComeOverTimeOnceTheMessageBeforeIsGone() {
        messages = listOf(other("a", "synthetic a.", 1_000), other("b", "synthetic b.", 2_000))
        setContent {
            Column(Modifier.width(300.dp)) {
                val isFirst = messages.size == 1
                MessageItem(
                    message = messages.last(),
                    currentUserNickname = "me",
                    meshService = meshService,
                    showSender = isFirst,
                )
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        val below = { top(compose.onNodeWithTag("below")) }
        assertGlides(framesOf(below) { messages = messages.drop(1) }, atLeast = 10f)
    }

    @Test
    fun uploadedShareLeavesTheTimeBesideItOverTime() {
        var status by mutableStateOf<DeliveryStatus>(DeliveryStatus.PartiallyDelivered(1, 2))
        setContent {
            Box(Modifier.width(300.dp), contentAlignment = Alignment.CenterEnd) {
                Box(Modifier.testTag("label")) {
                    PaperMessageMeta(
                        mine("synthetic").copy(deliveryStatus = status),
                        isSelf = true,
                        timeFormatter = SimpleDateFormat("'time'", Locale.US),
                    )
                }
            }
        }
        val label = { left(compose.onNodeWithTag("label")) }
        assertGlides(framesOf(label) { status = DeliveryStatus.Sent }, atLeast = 5f)
    }

    @Test
    fun labelOfAFailureStandsOnItsSideInARightToLeftLanguageToo() {
        var status by mutableStateOf<DeliveryStatus>(DeliveryStatus.Sent)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                Box(Modifier.width(300.dp), contentAlignment = Alignment.CenterEnd) {
                    PaperMessageMeta(
                        mine("synthetic").copy(deliveryStatus = status),
                        isSelf = true,
                        timeFormatter = SimpleDateFormat("'time'", Locale.US),
                        onRetry = {},
                    )
                }
            }
        }
        compose.runOnUiThread { status = DeliveryStatus.Failed("synthetic") }
        advance(6)
        val label = retryLabel()
        val onTheWay = left(label)
        advance(30)
        assertEquals(left(label), onTheWay, 1f)
    }

    @Test
    fun countOfAReactionPushesTheNextOneOverTime() {
        fun reactions(count: Int) =
            // Longer than an emoji: the test's letters are so narrow that a chip has room to spare.
            listOf(MessageReaction(":synthetic_party:::", count, isMine = false), MessageReaction("🔥", 1, isMine = false))
        var shown by mutableStateOf(reactions(1))
        setContent { Box(Modifier.width(300.dp)) { ReactionChips(reactions = shown, onToggle = {}) } }
        val next = { left(compose.onNodeWithText("🔥")) }

        val joined = framesOf(next) { shown = reactions(2) }
        assertGlides(joined, atLeast = 4f)
        assertTrue("no way back: $joined", joined.zipWithNext().all { (a, b) -> b >= a - 0.5f })
        assertTrue(compose.onNodeWithText("2").let { runCatching { it.assertExists() }.isSuccess })

        val left = framesOf(next) { shown = reactions(1) }
        assertEquals(joined.first(), left.last(), 0.5f)
        assertGlides(left, atLeast = 4f)
        assertTrue("moved twice: $left", left.zipWithNext().all { (a, b) -> b <= a + 0.5f })
        compose.onNodeWithText("2").assertDoesNotExist()
    }

    @Test
    fun liveNoteStaysTheSameRowOnceItsRecordingIsHere() {
        messages = messages + other("live", "/synthetic/live.m4a", 20_000, BitchatMessageType.Audio)
        setList()
        val frames = framesOf(::above) {
            messages = messages.dropLast(1) +
                other("final", "/synthetic/final.m4a", 20_000, BitchatMessageType.Audio)
        }
        assertEquals("moved: $frames", setOf(frames.first()), frames.toSet())
    }

    @Test
    fun rowsKeepTheirKeysThroughARenameAndNeverShareOne() {
        fun note(id: String, at: Long = 1) = other(id, "/synthetic/$id", at, BitchatMessageType.Audio)
        val keys = MessageRowKeys()
        fun keysOf(vararg messages: BitchatMessage): List<String> {
            keys.update(messages.toList())
            return messages.map(keys::keyOf)
        }
        assertEquals(listOf("live"), keysOf(note("live")))
        assertEquals(listOf("live", "next"), keysOf(note("recorded"), note("next", at = 2)))
        assertEquals("recorded", keys.messageIDOf("live"))
        // Again, and behind it another one that claims the same moment.
        assertEquals(listOf("live", "twin"), keysOf(note("final"), note("twin")))
        assertEquals(listOf("twin", "live"), keysOf(note("twin"), note("live")))
        assertEquals(emptyList<String>(), keysOf())
        assertEquals(listOf("final"), keysOf(note("final")))
    }

    @Test
    fun skinTonesFadeOutInsteadOfVanishing() {
        val thumbs = EmojiChoice("👍", listOf("👍", "👍🏻", "👍🏽"))
        val catalog = EmojiCatalog(listOf(EmojiSection(EmojiCategory.PEOPLE, listOf(thumbs))))
        val picked = mutableListOf<String>()
        setContent {
            EmojiPicker(
                reactedWith = emptySet(),
                onPick = { picked += it },
                onSearchFocused = {},
                modifier = Modifier.size(360.dp, 600.dp),
                loadCatalog = { catalog },
            )
        }
        fun isShown(emoji: String) = runCatching { compose.onNodeWithText(emoji).assertExists() }.isSuccess
        advance(30)
        compose.onNodeWithText("👍").performSemanticsAction(SemanticsActions.OnLongClick)
        advance(30)
        compose.onNodeWithText("👍🏽").performSemanticsAction(SemanticsActions.OnClick)
        advance(7)
        assertTrue("gone at once", isShown("👍🏽"))
        advance(30)
        assertFalse("still there", isShown("👍🏽"))
        assertEquals(listOf("👍🏽"), picked)
    }

    @Test
    fun anUnreadCountComesInWithinItsRowInEitherDirection() {
        var count by mutableStateOf(0)
        var direction by mutableStateOf(LayoutDirection.Rtl)
        setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) {
                Row(Modifier.width(200.dp)) {
                    Box(Modifier.weight(1f).height(20.dp))
                    PeerUnreadBadge(count = count, gap = 8.dp)
                }
            }
        }
        listOf(LayoutDirection.Rtl, LayoutDirection.Ltr).forEach { next ->
            compose.runOnUiThread { count = 0; direction = next }
            advance(40)
            compose.runOnUiThread { count = 3 }
            repeat(20) {
                advance(1)
                val shown = compose.onAllNodesWithText("3").fetchSemanticsNodes()
                if (shown.isNotEmpty()) {
                    val bounds = compose.onNodeWithText("3").getUnclippedBoundsInRoot()
                    assertTrue("$next frame $it: $bounds", bounds.left.value >= 0f && bounds.right.value <= 200f)
                }
            }
            compose.onNodeWithText("3").assertExists()
        }
    }

    @Test
    fun aTimelineThatIsReturnedToStillTellsHowFarItIsScrolledUp() {
        val reports = TimelineReports()
        reports.onScrolledUp("a", true)
        reports.onUnseen("a", 2)
        reports.onScrolledUp("b", false)
        reports.onUnseen("b", 0)
        assertFalse(reports.isScrolledUp("b"))
        assertTrue(reports.isScrolledUp("a"))
        assertEquals(2, reports.unseenCount("a"))

        reports.forget("a")
        assertFalse(reports.isScrolledUp("a"))
        assertEquals(0, reports.unseenCount("a"))
    }
}
