package com.bitchat.android.ui

import com.bitchat.android.ui.composer.MaxRecordingMs
import com.bitchat.android.ui.composer.VoiceRecordButton
import android.Manifest
import android.app.Application
import android.content.ComponentName
import android.content.res.Resources
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import com.bitchat.android.features.voice.VoiceRecorder
import java.io.File
import java.time.Duration
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

/** The composer's microphone: a tap opens the walkie-talkie, a long-press records inline. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class VoiceRecordButtonGestureTest {

    private val compose = createComposeRule()

    @get:Rule
    val rules: RuleChain = RuleChain
        .outerRule(object : ExternalResource() {
            override fun before() {
                val app = RuntimeEnvironment.getApplication()
                shadowOf(app).grantPermissions(Manifest.permission.RECORD_AUDIO)
                shadowOf(app.packageManager)
                    .addActivityIfNotPresent(ComponentName(app, ComponentActivity::class.java))
            }
        })
        .around(compose)

    private val events = mutableListOf<String>()
    private val stopCanceledArgs = mutableListOf<Boolean>()
    private lateinit var view: View
    private var slidesToCancel = false
    private lateinit var noteFile: File

    /** Local JVM tests do not package app resources, so every label resolves to a placeholder. */
    private fun labelResources(): Resources {
        val base = RuntimeEnvironment.getApplication().resources
        @Suppress("DEPRECATION")
        return object : Resources(base.assets, base.displayMetrics, base.configuration) {
            override fun getText(id: Int): CharSequence = "label"
        }
    }

    private fun setContent(hasWalkieTalkie: Boolean = true) {
        stopCanceledArgs.clear()
        noteFile = File(RuntimeEnvironment.getApplication().cacheDir, "note.m4a").apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val recorder = mock<VoiceRecorder> {
            on { start() } doReturn noteFile
            on { stop(any()) }.thenAnswer { invocation ->
                val canceled = invocation.getArgument<Boolean>(0)
                stopCanceledArgs += canceled
                if (canceled) {
                    noteFile.delete()
                    null
                } else {
                    noteFile
                }
            }
        }
        compose.setContent {
            view = LocalView.current
            CompositionLocalProvider(LocalResources provides labelResources()) {
                VoiceRecordButton(
                    modifier = Modifier.testTag("mic"),
                    recorderFactory = { recorder },
                    onOpenWalkieTalkie = if (hasWalkieTalkie) {
                        { events += "walkie" }
                    } else null,
                    onStart = { events += "start" },
                    onAmplitude = { _, _ -> },
                    onFull = { events += "full" },
                    onFinish = { events += "finish" },
                    shouldCancel = { slidesToCancel },
                    onCancel = { events += "cancel" },
                    onHoldNeeded = { events += "hint" }
                )
            }
        }
        compose.waitForIdle()
        // Presses are ignored while the button is still animating in.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
    }

    private fun press(holdMs: (longPressMs: Long) -> Long) {
        compose.onNodeWithTag("mic").performTouchInput {
            down(center)
            advanceEventTime(holdMs(viewConfiguration.longPressTimeoutMillis))
            up()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test
    fun `a tap opens the walkie-talkie without recording`() {
        setContent()
        press { 50 }
        assertEquals(listOf("walkie"), events)
    }

    @Test
    fun `a slow tap is still a tap`() {
        setContent()
        press { longPress -> longPress - 50 }
        assertEquals(listOf("walkie"), events)
    }

    @Test
    fun `a long-press records inline and never opens the walkie-talkie`() {
        setContent()
        press { longPress -> longPress + 300 }
        assertEquals(listOf("start", "finish"), events)
        assertEquals(listOf(false), stopCanceledArgs)
    }

    @Test
    fun `cancelling the touch mid-recording discards the audio instead of sending`() {
        setContent()
        compose.onNodeWithTag("mic").performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 300)
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        assertEquals(listOf("start"), events)

        compose.onNodeWithTag("mic").performTouchInput { cancel() }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()

        assertEquals(listOf("start", "cancel"), events)
        assertEquals(listOf(true), stopCanceledArgs)
        assertEquals(false, noteFile.exists())
    }

    @Test
    fun `without a walkie-talkie a tap says to hold and a long-press still records`() {
        setContent(hasWalkieTalkie = false)
        press { 50 }
        assertEquals(listOf("hint"), events)
        press { longPress -> longPress + 300 }
        assertEquals(listOf("hint", "start", "finish"), events)
    }

    /** Holds the microphone until the recording has reached its limit. */
    private fun holdUntilFull() {
        val mic = compose.onNodeWithTag("mic")
        mic.performTouchInput {
            down(center)
            advanceEventTime(viewConfiguration.longPressTimeoutMillis + 50)
            move()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
        ShadowSystemClock.advanceBy(Duration.ofMillis(MaxRecordingMs))
        compose.mainClock.advanceTimeBy(1_000)
        compose.waitForIdle()
    }

    @Test
    fun `a full recording is not sent before the finger lifts`() {
        setContent()
        holdUntilFull()
        assertEquals(listOf("start", "full"), events)

        compose.onNodeWithTag("mic").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("start", "full", "finish"), events)
    }

    @Test
    fun `a full recording can still be cancelled`() {
        setContent()
        holdUntilFull()
        slidesToCancel = true

        compose.onNodeWithTag("mic").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("start", "full", "cancel"), events)
    }

    @Test
    fun `the finger landing gives haptic feedback before the press resolves`() {
        setContent()
        compose.onNodeWithTag("mic").performTouchInput { down(center) }
        assertEquals(HapticFeedbackConstants.VIRTUAL_KEY, shadowOf(view).lastHapticFeedbackPerformed())
        assertEquals(emptyList<String>(), events)
        compose.onNodeWithTag("mic").performTouchInput { cancel() }
    }

    @Test
    fun `screen readers can open the walkie-talkie`() {
        setContent()
        compose.onNodeWithTag("mic").performSemanticsAction(SemanticsActions.OnClick)
        assertEquals(listOf("walkie"), events)
    }

    @Test
    fun `screen readers are offered no action where there is no walkie-talkie`() {
        setContent(hasWalkieTalkie = false)
        compose.onNodeWithTag("mic")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsActions.OnClick))
    }
}
