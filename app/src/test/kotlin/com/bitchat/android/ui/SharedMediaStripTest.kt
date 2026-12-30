package com.bitchat.android.ui

import com.bitchat.android.ui.people.SharedMediaItem
import com.bitchat.android.ui.people.SharedMediaOpener
import com.bitchat.android.ui.people.SharedMediaStrip
import com.bitchat.android.ui.people.rememberSharedMediaOpener
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onFirst
import java.io.File
import com.bitchat.android.ui.media.PhotoCaption
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A tile shows the photo it opens, also after a newer one has pushed the others along. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class SharedMediaStripTest {
    private val compose = createComposeRule()
    private val folder = TemporaryFolder()
    private lateinit var view: View

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(folder)
        .around(compose)

    @Test
    fun `a new photo moves the others along`() {
        val older = photo("older", Color.RED)
        val newer = photo("newer", Color.BLUE)
        var media by mutableStateOf(listOf(older))
        show { media }
        waitForTiles(Color.RED)

        media = listOf(newer, older)

        waitForTiles(Color.BLUE, Color.RED)
    }

    @Test
    fun `the others glide along when a new photo arrives`() {
        val older = photo("older", Color.RED)
        val newer = photo("newer", Color.BLUE)
        var media by mutableStateOf(listOf(older))
        show { media }
        waitForTiles(Color.RED)
        fun lefts() = compose.onAllNodesWithContentDescription("label").fetchSemanticsNodes()
            .map { it.boundsInRoot.left }
        val first = lefts().single()

        compose.mainClock.autoAdvance = false
        compose.runOnUiThread { media = listOf(newer, older) }
        val frames = List(60) {
            compose.mainClock.advanceTimeByFrame()
            lefts().max()
        }

        assertEquals("the new one is first", first, lefts().min(), 1f)
        val steps = (listOf(first) + frames).zipWithNext { a, b -> b - a }
        assertTrue("$first, $frames", steps.max() < (frames.last() - first) * 0.4f)
        assertTrue(frames.last() > first)
    }

    @Test
    fun `a photo replaces one that could not be read`() {
        val broken = SharedMediaItem("broken", folder.newFile("broken.png").path, isPhoto = true, caption = PhotoCaption(sender = null, sentAtMs = 0))
        var media by mutableStateOf(listOf(broken))
        show { media }
        waitUntilFailed()

        media = listOf(photo("readable", Color.BLUE))

        waitForTiles(Color.BLUE)
    }

    @Test
    fun `an open photo stays when it or another one is deleted`() {
        val older = photo("older", Color.RED)
        val newer = photo("newer", Color.BLUE)
        var media by mutableStateOf(listOf(newer, older))
        lateinit var opener: SharedMediaOpener
        compose.setContent {
            CompositionLocalProvider(LocalResources provides labelResources()) {
                opener = rememberSharedMediaOpener(media)
            }
        }
        compose.runOnIdle { opener.open(older) }
        compose.waitForIdle()

        media = listOf(newer)
        compose.waitForIdle()

        compose.onAllNodesWithContentDescription("label").onFirst().assertExists()
        assertEquals(older, opener.openedPicture)
    }

    private fun show(media: () -> List<SharedMediaItem>) = compose.setContent {
        view = LocalView.current
        CompositionLocalProvider(LocalResources provides labelResources()) {
            SharedMediaStrip(media(), onShowAll = {})
        }
    }

    private fun waitForTiles(vararg colors: Int) = waitUntilDrawn { drawn, tiles ->
        tiles.map { drawn.getPixel(it.center.x.toInt(), it.center.y.toInt()) } == colors.toList()
    }

    /** The mark for a photo that cannot be read is the only thing drawn on its tile. */
    private fun waitUntilFailed() = waitUntilDrawn { drawn, tiles ->
        val tile = tiles.single()
        val x = tile.center.x.toInt()
        val rows = tile.top.toInt() + 2 until tile.bottom.toInt() - 2
        rows.any { drawn.getPixel(x, it) != drawn.getPixel(x, rows.first) }
    }

    private fun waitUntilDrawn(condition: (Bitmap, List<Rect>) -> Boolean) =
        compose.waitUntil(timeoutMillis = 10_000) {
            shadowOf(Looper.getMainLooper()).idle()
            val tiles = compose.onAllNodesWithContentDescription("label").fetchSemanticsNodes()
            val drawn = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            compose.runOnUiThread { view.draw(Canvas(drawn)) }
            condition(drawn, tiles.map { it.boundsInRoot })
        }

    private fun photo(id: String, color: Int): SharedMediaItem {
        val file: File = folder.newFile("$id.png")
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(color) }
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return SharedMediaItem(id, file.path, isPhoto = true, caption = PhotoCaption(sender = null, sentAtMs = 0))
    }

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
