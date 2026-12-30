package com.bitchat.android.ui.walkie

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class WalkieTransmitterTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class FakeRecorder(
        private val file: File?,
        override val isLive: Boolean = true,
        private val amplitude: Int = 8_000,
        override val burstIDHex: String? = null,
        override val lastDurationMs: Long = 0L,
        override val streamedLiveOverMesh: Boolean = isLive
    ) : WalkieRecorder {
        var starts = 0
        var polls = 0
        val stops = mutableListOf<Boolean>()
        var onFinishInput: (() -> Unit)? = null
        var onStop: (() -> Unit)? = null

        override fun start(): File? {
            starts++
            return file
        }

        override fun pollAmplitude(): Int {
            polls++
            return amplitude
        }

        override fun finishInput() {
            onFinishInput?.invoke()
        }

        override fun stop(canceled: Boolean): File? {
            onStop?.invoke()
            stops += canceled
            if (canceled) file?.delete()
            return if (canceled) null else file
        }
    }

    private class Harness(scope: TestScope, val recorder: FakeRecorder) {
        val sent = mutableListOf<String>()
        val transmitter = WalkieTransmitter(
            scope = scope.backgroundScope,
            recorderFactory = { recorder },
            onSend = { sent += it },
            ioDispatcher = StandardTestDispatcher(scope.testScheduler),
            clock = { scope.testScheduler.currentTime }
        )
        val outcomes = mutableListOf<WalkieOutcome>()

        init {
            scope.backgroundScope.launch { transmitter.outcomes.toList(outcomes) }
        }
    }

    private fun note(): File = folder.newFile("voice_note.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

    @Test
    fun holdingThenReleasingSendsTheNoteAfterTheTail() = runTest {
        val h = Harness(this, FakeRecorder(note()))
        assertTrue(h.transmitter.press())
        runCurrent()
        val onAir = h.transmitter.state.value as WalkieTransmitState.OnAir
        assertTrue(onAir.isLive)

        advanceTimeBy(2_000)
        assertTrue(h.transmitter.micLevel.value > 0f)
        h.transmitter.release(cancel = false)
        runCurrent()
        assertTrue(h.transmitter.state.value is WalkieTransmitState.Sending)
        assertTrue("nothing is sent before the tail is captured", h.sent.isEmpty())

        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()
        assertEquals(listOf(false), h.recorder.stops)
        assertEquals(1, h.sent.size)
        assertEquals(listOf(WalkieOutcome.SENT), h.outcomes)
        assertEquals(WalkieTransmitState.Idle, h.transmitter.state.value)
        assertEquals(0f, h.transmitter.micLevel.value)
    }

    @Test
    fun slidingAwayCancelsWithoutTailOrSend() = runTest {
        val file = note()
        val h = Harness(this, FakeRecorder(file))
        h.transmitter.press()
        runCurrent()
        advanceTimeBy(2_000)
        h.transmitter.release(cancel = true)
        runCurrent()

        assertEquals(listOf(true), h.recorder.stops)
        assertTrue(h.sent.isEmpty())
        assertFalse(file.exists())
        assertEquals(listOf(WalkieOutcome.CANCELED), h.outcomes)
        assertEquals(WalkieTransmitState.Idle, h.transmitter.state.value)
    }

    @Test
    fun aTapIsTooShortAndItsAudioIsDiscarded() = runTest {
        val file = note()
        val h = Harness(this, FakeRecorder(file, isLive = false))
        h.transmitter.press()
        runCurrent()
        h.transmitter.release(cancel = false)
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertTrue(h.sent.isEmpty())
        assertFalse(file.exists())
        assertEquals(listOf(WalkieOutcome.TOO_SHORT), h.outcomes)
    }

    @Test
    fun theReleaseTailDoesNotLiftAShortHoldOverTheMinimum() = runTest {
        val file = note()
        val h = Harness(this, FakeRecorder(file))
        h.transmitter.press()
        runCurrent()
        // Held for less than the minimum, but hold + tail would pass it.
        advanceTimeBy(WalkieTalkieRules.MIN_TRANSMISSION_MS - WalkieTalkieRules.RELEASE_TAIL_MS + 100)
        h.transmitter.release(cancel = false)
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertTrue(h.sent.isEmpty())
        assertFalse(file.exists())
        assertEquals("a short hold closes as canceled so live listeners drop it", listOf(true), h.recorder.stops)
        assertEquals(listOf(WalkieOutcome.TOO_SHORT), h.outcomes)
    }

    @Test
    fun aHoldThatReachesTheCapIsSentOnItsOwn() = runTest {
        val h = Harness(this, FakeRecorder(note()))
        h.transmitter.press()
        runCurrent()
        advanceTimeBy(WalkieTalkieRules.MAX_TRANSMISSION_MS + WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertEquals(1, h.sent.size)
        assertEquals(listOf(WalkieOutcome.SENT_AT_LIMIT), h.outcomes)
        // A late release from the still-held finger is harmless.
        h.transmitter.release(cancel = false)
        runCurrent()
        assertEquals(1, h.sent.size)
    }

    @Test
    fun aMicrophoneThatWillNotOpenFailsClosed() = runTest {
        val h = Harness(this, FakeRecorder(file = null))
        h.transmitter.press()
        runCurrent()

        assertEquals(listOf(true), h.recorder.stops)
        assertEquals(listOf(WalkieOutcome.FAILED), h.outcomes)
        assertEquals(WalkieTransmitState.Idle, h.transmitter.state.value)
    }

    @Test
    fun aSecondPressWhileOnAirIsIgnored() = runTest {
        val h = Harness(this, FakeRecorder(note()))
        assertTrue(h.transmitter.press())
        runCurrent()
        assertFalse(h.transmitter.press())
        assertEquals(1, h.recorder.starts)
    }

    @Test
    fun releasingBeforeTheMicrophoneOpensStillClosesIt() = runTest {
        val h = Harness(this, FakeRecorder(note()))
        h.transmitter.press()
        h.transmitter.release(cancel = true)
        runCurrent()

        assertEquals(1, h.recorder.starts)
        assertEquals(listOf(true), h.recorder.stops)
        assertEquals(listOf(WalkieOutcome.CANCELED), h.outcomes)
    }

    @Test
    fun leavingTheScreenMidHoldClosesTheMicrophoneAndDropsTheAudio() = runTest {
        val file = note()
        val recorder = FakeRecorder(file)
        val hostScope = TestScope(testScheduler)
        val sent = mutableListOf<String>()
        val transmitter = WalkieTransmitter(
            scope = hostScope,
            recorderFactory = { recorder },
            onSend = { sent += it },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = { testScheduler.currentTime }
        )
        transmitter.press()
        runCurrent()
        advanceTimeBy(1_500)

        hostScope.cancel()
        runCurrent()

        assertEquals(listOf(true), recorder.stops)
        assertTrue(sent.isEmpty())
        assertFalse(file.exists())
        assertEquals(WalkieTransmitState.Idle, transmitter.state.value)
    }

    @Test
    fun onSendClipReceivesRecordedClipMetadataForInternetAndMeshSessions() = runTest {
        val internetFile = note()
        val internetRecorder = FakeRecorder(
            file = internetFile,
            isLive = false,
            burstIDHex = "0102030405060708",
            lastDurationMs = 2_350L,
            streamedLiveOverMesh = false
        )
        val legacySent = mutableListOf<String>()
        val clips = mutableListOf<WalkieRecordedClip>()
        val transmitter = WalkieTransmitter(
            scope = backgroundScope,
            recorderFactory = { internetRecorder },
            onSend = { legacySent += it },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = { testScheduler.currentTime },
            onSendClip = { clips += it }
        )

        transmitter.press()
        runCurrent()
        advanceTimeBy(2_000)
        transmitter.release(cancel = false)
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertTrue("onSendClip supersedes legacy onSend", legacySent.isEmpty())
        assertEquals(
            listOf(
                WalkieRecordedClip(
                    filePath = internetFile.absolutePath,
                    burstIDHex = "0102030405060708",
                    durationMs = 2_350L,
                    streamedLiveOverMesh = false
                )
            ),
            clips
        )
    }

    @Test
    fun onSendClipFallsBackToElapsedHoldDurationWhenRecorderReportsZero() = runTest {
        val file = note()
        val recorder = FakeRecorder(
            file = file,
            isLive = true,
            burstIDHex = "aabbccddeeff0011",
            lastDurationMs = 0L,
            streamedLiveOverMesh = true
        )
        val clips = mutableListOf<WalkieRecordedClip>()
        val transmitter = WalkieTransmitter(
            scope = backgroundScope,
            recorderFactory = { recorder },
            ioDispatcher = StandardTestDispatcher(testScheduler),
            clock = { testScheduler.currentTime },
            onSendClip = { clips += it }
        )

        transmitter.press()
        runCurrent()
        advanceTimeBy(1_500)
        transmitter.release(cancel = false)
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        val clip = clips.single()
        assertEquals(file.absolutePath, clip.filePath)
        assertEquals("aabbccddeeff0011", clip.burstIDHex)
        assertTrue(clip.streamedLiveOverMesh)
        assertTrue("fallback duration should reflect hold time", clip.durationMs >= 1_500L)
    }

    @Test
    fun cancellingDuringSendingTailDiscardsAudioWithoutSending() = runTest {
        val file = note()
        val h = Harness(this, FakeRecorder(file))

        h.transmitter.press()
        runCurrent()
        advanceTimeBy(2_000)
        h.transmitter.release(cancel = false)
        runCurrent()
        assertTrue(h.transmitter.state.value is WalkieTransmitState.Sending)

        advanceTimeBy(100)
        h.transmitter.cancel()
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertEquals(listOf(true), h.recorder.stops)
        assertTrue(h.sent.isEmpty())
        assertTrue(h.outcomes.isEmpty())
        assertFalse(file.exists())
        assertEquals(WalkieTransmitState.Idle, h.transmitter.state.value)
        assertTrue(h.transmitter.press())
    }

    @Test
    fun cancellingDuringOnAirStopsMeteringAndDropsAudioSilently() = runTest {
        val file = note()
        val h = Harness(this, FakeRecorder(file))

        h.transmitter.press()
        runCurrent()
        advanceTimeBy(500)
        val pollsBeforeCancel = h.recorder.polls
        assertTrue(pollsBeforeCancel > 0)

        h.transmitter.cancel()
        runCurrent()
        advanceTimeBy(1_000)

        assertEquals(pollsBeforeCancel, h.recorder.polls)
        assertEquals(0f, h.transmitter.micLevel.value)
        assertEquals(listOf(true), h.recorder.stops)
        assertTrue(h.sent.isEmpty())
        assertTrue(h.outcomes.isEmpty())
        assertFalse(file.exists())
        assertEquals(WalkieTransmitState.Idle, h.transmitter.state.value)
    }

    @Test
    fun cancellingBeforeStartOrDuringFinalizationResetsToIdleWithoutSending() = runTest {
        val preStart = Harness(this, FakeRecorder(note()))
        assertTrue(preStart.transmitter.press())
        preStart.transmitter.cancel()
        runCurrent()

        assertEquals(0, preStart.recorder.starts)
        assertTrue(preStart.sent.isEmpty())
        assertTrue(preStart.outcomes.isEmpty())
        assertEquals(WalkieTransmitState.Idle, preStart.transmitter.state.value)

        // Cancelling while finishInput() drains the live encoder must still stop as canceled (live CANCELED, not END).
        val drainFile = folder.newFile("voice_note_drain.m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val midDrainRecorder = FakeRecorder(drainFile)
        val midDrain = Harness(this, midDrainRecorder)
        midDrainRecorder.onFinishInput = { midDrain.transmitter.cancel() }

        assertTrue(midDrain.transmitter.press())
        runCurrent()
        advanceTimeBy(2_000)
        midDrain.transmitter.release(cancel = false)
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertEquals(listOf(true), midDrain.recorder.stops)
        assertTrue(midDrain.sent.isEmpty())
        assertTrue(midDrain.outcomes.isEmpty())
        assertFalse(drainFile.exists())
        assertEquals(WalkieTransmitState.Idle, midDrain.transmitter.state.value)

        // Cancelling after finishInput() while stop() is already running must still drop the file without sending.
        val stopFile = folder.newFile("voice_note_stop.m4a").apply { writeBytes(byteArrayOf(4, 5, 6)) }
        val midStopRecorder = FakeRecorder(stopFile)
        val midStop = Harness(this, midStopRecorder)
        midStopRecorder.onStop = { midStop.transmitter.cancel() }

        assertTrue(midStop.transmitter.press())
        runCurrent()
        advanceTimeBy(2_000)
        midStop.transmitter.release(cancel = false)
        advanceTimeBy(WalkieTalkieRules.RELEASE_TAIL_MS + 1)
        runCurrent()

        assertEquals(listOf(false), midStop.recorder.stops)
        assertTrue(midStop.sent.isEmpty())
        assertTrue(midStop.outcomes.isEmpty())
        assertFalse(stopFile.exists())
        assertEquals(WalkieTransmitState.Idle, midStop.transmitter.state.value)
        assertTrue(midStop.transmitter.press())
    }
}
