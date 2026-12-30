package com.bitchat.android.ui

import com.bitchat.android.ui.chat.EmptyConversation
import com.bitchat.android.ui.chat.MissingAccessSection
import com.bitchat.android.ui.people.NetworkRow
import com.bitchat.android.ui.people.PeerUnreadBadge
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.FakeReadinessSource
import com.bitchat.android.onboarding.NearbyStatus
import com.bitchat.android.onboarding.PromptHistory
import com.bitchat.android.onboarding.testGate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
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

/** What comes and goes around a chat and in the list of chats, frame by frame. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ChatChromeMotionTest {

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

    private fun bounds(tag: String): DpRect = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot()

    private fun isShown(text: String) = compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()

    /** What [read] says on every frame from the [change] until all is still. */
    private fun <T> framesOf(change: () -> Unit, read: () -> T): List<T> {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(read())
        compose.runOnUiThread(change)
        repeat(60) {
            compose.mainClock.advanceTimeByFrame()
            shadowOf(Looper.getMainLooper()).idle()
            frames += read()
        }
        compose.mainClock.autoAdvance = true
        return frames
    }

    private fun assertGlides(frames: List<Float>) {
        val distance = kotlin.math.abs(frames.last() - frames.first())
        assertTrue("moves: $frames", distance > 5f)
        val largest = frames.zipWithNext { a, b -> kotlin.math.abs(b - a) }.max()
        assertTrue("largest step $largest of $distance: $frames", largest < distance * 0.35f)
    }

    @Test
    fun `an empty chat turns from one message into the other without going blank`() {
        var isAlone by mutableStateOf(true)
        compose.setContent {
            Box(Modifier.size(300.dp, 500.dp)) {
                EmptyConversation(
                    title = if (isAlone) "nobody nearby" else "no messages",
                    contentPadding = PaddingValues(),
                    action = if (isAlone) ({ Text("channels") }) else null,
                    leading = if (isAlone) ({ Text("mesh") }) else ({ Text("bubble") })
                )
            }
        }
        val frames = framesOf({ isAlone = false }) {
            listOf("nobody nearby", "channels", "mesh").count(::isShown) to
                listOf("no messages", "bubble").count(::isShown)
        }
        assertTrue("$frames", frames.all { (old, new) -> old == 3 || new == 2 })
        assertTrue("both at once: $frames", frames.any { (old, new) -> old == 3 && new == 2 })
        assertEquals(0 to 2, frames.last())
    }

    @Test
    fun `the text beside an unread count makes room over time and never sees a zero`() {
        var count by mutableIntStateOf(0)
        compose.setContent {
            Row(Modifier.width(200.dp)) {
                Box(Modifier.weight(1f).height(20.dp).testTag("preview"))
                PeerUnreadBadge(count = count, gap = 8.dp)
            }
        }
        fun change(to: Int) = framesOf({ count = to }) { bounds("preview").right.value to isShown("0") }

        for (step in listOf(3, 0)) {
            val frames = change(step)
            assertGlides(frames.map { it.first })
            assertTrue("$frames", frames.none { it.second })
        }
        assertEquals(200f, bounds("preview").right.value, 0.5f)
    }

    @Test
    fun `a row makes room for its second line over time`() {
        var details by mutableStateOf<String?>(null)
        compose.setContent {
            Column(Modifier.width(300.dp)) {
                NetworkRow(
                    avatar = { Box(Modifier.size(44.dp)) },
                    details = details?.let { text -> { Text(text, Modifier.height(100.dp)) } }
                ) { Text("alice", Modifier.height(20.dp)) }
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        assertGlides(framesOf({ details = "out of range" }) { bounds("below").top.value })
        assertGlides(framesOf({ details = null }) { bounds("below").top.value })
    }

    /** The rows ease to their places themselves, while what is above them eases its height. */
    @Test
    fun `rows follow the search field and the nearby card that fold away above them`() {
        var isShown by mutableStateOf(true)
        compose.setContent {
            LazyColumn(Modifier.size(300.dp, 400.dp)) {
                item(key = "search") {
                    PaperReveal(isShown) { Box(Modifier.fillMaxWidth().height(60.dp)) }
                }
                items(count = 3, key = { it }) {
                    Box(Modifier.animateItem().fillMaxWidth().height(50.dp).testTag("row$it"))
                }
            }
        }
        for (step in listOf(false, true)) {
            val frames = framesOf({ isShown = step }) { bounds("row0").top.value }
            assertGlides(frames)
            assertEquals(if (step) 60f else 0f, frames.last(), 1f)
        }
    }

    @Test
    fun `what the settings miss folds away row by row, the last one with its heading`() {
        val app = RuntimeEnvironment.getApplication()
        val readiness = FakeReadinessSource().apply {
            nearby = NearbyStatus.BLUETOOTH_OFF
            notificationsMissing = true
        }
        // App strings are not packaged in local tests.
        @Suppress("DEPRECATION")
        val labels = object : Resources(app.assets, app.resources.displayMetrics, app.resources.configuration) {
            override fun getText(id: Int): CharSequence = "label"
        }
        val scope = CoroutineScope(Dispatchers.Main)
        val gate = testGate(readiness, scope).also { it.startIfNeeded() }
        val viewModel = AccessPromptsViewModel(
            gate, readiness, PromptHistory(app) { 0L }, MutableStateFlow(emptyList()), emptyFlow()
        )
        compose.setContent {
            CompositionLocalProvider(LocalResources provides labels) {
                Column(Modifier.width(360.dp)) {
                    MissingAccessSection(viewModel)
                    Box(Modifier.size(10.dp).testTag("below"))
                }
            }
        }
        fun after(change: () -> Unit) = framesOf({ change(); viewModel.refresh() }) { bounds("below").top.value }

        val first = after { readiness.nearby = NearbyStatus.READY }
        assertGlides(first)
        assertTrue("the other row stays: $first", first.last() > 60f)
        val last = after {
            readiness.notificationsMissing = false
            readiness.batteryOptimized = false
        }
        assertGlides(last)
        assertEquals(0f, last.last(), 0.5f)
        scope.cancel()
    }
}
