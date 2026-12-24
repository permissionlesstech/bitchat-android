package com.bitchat.android.ui.people

import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.chat.QrScan
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.groups.GroupContact
import com.bitchat.android.groups.GroupSupport
import com.bitchat.android.ui.groups.GroupCandidateList
import com.bitchat.android.ui.verification.QrScanCard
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

/** Profiles, groups and verification: what is loaded or changes after the first frame moves nothing at once. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PeoplePagesMotionTest {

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

    private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) {
        compose.setContent {
            CompositionLocalProvider(
                LocalResources provides labelResources(),
                LocalDensity provides Density(1f, fontScale)
            ) {
                Box(Modifier.width(340.dp)) { content() }
            }
        }
        compose.waitForIdle()
    }

    /** What [measure] says on every frame from the [change] until all is still. */
    private fun framesOf(measure: () -> Float, change: () -> Unit): List<Float> {
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(measure())
        change(change)
        repeat(40) {
            compose.mainClock.advanceTimeByFrame()
            frames += measure()
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        return frames
    }

    /** Seen by the composition from the next frame on, not whenever the test next comes to rest. */
    private fun change(change: () -> Unit) = compose.runOnUiThread {
        change()
        Snapshot.sendApplyNotifications()
    }

    private fun top(node: SemanticsNodeInteraction) = node.getUnclippedBoundsInRoot().top.value
    private fun centre(node: SemanticsNodeInteraction) =
        node.getUnclippedBoundsInRoot().let { (it.left.value + it.right.value) / 2 }

    private fun assertGlides(frames: List<Float>, share: Float = 0.3f) {
        val way = abs(frames.last() - frames.first())
        assertTrue("moves: $frames", way > 5f)
        val largest = frames.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest of $way: $frames", largest < way * share)
    }

    @Test
    fun `a block of an overview opens and closes its room with its gap`() {
        var isVisible by mutableStateOf(false)
        show {
            LazyColumn {
                overviewSection("photos", isVisible = isVisible) { Box(Modifier.size(100.dp)) }
                overviewSection("below") { Box(Modifier.size(10.dp).testTag("below")) }
            }
        }
        val below = { top(compose.onNodeWithTag("below")) }

        val opening = framesOf(below) { isVisible = true }
        assertEquals(120f, opening.last() - opening.first(), 1f)
        assertGlides(opening)
        assertGlides(framesOf(below) { isVisible = false })
    }

    @Test
    fun `the round buttons glide apart for one that arrives`() = roundButtonsGlide(fontScale = 1f)

    /** Where there is room for two at full width, but not for three. */
    @Test
    fun `the round buttons get narrower bit by bit in large type`() = roundButtonsGlide(fontScale = 1.6f)

    private fun roundButtonsGlide(fontScale: Float) {
        var isNear by mutableStateOf(false)
        show(fontScale) {
            OverviewActions {
                OverviewAction("Message", PaperIcons.MessageCircle, onClick = {})
                OverviewAction("Talk", PaperIcons.Radio, onClick = {}, isVisible = isNear)
                OverviewAction("Mute", PaperIcons.Bell, onClick = {})
            }
        }
        listOf("Message", "Mute").forEach { label ->
            val node = compose.onNodeWithContentDescription(label)
            assertGlides(framesOf({ centre(node) }) { isNear = true })
            assertGlides(framesOf({ centre(node) }) { isNear = false })
        }
        compose.onNodeWithContentDescription("Talk").assertDoesNotExist()
    }

    @Test
    fun `people who can be added take the place of the spinner over time`() {
        var people by mutableStateOf<List<GroupContact>?>(null)
        show {
            Column {
                GroupCandidateList(people, selected = emptySet(), emptyText = R.string.group_no_candidates, onToggle = {})
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        val frames = framesOf({ top(compose.onNodeWithTag("below")) }) {
            people = listOf("alice", "bob", "carol").map(::person)
        }
        assertGlides(frames)
    }

    @Test
    fun `someone who goes out of reach cannot be picked while the others move up`() {
        var people by mutableStateOf(listOf("alice", "bob", "carol").map(::person))
        val picked = mutableListOf<String>()
        show { GroupCandidateList(people, emptySet(), R.string.group_no_candidates, onToggle = { picked += it }) }
        fun row(name: String) = compose.onNode(isToggleable() and hasText(name))
        row("bob").assertIsEnabled()

        val carol = framesOf({ top(row("carol")) }) { people = people.filterNot { it.nickname == "bob" } }
        assertGlides(carol)
        row("bob").assertDoesNotExist()

        compose.mainClock.autoAdvance = false
        change { people = people.filterNot { it.nickname == "alice" } }
        repeat(3) { compose.mainClock.advanceTimeByFrame() }
        row("alice").assertIsNotEnabled().performClick()
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
        assertEquals(emptyList<String>(), picked)
    }

    @Test
    fun `people who trade places and change their route come to rest`() {
        var people by mutableStateOf(listOf("alice", "bob").map(::person))
        show { GroupCandidateList(people, setOf("alice"), R.string.group_no_candidates, onToggle = {}) }
        people = people.map { it.copy(isOnMesh = !it.isOnMesh) }.reversed()
        compose.waitForIdle()
        assertTrue(top(compose.onNodeWithText("bob")) < top(compose.onNodeWithText("alice")))
    }

    @Test
    fun `the result of a scan is the only one read out`() {
        var scan by mutableStateOf<QrScan>(QrScan.Checking("alice"))
        show { QrScanCard(scan) }
        compose.mainClock.autoAdvance = false
        change { scan = QrScan.NoAnswer("alice") }
        repeat(6) {
            compose.mainClock.advanceTimeByFrame()
            val read = compose.onNodeWithText("label").fetchSemanticsNode().config[SemanticsProperties.Text]
            assertEquals(1, read.size)
        }
        compose.mainClock.autoAdvance = true
        compose.waitForIdle()
    }

    private fun person(name: String) = GroupContact(
        fingerprint = name,
        signingKey = null,
        nickname = name,
        groupSupport = GroupSupport.SUPPORTED,
        isOnMesh = true,
        nostrPubkeyHex = null
    )

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = "label"
            override fun getString(id: Int): String = "label"
            override fun getString(id: Int, vararg formatArgs: Any?): String = "label"
        }
    }
}
