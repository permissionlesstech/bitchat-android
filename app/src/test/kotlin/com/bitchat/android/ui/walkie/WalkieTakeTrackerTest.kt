package com.bitchat.android.ui.walkie

import androidx.compose.runtime.snapshots.Snapshot
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class WalkieTakeTrackerTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class PausedDispatcher : CoroutineDispatcher() {
        private val pending = ArrayDeque<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) {
            pending.addLast(block)
        }
        fun drain() {
            while (pending.isNotEmpty()) pending.removeFirst().run()
        }
    }

    private class RecordingFake(private val file: File) : WalkieRecorder {
        override val isLive = true
        val stops = mutableListOf<Boolean>()
        override fun start(): File = file
        override fun pollAmplitude(): Int = 8_000
        override fun stop(canceled: Boolean): File? {
            stops += canceled
            if (canceled) file.delete()
            return if (canceled) null else file
        }
    }

    private fun WalkieTakeTracker.recordFrame(state: WalkieTransmitState): String? {
        observe(state)
        return recordingTake(state)
    }

    @Test
    fun cancellingDuringSlowShutdownStopsRecordingImmediatelyAndSurvivesStaleObserve() = runTest {
        val io = PausedDispatcher()
        val recorder = RecordingFake(folder.newFile("voice_slow_pause.m4a").apply { writeBytes(byteArrayOf(1, 2)) })
        val transmitter = WalkieTransmitter(
            scope = backgroundScope,
            recorderFactory = { recorder },
            ioDispatcher = io,
            clock = { testScheduler.currentTime }
        )
        val tracker = WalkieTakeTracker()
        val river = WalkieRiverBuffer()

        advanceTimeBy(1_000)
        assertTrue(transmitter.press())
        runCurrent()
        io.drain()
        runCurrent()
        assertTrue(transmitter.state.value is WalkieTransmitState.OnAir)

        val liveTake = tracker.recordFrame(transmitter.state.value)
        assertNotNull(liveTake)
        river.record(1_000, river.voiceId(liveTake!!), 0.7f)
        river.record(1_110, river.voiceId(liveTake), 0.6f)
        assertEquals(listOf(river.voiceId(liveTake)), river.runs(0, 0).map { it.voice })

        // Track the exact snapshot state objects read by recordingTake(onAir) and verify cached ID reuse.
        val observedReads = mutableSetOf<Any>()
        val readBeforeDiscard = Snapshot.observe(readObserver = { observedReads += it }) {
            tracker.recordingTake(transmitter.state.value)
        }
        assertSame(liveTake, readBeforeDiscard)
        assertTrue(observedReads.isNotEmpty())

        Snapshot.sendApplyNotifications()
        val changedStates = mutableSetOf<Any>()
        val observer = Snapshot.registerApplyObserver { changed, _ -> changedStates.addAll(changed) }
        val discarded = try {
            val id = tracker.discard(transmitter.state.value, includeSending = true)
            transmitter.cancel()
            Snapshot.sendApplyNotifications()
            runCurrent()
            id
        } finally {
            observer.dispose()
        }

        assertSame(liveTake, discarded)
        assertTrue(
            "discard() must invalidate a snapshot state read by recordingTake()",
            observedReads.any { it in changedStates }
        )
        assertTrue("slow recorder shutdown keeps transmitter OnAir", transmitter.state.value is WalkieTransmitState.OnAir)

        // Stale lifecycle collection frames (Starting/Idle) and OnAir recompositions must not undo discard.
        tracker.observe(WalkieTransmitState.Starting)
        tracker.observe(WalkieTransmitState.Idle)
        tracker.observe(transmitter.state.value)

        // Frames during GHOST_HOLD_MS + GHOST_FADE_MS (1,600 ms) must not record the canceled take.
        assertNull(tracker.recordFrame(transmitter.state.value))
        advanceTimeBy(GHOST_HOLD_MS + GHOST_FADE_MS)
        assertNull(tracker.recordFrame(transmitter.state.value))

        // Erase runs after the ghost fade; continued frames while still OnAir must not write the take back.
        river.erase(river.voiceId(liveTake))
        listOf(2_820L, 2_930L, 3_040L).forEach { now ->
            tracker.recordFrame(transmitter.state.value)?.let { river.record(now, river.voiceId(it), 0f) }
            river.advance(now)
        }
        assertTrue("canceled take must stay erased while stop() finishes", river.runs(0, 0).isEmpty())

        io.drain()
        runCurrent()
        assertEquals(WalkieTransmitState.Idle, transmitter.state.value)
        assertEquals(listOf(true), recorder.stops)
    }

    @Test
    fun sendingTailCancelDiscardsWhileReleaseCancelPreservesLimitSendAndPauseStopIsIdempotent() {
        val tracker = WalkieTakeTracker()
        val onAir = WalkieTransmitState.OnAir(startedAtMs = 1_000L, isLive = true)
        val sending = WalkieTransmitState.Sending(isLive = true)

        val take = tracker.recordFrame(onAir)
        assertEquals("self:1000", take)

        // Sliding off during the 300 ms SENT_AT_LIMIT tail (includeSending = false) must not discard the clip.
        assertNull(tracker.discard(sending, includeSending = false))
        assertEquals(take, tracker.recordFrame(sending))

        // Pause/stop during the Sending tail (includeSending = true) discards immediately.
        assertEquals(take, tracker.discard(sending, includeSending = true))
        assertNull(tracker.recordFrame(sending))

        // Duplicate ON_PAUSE -> ON_STOP while OnAir must stay idempotent and keep the discard guard intact.
        val secondTracker = WalkieTakeTracker()
        assertEquals(take, secondTracker.recordFrame(onAir))
        assertEquals(take, secondTracker.discard(onAir, includeSending = true))
        assertNull(secondTracker.discard(onAir, includeSending = true))
        assertNull(secondTracker.recordFrame(onAir))
    }

    @Test
    fun swipeUpCancelDuringSlowShutdownStopsRecordingAndDoesNotDoubleDiscardOnOutcome() = runTest {
        val io = PausedDispatcher()
        val recorder = RecordingFake(folder.newFile("voice_slow_swipe.m4a").apply { writeBytes(byteArrayOf(3, 4)) })
        val transmitter = WalkieTransmitter(
            scope = backgroundScope,
            recorderFactory = { recorder },
            ioDispatcher = io,
            clock = { testScheduler.currentTime }
        )
        val outcomes = mutableListOf<WalkieOutcome>()
        backgroundScope.launch { transmitter.outcomes.collect { outcomes += it } }
        val tracker = WalkieTakeTracker()
        val river = WalkieRiverBuffer()

        advanceTimeBy(1_000)
        assertTrue(transmitter.press())
        runCurrent()
        io.drain()
        runCurrent()

        val take = tracker.recordFrame(transmitter.state.value)!!
        river.record(1_000, river.voiceId(take), 0.8f)

        val discarded = tracker.discard(transmitter.state.value, includeSending = false)
        transmitter.release(cancel = true)
        runCurrent()

        assertEquals(take, discarded)
        assertTrue(transmitter.state.value is WalkieTransmitState.OnAir)
        advanceTimeBy(GHOST_HOLD_MS + GHOST_FADE_MS)
        river.erase(river.voiceId(take))
        tracker.recordFrame(transmitter.state.value)?.let { river.record(2_800, river.voiceId(it), 0f) }
        assertTrue(river.runs(0, 0).isEmpty())

        io.drain()
        runCurrent()
        assertEquals(listOf(WalkieOutcome.CANCELED), outcomes)
        assertNull(tracker.consumeFinished())
    }

    @Test
    fun outcomesPreserveSentTakeKeepStaleOnAirSuppressedAndAcceptDistinctNewOnAir() {
        val tracker = WalkieTakeTracker()
        val firstOnAir = WalkieTransmitState.OnAir(startedAtMs = 5_000L, isLive = true)
        val sending = WalkieTransmitState.Sending(isLive = true)

        // Post-Idle pause before outcomes.collectLatest must not discard an already-sent take.
        assertEquals("self:5000", tracker.recordFrame(firstOnAir))
        assertEquals("self:5000", tracker.recordFrame(sending))
        assertNull(tracker.discard(WalkieTransmitState.Idle, includeSending = true))
        assertEquals("self:5000", tracker.consumeFinished())

        // A delayed outcome for T1 arriving while T2 is still Starting consumes T1 without affecting T2.
        assertEquals("self:5000", tracker.recordFrame(firstOnAir))
        tracker.observe(WalkieTransmitState.Starting)
        val secondOnAir = WalkieTransmitState.OnAir(startedAtMs = 9_000L, isLive = true)
        assertEquals("self:5000", tracker.consumeFinished())
        assertEquals("self:9000", tracker.recordFrame(secondOnAir))

        // After a cancel, stale replays of the discarded OnAir instance stay suppressed across Starting,
        // while a distinct new OnAir instance (even with the same startedAtMs) records normally.
        assertEquals("self:9000", tracker.discard(secondOnAir, includeSending = true))
        tracker.observe(WalkieTransmitState.Starting)
        assertNull(tracker.recordingTake(secondOnAir))
        assertNull(tracker.consumeFinished())
        val thirdOnAir = WalkieTransmitState.OnAir(startedAtMs = 9_000L, isLive = true)
        assertEquals("self:9000", tracker.recordFrame(thirdOnAir))
    }
}
