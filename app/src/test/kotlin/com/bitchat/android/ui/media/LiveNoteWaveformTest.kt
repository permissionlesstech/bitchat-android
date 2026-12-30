package com.bitchat.android.ui.media

import android.app.Application
import android.content.ComponentName
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.v2.createComposeRule
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** A note heard live changes files under its row, and the row shows the waveform of the last one. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveNoteWaveformTest {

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

    private var path by mutableStateOf("live")
    private var shown = emptyList<Float>()

    private fun showNote(read: suspend (String) -> FloatArray?) = compose.setContent {
        shown = rememberWaveform(path, read)
    }

    private fun waveform(level: Float) = FloatArray(120) { level }

    private fun assertShows(level: Float) =
        compose.runOnIdle { assertEquals(waveform(level).asList(), shown) }

    @Test
    fun `a note that could not be read while live shows its waveform once finished`() {
        showNote { if (it == "finished") waveform(0.5f) else null }
        compose.runOnIdle { assertEquals(emptyList<Float>(), shown) }

        path = "finished"

        assertShows(0.5f)
    }

    @Test
    fun `the start of a live note gives way to the finished waveform`() {
        showNote { waveform(if (it == "finished") 0.5f else 0.1f) }
        assertShows(0.1f)

        path = "finished"

        assertShows(0.5f)
    }

    @Test
    fun `the start of a live note stays until the finished waveform is read`() {
        val finished = CompletableDeferred<FloatArray>()
        showNote { if (it == "finished") finished.await() else waveform(0.1f) }
        assertShows(0.1f)

        path = "finished"
        assertShows(0.1f)

        finished.complete(waveform(0.5f))
        assertShows(0.5f)
    }

    @Test
    fun `a live waveform that is read late does not replace the finished one`() {
        val live = CompletableDeferred<FloatArray>()
        showNote { if (it == "finished") waveform(0.5f) else live.await() }
        compose.waitForIdle()

        path = "finished"
        compose.waitForIdle()
        live.complete(waveform(0.1f))

        assertShows(0.5f)
    }
}
