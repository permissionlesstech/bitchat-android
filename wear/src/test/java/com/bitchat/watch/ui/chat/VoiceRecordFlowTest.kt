package com.bitchat.watch.ui.chat

import android.Manifest
import android.app.Application
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.center
import androidx.wear.compose.material3.AppScaffold
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.watch.ui.TapSafeLiveTarget
import com.bitchat.watch.ui.WearMotionRule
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
    private var caughtEnough = true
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
            note.takeUnless { _ -> it.getArgument(0) || !caughtEnough }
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

    @Test
    fun `sliding up while holding cancels, also when the limit comes first`() {
        ui.hold(MIC, 800, CENTER_TOP)
        assertNotNull(ui.boundsOf("Lift to cancel"))
        ui.lift(CENTER_TOP)
        assertFalse(voice.isOpen)

        ui.hold(MIC, 800, CENTER_TOP)
        ui.frames((MAX_VOICE_NOTE_MS / 16).toInt())
        assertFalse(voice.isOpen)
        assertFalse(isMicOpen)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a touch the system takes away sends nothing`() {
        ui.loseTouch(ui.hold(MIC, 800))
        assertFalse(voice.isOpen)
        assertFalse(isMicOpen)
        assertTrue(sent.isEmpty())
    }

    @Test
    fun `a second finger does not end the hold`() {
        val held = ui.hold(MIC, 800)
        ui.tapWithSecondFinger(held, CENTER_TOP)
        assertTrue(isMicOpen)
        ui.lift(held)
        assertEquals(1, sent.size)
    }

    @Test
    fun `a recorder that caught too little waits for another start`() {
        ui.press(MIC)
        ui.press(START)
        ui.frames(20)
        caughtEnough = false
        ui.press(SEND)
        assertWaits()
    }

    @Test
    fun `a screen reader meets named buttons, and only those on top`() {
        assertEquals(setOf("Type message", MIC), ui.clickable().toSet())
        ui.press(MIC)
        assertEquals(setOf(START, "Cancel"), ui.clickable().toSet())
        ui.press("Cancel")
        assertEquals(setOf("Type message", MIC), ui.clickable().toSet())
    }

    @Test
    fun `others hear nothing of a tap, and all of a longer recording`() {
        var now = 0L
        val heard = mutableListOf<Int>()
        fun target() = TapSafeLiveTarget({ heard += it[0].toInt() }, { now })
        val tap = target()
        tap.send(byteArrayOf(1))
        now = 120
        tap.send(byteArrayOf(2))
        assertTrue(heard.isEmpty())

        val spoken = target()
        spoken.send(byteArrayOf(3))
        now += TapSafeLiveTarget.HOLD_BACK_MS
        spoken.send(byteArrayOf(4))
        spoken.send(byteArrayOf(5))
        assertEquals(listOf(3, 4, 5), heard)
    }

    private companion object {
        /** On the big button, in pixels. */
        val CENTER_TOP = Offset(192f, 130f)

        const val MIC = "Record voice message"
        const val START = "Start recording"
        const val SEND = "Send"
    }
}
