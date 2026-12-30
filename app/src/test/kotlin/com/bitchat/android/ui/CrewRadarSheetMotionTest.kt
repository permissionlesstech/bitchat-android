package com.bitchat.android.ui

import com.bitchat.android.ui.crew.CrewLocationBlocker
import com.bitchat.android.ui.crew.CrewRadarActions
import com.bitchat.android.ui.crew.CrewRadarState
import com.bitchat.android.ui.crew.crewRadarItems
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.groups.CrewCheckInPayload
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewLastSeen
import com.bitchat.android.groups.CrewLocationBeacon
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewShare
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.CrewShareHealth
import com.bitchat.android.groups.CrewSighting
import com.bitchat.android.groups.CrewTimed
import kotlin.math.abs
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
import org.robolectric.annotation.GraphicsMode

/** What comes, goes or grows on the crew radar moves what is below it over several frames. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w400dp-h2000dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CrewRadarSheetMotionTest {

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

    /** Local JVM tests do not package app resources; only what is looked for has its words. */
    private fun words(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = when (id) {
                R.string.crew_alert_sos -> "%1\$s sent SOS"
                R.string.crew_share_title -> "Share live location"
                R.string.crew_privacy_footer -> "Memory only"
                R.string.crew_share_duration_until_stopped -> "Until I stop"
                R.string.cd_crew_share_duration -> "%1\$s. Change how long to share"
                R.string.crew_findable_title -> "Let my crew find me"
                R.string.crew_help_find_title -> "Help others be found"
                R.string.crew_last_seen -> "Last seen"
                R.string.crew_radar_one_pin -> "Only %1\$s is sharing"
                R.string.crew_radar_one_seen -> "Show your position to see where %1\$s was"
                R.string.crew_member_no_pin -> "no pin"
                else -> "label"
            }

            override fun getQuantityText(id: Int, quantity: Int): CharSequence = "some"
        }
    }

    private lateinit var view: View
    private var state by mutableStateOf(crewState())

    private val listState = LazyListState()

    private fun show(
        initial: CrewRadarState,
        height: Dp = 1_900.dp,
        actions: CrewRadarActions = CrewRadarActions({}, {}, {}, {}, {}, {}, {})
    ) {
        state = initial
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalResources provides words()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.height(height).fillMaxWidth(),
                    contentPadding = PaddingValues(top = 8.dp)
                ) {
                    crewRadarItems(state, state.center, actions, heading = { 0f })
                }
            }
        }
        compose.waitForIdle()
    }

    private fun draw(): Bitmap = compose.runOnUiThread {
        Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
    }

    /** Where [node] is on every frame from the change to [next] until all is still. */
    private fun framesOf(node: SemanticsNodeInteraction, next: CrewRadarState): List<Float> {
        fun top() = node.getUnclippedBoundsInRoot().top.value
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(top())
        compose.runOnUiThread { state = next }
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            // Draws the radar too, which moves its members while it does.
            if (it % 4 == 0) draw()
            frames += top()
        }
        compose.mainClock.autoAdvance = true
        return frames
    }

    private fun assertGlides(frames: List<Float>, atLeast: Float) {
        val way = abs(frames.last() - frames.first())
        assertTrue("moves by $way: $frames", way >= atLeast)
        val largest = frames.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest of $way: $frames", largest < way * 0.3f)
        assertEquals("rests: $frames", frames.last(), frames[frames.size - 4], 0f)
    }

    private val footer get() = compose.onNodeWithText("Memory only")
    private val shareTitle get() = compose.onNodeWithText("Share live location")

    @Test
    fun aCallForHelpIsAnnouncedAtOnceAndEasesItsRoom() {
        show(crewState(pin("bob")))
        compose.mainClock.autoAdvance = false
        val before = shareTitle.getUnclippedBoundsInRoot().top.value
        compose.runOnUiThread { state = crewState(pin("bob", CrewCheckInStatus.SOS)) }
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(
            hasContentDescription("bob sent SOS", substring = true) and SemanticsMatcher("assertive") {
                it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Assertive
            }
        ).assertExists()
        assertTrue(shareTitle.getUnclippedBoundsInRoot().top.value - before < 20f)

        state = crewState(pin("bob"))
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertGlides(framesOf(shareTitle, crewState(pin("bob", CrewCheckInStatus.SOS))), atLeast = 80f)
        assertGlides(framesOf(shareTitle, crewState(pin("bob"))), atLeast = 80f)
    }

    @Test
    fun aListScrolledDownStaysPutWhenACallForHelpArrives() {
        show(crewState(pin("bob")), height = 300.dp)
        compose.runOnIdle { listState.dispatchRawDelta(20f) }
        val frames = framesOf(shareTitle, crewState(pin("bob", CrewCheckInStatus.SOS)))
        assertEquals("$frames", 0f, frames.max() - frames.min(), 0f)

        compose.runOnIdle { listState.dispatchRawDelta(-10_000f) }
        compose.onNode(hasContentDescription("bob sent SOS", substring = true)).assertIsDisplayed()
    }

    @Test
    fun aListBackAtItsTopShowsACallForHelp() {
        show(crewState(pin("bob")), height = 300.dp)
        compose.runOnIdle { listState.dispatchRawDelta(20f) }
        compose.runOnIdle { listState.dispatchRawDelta(-20f) }
        compose.runOnIdle { assertEquals(0, listState.firstVisibleItemIndex) }
        assertGlides(framesOf(shareTitle, crewState(pin("bob", CrewCheckInStatus.SOS))), atLeast = 80f)
        compose.onNode(hasContentDescription("bob sent SOS", substring = true)).assertIsDisplayed()
    }

    @Test
    fun theRadarOpensAndClosesOverTime() {
        show(crewState())
        val open = crewState(pin("bob", place = place(east = 100)), pin("carol", place = place(east = -200)))
        assertGlides(framesOf(footer, open), atLeast = 300f)
        assertGlides(framesOf(footer, crewState()), atLeast = 300f)
    }

    @Test
    fun rowsAndTheirLinesMakeRoomOverTime() {
        val bob = pin("bob", CrewCheckInStatus.SAFE)
        show(crewState(bob))
        assertGlides(framesOf(footer, crewState(bob, pin("carol", CrewCheckInStatus.SAFE))), atLeast = 50f)
        assertGlides(framesOf(footer, crewState(bob)), atLeast = 50f)
    }

    @Test
    fun showingUsOnTheRadarMovesOnlyWhatChanges() {
        val pins = arrayOf(pin("bob", place = place(east = 100)), pin("carol", place = place(east = -200)))
        show(crewState(*pins))
        // The line under the radar goes and the members travel around us instead.
        val shared = crewState(*pins, pin("me", place = place(east = 0)))
        assertGlides(framesOf(footer, shared), atLeast = 15f)
        val blocked = crewState(*pins).copy(positionBlocker = CrewLocationBlocker.SYSTEM_OFF)
        assertGlides(framesOf(footer, blocked), atLeast = 60f)
        compose.waitForIdle()
    }

    @Test
    fun whatKeepsSharingFromWorkingOpensInTheCard() {
        show(crewState())
        assertGlides(framesOf(footer, crewState().copy(blocker = CrewLocationBlocker.SYSTEM_OFF)), atLeast = 40f)
        assertGlides(framesOf(footer, live()), atLeast = 40f)
    }

    @Test
    fun turningSharingOnOrOffMovesNothingBelowIt() {
        show(crewState())
        listOf(live(), crewState()).forEach { next ->
            val frames = framesOf(footer, next)
            assertEquals("$frames", 0f, frames.max() - frames.min(), 0f)
        }
    }

    @Test
    fun theDurationsSlideOutUnderTheTimeAndBackInOnceOneIsPicked() {
        val picked = mutableListOf<CrewShareDuration>()
        show(crewState(), actions = CrewRadarActions({}, { picked += it }, {}, {}, {}, {}, {}))
        val time = compose.onNode(hasContentDescription("Change how long to share", substring = true))
        val untilStopped = compose.onNode(hasContentDescription("Until I stop"))
        listOf(crewState(), live()).forEach { shown ->
            compose.runOnUiThread { state = shown }
            time.assertHeightIsAtLeast(48.dp)
            val closed = footer.getUnclippedBoundsInRoot().top
            untilStopped.assertDoesNotExist()
            time.performClick()
            assertTrue(footer.getUnclippedBoundsInRoot().top - closed >= 48.dp)
            untilStopped.assertHeightIsAtLeast(48.dp).performClick()
            compose.waitUntil { footer.getUnclippedBoundsInRoot().top == closed }
            untilStopped.assertDoesNotExist()
        }
        assertEquals(List(2) { CrewShareDuration.UNTIL_STOPPED }, picked)
    }

    @Test
    fun helpingOthersIsOfferedOnceTheCrewMayFindUs() {
        val changes = mutableListOf<String>()
        show(
            crewState(),
            actions = CrewRadarActions(
                {}, {}, {}, {}, {}, {}, {},
                onFindableChange = { changes += "findable $it" },
                onHelpsFindChange = { changes += "helps $it" }
            )
        )
        compose.onNodeWithText("Help others be found").assertDoesNotExist()
        compose.onNodeWithText("Let my crew find me").performClick()
        assertGlides(framesOf(footer, crewState().copy(isFindable = true)), atLeast = 40f)
        compose.onNodeWithText("Help others be found").performClick()
        assertEquals(listOf("findable true", "helps true"), changes)
    }

    @Test
    fun someoneSeenEarlierIsOnTheRadarAndSaysSo() {
        val sighting = CrewSighting(place(east = 100), NOW_MS - 600_000, NOW_MS + 600_000, isOwn = false)
        val carol = pin("carol").copy(
            lastSeen = CrewLastSeen(NOW_MS - 600_000, NOW_MS + 600_000, batteryPercent = null, sighting = sighting)
        )
        show(crewState(carol))
        // Alone and without us on it there is no radar yet, but nobody is said to share.
        compose.onNodeWithText("Show your position to see where carol was").assertExists()
        compose.onNode(hasContentDescription("no pin", substring = true)).assertDoesNotExist()
        val seen = crewState(carol, pin("me", place = place(east = 0)))
        assertGlides(framesOf(footer, seen), atLeast = 300f)
        compose.onNode(hasContentDescription("Last seen", substring = true)).assertExists()
    }

    private companion object {
        const val NOW_MS = 1_700_000_000_000L

        /** In the open sea, where the equator and the prime meridian cross; [east] in meters. */
        fun place(east: Int) = CrewLocationBeacon(0, east * 9, 10, null, 80, 120)

        fun pin(name: String, status: CrewCheckInStatus? = null, place: CrewLocationBeacon? = null) = CrewMemberPin(
            fingerprint = name,
            nickname = name,
            location = place?.let { CrewTimed(it, NOW_MS, NOW_MS + 120_000) },
            checkIn = status?.let { CrewTimed(CrewCheckInPayload(it), NOW_MS, NOW_MS + 1_800_000) },
            updatedAtMs = NOW_MS
        )

        fun live() = crewState().copy(
            share = CrewShare(CrewShareDuration.ONE_HOUR, NOW_MS + 3_600_000),
            shareHealth = CrewShareHealth.LIVE
        )

        fun crewState(vararg pins: CrewMemberPin) = CrewRadarState(
            groupName = "crew",
            memberCount = 4,
            myFingerprint = "me",
            myNickname = "me",
            pins = pins.toList(),
            nowMs = NOW_MS,
            share = null,
            shareHealth = CrewShareHealth.IDLE,
            duration = CrewShareDuration.ONE_HOUR,
            lastCheckIn = null,
            blocker = CrewLocationBlocker.NONE,
            hasCompass = true,
            followsPhone = true
        )
    }
}
