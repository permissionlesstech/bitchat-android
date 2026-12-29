package com.bitchat.android.ui.globe

import android.app.Application
import android.content.ComponentName
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.State
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

/** The map goes on drawing while something on it eases, and no longer. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class GlobeViewRestTest {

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

    private val ink = Color.Black
    private val colors = GlobeColors(ink, ink, ink, ink, ink, ink, ink, ink, ink, ink, ink, ink)

    @Test
    fun `a settled globe stops redrawing`() {
        val state = GlobeState(0.5, 0.5, initialPrecision = 3, startZoomedOut = false)
        val cities = listOf(LandData.City("Somewhere", 0f, 0f, rank = 1, capital = true, megacity = false))
        lateinit var view: View
        compose.mainClock.autoAdvance = false
        compose.setContent {
            view = LocalView.current
            GlobeView(
                state = state,
                colors = colors,
                land = emptyList(),
                borders = emptyList(),
                cities = cities,
                labelTypeface = null,
                labelTypefaceBold = null,
                modifier = Modifier.size(300.dp)
            )
        }

        val canvas = Canvas(Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888))

        /** How many of the values the drawing reads change on their own, and so have it drawn again. */
        fun clocksRead(): Int {
            compose.mainClock.advanceTimeByFrame()
            val read = mutableSetOf<State<*>>()
            compose.runOnUiThread {
                Snapshot.observe(readObserver = { (it as? State<*>)?.let(read::add) }) { view.draw(canvas) }
            }
            val values = read.associateWith { it.value }
            compose.mainClock.advanceTimeByFrame()
            return values.count { (state, value) -> state.value != value }
        }

        // The crosshair, in its own layer.
        assertEquals(1, clocksRead())

        val selected = state.selectedGeohash
        compose.runOnUiThread { state.rotateBy(-120f, 0f) }
        assertNotEquals(selected, state.selectedGeohash)
        assertEquals("the map, too, while its cells ease", 2, clocksRead())
        compose.waitUntil(timeoutMillis = 10_000) { clocksRead() == 1 }
    }
}
