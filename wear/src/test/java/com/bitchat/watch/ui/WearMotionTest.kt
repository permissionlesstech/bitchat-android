package com.bitchat.watch.ui

import android.app.Application
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.wear.compose.foundation.LocalReduceMotion
import androidx.wear.compose.material3.AppScaffold
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.ReactionTargets
import com.bitchat.watch.ui.chat.ChatScaffold
import com.bitchat.watch.ui.chat.WearChatState
import com.bitchat.watch.ui.chat.rememberVoiceNoteController
import com.bitchat.watch.ui.people.PeopleScreen
import com.bitchat.watch.ui.people.WearPeerIdentityState
import com.bitchat.watch.ui.theme.BitchatWearTheme
import java.util.Date
import kotlin.math.abs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What comes, goes or grows on the watch moves its neighbours over several frames.
 *
 * Compose observes state for the whole process once it has shown something, and asks for frames
 * that move the clock of other tests. The package named here does not exist: naming one gives
 * these tests a sandbox of their own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w192dp-h192dp-round-watch-xhdpi",
    instrumentedPackages = ["com.bitchat.watch.ui.motion.sandbox"],
)
class WearMotionTest {

    @get:Rule
    val ui = WearMotionRule()

    private var timeline by mutableStateOf(emptyList<BitchatMessage>())

    @After
    fun tearDown() {
        AppStateStore.setPeers(emptyList())
        WearChatState.closeDm()
        PEERS.forEach(WearChatState::openDm)
        WearChatState.closeDm()
        FavoritesPersistenceService.resetForTesting()
        setIdentity(null)
    }

    private fun message(number: Int, text: String = "message $number") = BitchatMessage(
        id = "id-$number",
        sender = "alice",
        content = text,
        timestamp = Date(1_000L * number),
        senderPeerID = "aaaaaaaaaaaaaaaa",
    )

    private fun showChat(vararg messages: BitchatMessage, reduceMotion: Boolean = false) {
        timeline = messages.toList()
        ui.show {
            CompositionLocalProvider(LocalReduceMotion provides reduceMotion) {
                BitchatWearTheme {
                    AppScaffold {
                        ChatScaffold(
                            timeline = timeline,
                            myPeerID = "me",
                            emptyText = "No messages yet",
                            voice = rememberVoiceNoteController({ mock() }, {}),
                            onOpenImage = {},
                            header = {},
                            actionBar = {},
                        )
                    }
                }
            }
        }
    }

    private fun messages(count: Int) = Array(count) { message(it + 1) }

    private fun tops(frames: List<Rect?>) = frames.map { it?.top ?: Float.NaN }

    private fun assertGlides(frames: List<Rect?>, from: Float, to: Float) {
        val tops = tops(frames)
        assertEquals("starts at: $tops", from, tops.first(), 1f)
        assertEquals("ends at: $tops", to, tops.last(), 1f)
        val largest = tops.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest of ${to - from}: $tops", largest < abs(to - from) * 0.35f)
    }

    private fun top(text: String) = ui.boundsOf(text)!!.top

    @Test
    fun `a full conversation glides up to the message that arrives and ends exactly there`() {
        showChat(*messages(12))
        val rest = top("message 12")
        val above = top("message 11")
        assertGlides(ui.track("message 12") { timeline += message(13) }, rest, above)
        assertEquals("the newest message is where the last one was", rest, top("message 13"), 0.5f)
    }

    @Test
    fun `the first messages move up and down with those that come and go`() {
        showChat(message(1))
        val rest = top("message 1")
        val frames = ui.track("message 1") { timeline += message(2) }
        assertGlides(frames, rest, tops(frames).last())
        val raised = top("message 1")
        assertTrue(raised < rest - 20f)
        assertGlides(ui.track("message 1") { timeline = timeline.take(1) }, raised, rest)
    }

    @Test
    fun `the message that fills the display first moves nothing at once`() {
        showChat(message(1), message(2))
        val frames = ui.track("message 2", count = 60) { timeline += message(3) }
        assertGlides(frames, top("message 3"), tops(frames).last())
    }

