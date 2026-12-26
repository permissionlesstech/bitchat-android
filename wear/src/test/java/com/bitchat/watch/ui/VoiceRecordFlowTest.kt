package com.bitchat.watch.ui

import android.Manifest
import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.wear.compose.material3.AppScaffold
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.watch.ui.theme.BitchatWearTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.any
import org.mockito.kotlin.doAnswer
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Both ways to record a voice note: holding the microphone, and tapping it. */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35],
    application = Application::class,
    qualifiers = "w192dp-h192dp-round-watch-xhdpi",
    // A sandbox of its own, see WearMotionTest.
    instrumentedPackages = ["com.bitchat.watch.ui.record.sandbox"],
)
class VoiceRecordFlowTest {

    @get:Rule
    val ui = WearMotionRule()

    private lateinit var voice: VoiceNoteController
    private val note = File("synthetic-note.m4a")
    private val sent = mutableListOf<String>()
    private var micWorks = true
    private var isMicOpen = false
    private var starts = 0
    private var keyboardOpened = 0

    private val recorder = mock<VoiceRecorder> {
        on { start() } doAnswer {
            starts++
            isMicOpen = micWorks
            note.takeIf { micWorks }
        }
        on { stop(any()) } doAnswer {
            isMicOpen = false
            note.takeUnless { _ -> it.getArgument(0) }
        }
    }

    @Before
    fun showChat() {
        shadowOf(RuntimeEnvironment.getApplication()).grantPermissions(Manifest.permission.RECORD_AUDIO)
        ui.show {
            voice = rememberVoiceNoteController({ recorder }, { sent += it })
            BitchatWearTheme {
                AppScaffold {
                    ChatScaffold(
                        timeline = emptyList(),
                        myPeerID = "me",
                        emptyText = "No messages yet",
                        voice = voice,
                        onOpenImage = {},
                        header = {},
                        actionBar = { ChatActionBar(onKeyboard = { keyboardOpened++ }, voice = voice) },
                    )
                }
            }
        }
    }

    private fun assertWaits() {
        assertEquals(VoiceRecordPhase.READY, voice.phase)
        assertFalse("the microphone is off", isMicOpen)
        assertTrue("nothing is sent", sent.isEmpty())
    }

    @Test
    fun `a quick tap opens the view, the next tap records and the one after sends`() {
        ui.press(MIC)
        assertWaits()
        assertNotNull(ui.boundsOf("Tap to record"))

        ui.press(START)
        assertTrue(isMicOpen)
        assertNotNull(ui.boundsOf("Tap to send"))
        ui.frames(60)
        assertTrue("goes on without a finger", isMicOpen)

        ui.press(SEND)
        assertEquals(listOf(note.absolutePath), sent)
        assertFalse(isMicOpen)
        assertFalse(voice.isOpen)
    }

    @Test
    fun `holding still records and sends on release`() {
        ui.press(MIC, holdMs = 1_200)
        assertEquals(1, sent.size)
        assertFalse(voice.isOpen)
    }

    @Test
    fun `a flick that begins on the microphone opens nothing`() {
        ui.press(MIC, moveBy = Offset(0f, -60f))
        assertFalse(voice.isOpen)
        assertFalse(isMicOpen)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `sending too early waits for another start`() {
        ui.press(MIC)
        voice.tap()
        ui.frames(6)
        voice.tap()
        assertWaits()
    }

    @Test
    fun `the cross and back close the view and throw the recording away`() {
        ui.press(MIC)
        ui.press("Cancel")
        assertFalse(voice.isOpen)

        ui.press(MIC)
        ui.press(START)
        ui.frames(60)
        ui.back()
        assertFalse(voice.isOpen)
        assertFalse(isMicOpen)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a recording without a finger is sent at the limit`() {
        ui.press(MIC)
        ui.press(START)
        ui.frames((MAX_VOICE_NOTE_MS / 16).toInt() + 10)
        assertEquals(1, sent.size)
        assertFalse(voice.isOpen)
    }

    @Test
    fun `the microphone closes when the app leaves the display`() {
        ui.press(MIC)
        ui.press(START)
        assertTrue(isMicOpen)
        ui.leave()
        assertFalse(isMicOpen)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a microphone that does not open says so and can be tried again`() {
        micWorks = false
        ui.press(MIC)
        assertWaits()
        assertNotNull(ui.boundsOf("Mic unavailable"))
        micWorks = true
        ui.press(START)
        assertTrue(isMicOpen)
        assertEquals(2, starts)
    }

    @Test
    fun `the open view keeps touches from the chat below`() {
        val keyboard = ui.boundsOf("Type message")!!.center
        ui.press(MIC)
        ui.pressAt(keyboard)
        assertEquals(0, keyboardOpened)
        assertWaits()
    }

    @Test
    fun `starting moves nothing but the bars and the clock`() {
        ui.press(MIC)
        val before = listOf(START, "Cancel").map { ui.boundsOf(it)!!.center }
        val label = ui.boundsOf("Tap to record")!!.top
        ui.press(START)
        assertEquals(before, listOf(SEND, "Cancel").map { ui.boundsOf(it)!!.center })
        assertEquals(label, ui.boundsOf("Tap to send")!!.top, 0.5f)
    }

    private companion object {
        const val MIC = "Record voice message"
        const val START = "Start recording"
        const val SEND = "Send"
    }
}
