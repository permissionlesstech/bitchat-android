package com.bitchat.android.ui

import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ComposerReachButton
import com.bitchat.android.ui.composer.ReachKind
import com.bitchat.android.ui.composer.personReach
import com.bitchat.android.ui.composer.rememberSteadyReach
import android.app.Application
import android.content.ComponentName
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import com.bitchat.android.core.ui.component.paper.StringlessActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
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

/** The disc at the start of a message field that says who gets the message. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ComposerReachTest {

    private val compose = createAndroidComposeRule<StringlessActivity>()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, StringlessActivity::class.java))
            }
        })
        .around(compose)

    private fun step(milliseconds: Long, change: () -> Unit) {
        compose.runOnUiThread {
            change()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(milliseconds)
    }

    private fun reach(kind: ReachKind) = ComposerReach(kind, "alice", kind.name)

    private fun personReach(
        connected: Boolean,
        session: String? = null,
        nostrFallback: Boolean = false,
        overNostr: Boolean = false
    ) = personReach(
        isConnected = connected,
        isReachedOverNostr = overNostr,
        sessionState = session,
        canFallBackToNostr = nostrFallback
    )

    @Test
    fun withoutNostrTheSessionDecides() {
        assertEquals(ReachKind.PersonNearby, personReach(connected = true, session = "established"))
        assertEquals(ReachKind.PersonNearby, personReach(connected = true, session = "handshaking"))
        assertEquals(ReachKind.PersonUnprotected, personReach(connected = true, session = "failed: timeout"))
        assertEquals(ReachKind.PersonAway, personReach(connected = false))
    }

    @Test
    fun nostrCarriesTheMessageUntilTheMeshSessionStands() {
        for (session in listOf(null, "uninitialized", "handshaking", "failed: timeout")) {
            assertEquals(
                "session $session",
                ReachKind.PersonOverInternet,
                personReach(connected = true, session = session, nostrFallback = true)
            )
        }
        assertEquals(
            ReachKind.PersonNearby,
            personReach(connected = true, session = "established", nostrFallback = true)
        )
        assertEquals(ReachKind.PersonOverInternet, personReach(connected = false, overNostr = true))
    }

    @Test
    fun onlyWhatAnyoneOnTheInternetCanReadLooksPublic() {
        val public = ReachKind.entries.filter { it.isPublicOnInternet }
        assertEquals(
            listOf(ReachKind.Bridged, ReachKind.LocationChannel, ReachKind.PlacePost, ReachKind.PlaceReply),
            public
        )
    }

    @Test
    fun theInternetShowsAtOnceAndTheWayBackHasToLast() {
        var live by mutableStateOf(reach(ReachKind.PersonNearby))
        var shown: ReachKind? = null
        compose.mainClock.autoAdvance = false
        compose.setContent { shown = rememberSteadyReach("alice", live).kind }

        fun change(kind: ReachKind, wait: Long) {
            step(wait) { live = reach(kind) }
        }
        change(ReachKind.PersonOverInternet, 50)
        assertEquals(ReachKind.PersonOverInternet, shown)
        change(ReachKind.PersonNearby, 600)
        assertEquals(ReachKind.PersonOverInternet, shown)
        // Gone again before the second was over: the wait starts anew.
        change(ReachKind.PersonOverInternet, 50)
        change(ReachKind.PersonNearby, 600)
        assertEquals(ReachKind.PersonOverInternet, shown)
        compose.mainClock.advanceTimeBy(600)
        assertEquals(ReachKind.PersonNearby, shown)
        change(ReachKind.PersonUnprotected, 50)
        assertEquals(ReachKind.PersonUnprotected, shown)
    }

    @Test
    fun anotherChatNeverInheritsTheWait() {
        var chat by mutableStateOf("alice" to reach(ReachKind.PersonOverInternet))
        var shown: ReachKind? = null
        compose.setContent { shown = rememberSteadyReach(chat.first, chat.second).kind }
        compose.mainClock.autoAdvance = false
        step(50) { chat = "bob" to reach(ReachKind.PersonNearby) }
        assertEquals(ReachKind.PersonNearby, shown)
    }

    @Test
    fun aTapSaysWhoGetsTheMessage() {
        compose.setContent { ComposerReachButton(reach(ReachKind.PersonNearby)) }
        fun isShown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        assertFalse(isShown("alice"))
        compose.onNodeWithContentDescription("alice, PersonNearby").performClick()
        compose.waitForIdle()
        assertTrue(isShown("alice"))
        assertTrue(isShown("PersonNearby"))
    }

    @Test
    fun everyKindCanBeDrawnAndTurnIntoTheNextOneHalfway() {
        var kind by mutableStateOf(ReachKind.entries.first())
        compose.mainClock.autoAdvance = false
        compose.setContent { ComposerReachButton(reach(kind)) }
        // Place Feed's glyph is a drawable, which local JVM tests do not package.
        val kinds = ReachKind.entries - ReachKind.PlacePost
        for (next in kinds + kinds.reversed()) {
            step(70) { kind = next }
        }
        step(1_000) { kind = ReachKind.PersonAway }
        compose.onNodeWithContentDescription("alice, PersonAway").assertExists()
    }
}