    @Test
    fun `a conversation opens at its newest message`() {
        showChat(*messages(12))
        val rest = top("message 12")
        timeline += (13..40).map { message(it) }
        ui.frames(4)
        // Still rising by the 6dp of its own entrance.
        assertEquals("many at once are jumped to", rest, top("message 40"), 13f)
    }

    @Test
    fun `the newest message is also found below one taller than the display`() {
        showChat(*messages(12))
        val rest = top("message 12")
        timeline += message(13, (1..14).joinToString("\n"))
        ui.frames(45)
        timeline += (14..40).map { message(it) }
        ui.frames(45)
        assertEquals(rest, top("message 40"), 0.5f)
    }

    @Test
    fun `rows keep up with a reaction that opens between them`() {
        showChat(message(1), message(2))
        val rest = top("message 1")
        val target = ReactionTargets.targetID(message(1))!!
        val frames = ui.track("message 1") {
            timeline += message(3, MessageReactionCodec.encode("+", target))
        }
        assertGlides(frames, rest, tops(frames).last())
        assertEquals("trails behind: ${tops(frames)}", tops(frames).last(), tops(frames)[15], 1f)
    }

    @Test
    fun `a tap while the list glides does not keep it from the newest message`() {
        showChat(*messages(12))
        val rest = top("message 12")
        timeline += message(13)
        ui.frames(6)
        ui.tapCenter()
        ui.frames(60)
        assertEquals(rest, top("message 13"), 0.5f)
        assertFalse(ui.isMoving)
    }

    @Test
    fun `a finger takes the list over while it glides`() {
        showChat(*messages(12))
        val rest = top("message 12")
        timeline += message(13)
        ui.frames(5)
        ui.drag(-150f)
        ui.frames(45)
        val newest = ui.boundsOf("message 13")
        assertTrue("stays in history, not at $newest", newest == null || newest.top > rest + 20f)
    }

    @Test
    fun `reduced motion changes everything at once`() {
        showChat(*messages(12), reduceMotion = true)
        val steps = tops(ui.track("message 12") { timeline += message(13) }).distinct()
        assertEquals("$steps", 2, steps.size)
    }

    @Test
    fun `the name stands above the first message of a run only`() {
        showChat(message(1), message(2), message(3).copy(sender = "bob", senderPeerID = "bbbbbbbbbbbbbbbb"))
        assertEquals(1, ui.count("alice"))
        assertEquals(1, ui.count("bob"))
        assertTrue("bob's name is above what bob wrote", top("bob") < top("message 3"))
    }

    @Test
    fun `a voice note stays put when its id changes`() {
        fun note(id: String) = message(2, "/synthetic/note.m4a").copy(id = id, type = BitchatMessageType.Audio)
        showChat(message(1), note("local"))
        val frames = ui.track("Play") { timeline = listOf(message(1), note("shared")) }
        assertEquals("$frames", 1, frames.distinct().size)
        assertNotNull(frames.first())
    }

    @Test
    fun `people come and trade places over time, and then all is still`() {
        val identity = mock<SecureIdentityStateManager>()
        FavoritesPersistenceService.initializeForTesting(identity)
        setIdentity(identity)
        AppStateStore.setPeers(PEERS.take(1))
        ui.show { BitchatWearTheme { AppScaffold { PeopleScreen({}, {}) } } }
        val (alice, bob) = PEERS.map { it.take(8) }

        val first = top(alice)
        AppStateStore.setPeers(PEERS)
        ui.frames(45)
        val second = top(bob)
        assertEquals("the arriving row moves nobody above it", first, top(alice), 1f)

        assertGlides(ui.track(bob) { WearChatState.onPrivateMessageArrived(PEERS[1]) }, second, first)
        assertEquals(second, top(alice), 2f)
        ui.frames(300)
        assertFalse("still asks for frames", ui.isMoving)
    }

    /** The real one needs the Android keystore. */
    private fun setIdentity(manager: SecureIdentityStateManager?) {
        fun set(field: String, value: Any?) = WearPeerIdentityState::class.java
            .getDeclaredField(field).apply { isAccessible = true }.set(null, value)
        set("identityManager", manager)
        set("initialized", manager != null)
    }

    private companion object {
        val PEERS = listOf("aaaaaaaa11111111", "bbbbbbbb22222222")
    }
}
