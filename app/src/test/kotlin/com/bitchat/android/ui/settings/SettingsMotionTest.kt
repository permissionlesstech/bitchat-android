package com.bitchat.android.ui.settings

import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import com.bitchat.android.core.ui.component.paper.itemMotion
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.ui.debug.debugCardItems
import com.bitchat.android.features.apk.ApkDownloader.DownloadPhase
import com.bitchat.android.features.apk.ShareableApkVariant
import com.bitchat.android.features.apk.UniversalApkManager.ApkSource
import com.bitchat.android.ui.settings.share.ApkDownloadProgressBar
import com.bitchat.android.ui.settings.share.ApkFailureMessage
import com.bitchat.android.ui.settings.share.ApkPreparationStatus
import com.bitchat.android.ui.settings.share.ApkUiEvent
import com.bitchat.android.ui.settings.share.PrepareApkControl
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

/** The cards of the settings and the row that prepares the app for sharing change over several frames. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SettingsMotionTest {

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

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun placeholderResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = "label"
        }
    }

    private fun top(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().top.value
    private fun bottom(tag: String) = compose.onNodeWithTag(tag).getUnclippedBoundsInRoot().bottom.value

    private fun <T> framesOf(sample: () -> T, change: () -> Unit): List<T> {
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        val frames = mutableListOf(sample())
        compose.runOnUiThread(change)
        repeat(30) {
            compose.mainClock.advanceTimeByFrame()
            frames += sample()
        }
        compose.mainClock.autoAdvance = true
        return frames
    }

    private fun assertGlides(frames: List<Float>, from: Float, to: Float) {
        assertEquals("starts at", from, frames.first(), 1f)
        assertEquals("ends at", to, frames.last(), 1f)
        val largest = frames.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest of ${to - from}: $frames", largest < abs(to - from) * 0.3f)
    }

    @Test
    fun cardThatOpensPushesTheNextOneWithoutBeingCovered() {
        var isOpen by mutableStateOf(false)
        var isThere by mutableStateOf(true)
        compose.setContent {
            val shown = rememberArrangedItems(isThere) { it }
            LazyColumn(Modifier.size(200.dp, 600.dp)) {
                if (shown.current) item(key = "row") { Box(itemMotion(shown).size(100.dp)) }
                item(key = "card") {
                    Column(itemMotion(shown).testTag("card")) {
                        Box(Modifier.size(50.dp))
                        PaperReveal(isOpen) { Box(Modifier.size(130.dp)) }
                    }
                }
                item(key = "next") { Box(itemMotion(shown).size(50.dp).testTag("next")) }
            }
        }
        val opening = framesOf({ bottom("card") to top("next") }) { isOpen = true }
        opening.forEach { (cardBottom, nextTop) -> assertEquals("$opening", cardBottom, nextTop, 1f) }
        assertGlides(opening.map { it.second }, 150f, 280f)
        // It does glide when an item goes, although that is out of the list at once.
        assertGlides(framesOf({ top("next") }) { isThere = false }, 280f, 180f)
    }

    /** The other tab of the settings is shorter, so the list cannot stay scrolled as far as it was. */
    @Test
    fun scrolledPageGlidesToAShorterTab() {
        var isLong by mutableStateOf(true)
        val state = LazyListState(firstVisibleItemIndex = 0, firstVisibleItemScrollOffset = 0)
        compose.setContent {
            val shown = rememberArrangedItems(isLong) { it }
            LazyColumn(Modifier.size(200.dp, 300.dp), state) {
                item(key = "tabs") { Box(itemMotion(shown).size(200.dp).testTag("tabs")) }
                val cards = if (shown.current) List(20) { "settings$it" } else listOf("info")
                cards.forEach { item(key = it) { Box(itemMotion(shown).size(100.dp).testTag(it)) } }
                item(key = "footer") { Box(itemMotion(shown).size(50.dp).testTag("footer")) }
            }
        }
        compose.runOnIdle { state.dispatchRawDelta(with(compose.density) { 150.dp.toPx() }) }
        assertGlides(framesOf({ top("tabs") }) { isLong = false }, -150f, -50f)
        assertEquals(0, compose.onAllNodesWithTag("settings0").fetchSemanticsNodes().size)
        assertEquals(250f, top("footer"), 1f)
    }

    @Test
    fun debugListTurnsFromItsEmptyTextIntoRowsOverTime() {
        var lines by mutableStateOf(emptyList<Int>())
        compose.setContent {
            val shown = rememberArrangedItems(lines) { it }
            LazyColumn(Modifier.size(300.dp, 900.dp)) {
                // What is on top keeps its place, so a new line pushes the others down.
                item(key = "header") { Box(itemMotion(shown).size(50.dp)) }
                debugCardItems("log", shown.current, key = { it }, emptyText = "", arranged = shown) { _, line ->
                    Box(Modifier.size(80.dp).testTag("line$line"))
                }
                item(key = "below") { Box(itemMotion(shown).size(50.dp).testTag("below")) }
            }
        }
        compose.waitForIdle()
        val empty = top("below")
        assertGlides(framesOf({ top("below") }) { lines = listOf(1, 2, 3) }, empty, 290f)
        assertGlides(framesOf({ top("line1") }) { lines = listOf(4, 1, 2, 3) }, 50f, 130f)

        // Lines that keep coming do not hold each other back.
        compose.mainClock.autoAdvance = false
        repeat(20) {
            compose.runOnIdle { lines = listOf(5 + it) + lines }
            compose.mainClock.advanceTimeByFrame()
        }
        val newest = (24 downTo 1).first { compose.onAllNodesWithTag("line$it").fetchSemanticsNodes().isNotEmpty() }
        assertTrue("newest is $newest of 24", newest >= 18)
    }

    @Test
    fun downloadBarMakesRoomAndComesToRest() {
        var status by mutableStateOf<ApkPreparationStatus>(ApkPreparationStatus.NotDownloaded)
        compose.setContent {
            Column(Modifier.width(200.dp)) {
                ApkDownloadProgressBar(status = status, progressPercent = 40)
                Box(Modifier.size(10.dp).testTag("below"))
            }
        }
        val shown = framesOf({ top("below") }) {
            status = ApkPreparationStatus.Downloading(DownloadPhase.Transferring)
        }
        assertGlides(shown, 0f, 13f)
        // A pause keeps the bar where it is.
        val paused = framesOf({ top("below") }) {
            status = ApkPreparationStatus.Resumable(40, ApkFailureMessage(0))
        }
        assertEquals(setOf(13f), paused.toSet())
        assertGlides(framesOf({ top("below") }) { status = ApkPreparationStatus.NotDownloaded }, 13f, 0f)
        compose.waitForIdle()
    }

    @Test
    fun controlOnItsWayOutDoesNothing() {
        val events = mutableListOf<ApkUiEvent>()
        var status by mutableStateOf<ApkPreparationStatus>(
            ApkPreparationStatus.Ready("1", 1, ApkSource.DOWNLOADED, ShareableApkVariant.UNIVERSAL)
        )
        compose.setContent {
            CompositionLocalProvider(LocalResources provides placeholderResources()) {
                Box(Modifier.fillMaxWidth().height(48.dp)) { PrepareApkControl(status, events::add) }
            }
        }
        compose.onNode(hasClickAction()).performClick()
        assertEquals(listOf<ApkUiEvent>(ApkUiEvent.DeleteClicked), events)

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { status = ApkPreparationStatus.NotDownloaded }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNode(hasClickAction()).performClick()
        compose.mainClock.advanceTimeBy(500)
        assertEquals(1, events.size)
        compose.onNode(hasClickAction()).assertDoesNotExist()
    }
}
