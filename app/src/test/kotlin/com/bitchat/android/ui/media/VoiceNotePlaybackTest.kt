package com.bitchat.android.ui.media

import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class VoiceNotePlaybackTest {
    private class FakeSound : VoiceNoteSound {
        override var positionMs = 0
        override val durationMs = 1_000
        override val ended = CompletableDeferred<Unit>()
        var isStarted = false
        var isReleased = false
        override fun start() { isStarted = true }
        override fun seekTo(positionMs: Int) { this.positionMs = positionMs }
        override fun release() { isReleased = true }
    }

    private val sounds = mutableMapOf<String, MutableList<FakeSound>>()
    private val speakerLost = mutableListOf<() -> Unit>()
    private var speakersTaken = 0

    private fun TestScope.playback(openingMs: Long = 0) = VoiceNotePlayback(
        scope = backgroundScope,
        speaker = { onLost ->
            speakerLost += onLost
            speakersTaken++
            ({ speakersTaken-- })
        },
        open = { path ->
            delay(openingMs)
            if (path == "broken") throw IOException("not a sound")
            FakeSound().also { sounds.getOrPut(path, ::mutableListOf) += it }
        },
    )

    private fun latest(path: String) = sounds.getValue(path).last()

    @Test
    fun `starting a note silences the one before it`() = runTest {
        val playback = playback()
        playback.toggle("first")
        runCurrent()
        assertTrue(latest("first").isStarted)

        playback.toggle("second")
        runCurrent()

        assertEquals("second", playback.playing)
        assertTrue(latest("first").isReleased)
        assertTrue(latest("second").isStarted)
        assertEquals(1, speakersTaken)
    }

    @Test
    fun `a paused note goes on where it was`() = runTest {
        val playback = playback()
        playback.toggle("note")
        runCurrent()
        latest("note").positionMs = 400
        advanceTimeBy(150)
        playback.toggle("note")
        runCurrent()

        assertNull(playback.playing)
        assertEquals(0, speakersTaken)
        assertEquals(0.4f, playback.position("note"), 0.001f)

        playback.toggle("note")
        runCurrent()
        assertEquals(400, latest("note").positionMs)
    }

    @Test
    fun `a note that ends starts from the beginning next time`() = runTest {
        val playback = playback()
        playback.toggle("note")
        runCurrent()
        latest("note").positionMs = 990
        advanceTimeBy(150)
        latest("note").ended.complete(Unit)
        runCurrent()

        assertNull(playback.playing)
        assertEquals(0f, playback.position("note"), 0f)
        assertTrue(latest("note").isReleased)
    }

    @Test
    fun `another app taking the speaker pauses the note`() = runTest {
        val playback = playback()
        playback.toggle("note")
        runCurrent()
        speakerLost.last()()
        runCurrent()

        assertNull(playback.playing)
        assertTrue(latest("note").isReleased)
    }

    @Test
    fun `a note can be moved before and while it plays`() = runTest {
        val playback = playback()
        playback.seek("note", 0.5f)
        assertEquals(0.5f, playback.position("note"), 0f)
        playback.toggle("note")
        runCurrent()
        assertEquals(500, latest("note").positionMs)

        playback.seek("note", 0.9f)
        assertEquals(900, latest("note").positionMs)
    }

    @Test
    fun `a note paused while it still opens is never heard`() = runTest {
        val playback = playback(openingMs = 200)
        playback.toggle("note")
        runCurrent()
        playback.pause()
        advanceTimeBy(300)

        assertFalse(latest("note").isStarted)
        assertTrue(latest("note").isReleased)
        assertEquals(0, speakersTaken)
    }

    @Test
    fun `a note that cannot be opened says so and blocks no other`() = runTest {
        val playback = playback()
        playback.toggle("broken")
        runCurrent()
        assertTrue(playback.isUnplayable("broken"))
        assertNull(playback.playing)

        playback.toggle("note")
        runCurrent()
        assertEquals("note", playback.playing)
    }
}
