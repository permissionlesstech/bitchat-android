package com.bitchat.android.ui.media

import com.bitchat.android.ui.media.capture.ClipGrip
import com.bitchat.android.ui.media.capture.ClipTimelineScale
import com.bitchat.android.ui.media.capture.ClipTrim
import com.bitchat.android.ui.media.capture.formatClipTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipTrimTest {
    private val trim = ClipTrim(durationMs = 10_000L)

    @Test
    fun `a new clip is kept whole and does not play by itself`() {
        assertTrue(trim.isWhole)
        assertFalse(trim.playing)
        assertEquals(10_000L, trim.lengthMs)
    }

    @Test
    fun `the picture follows the end that is dragged`() {
        assertFalse(trim.move(ClipGrip.START, 3_000L))
        assertEquals(3_000L, trim.positionMs)
        assertFalse(trim.move(ClipGrip.END, 8_000L))
        assertEquals(8_000L, trim.positionMs)
        assertEquals(5_000L, trim.lengthMs)
        assertFalse(trim.isWhole)
    }

    @Test
    fun `the ends stop at the clip and one second from each other`() {
        assertTrue(trim.move(ClipGrip.START, -500L))
        assertEquals(0L, trim.startMs)
        trim.move(ClipGrip.END, 4_000L)
        assertTrue(trim.move(ClipGrip.START, 9_000L))
        assertEquals(3_000L, trim.startMs)
        assertTrue(trim.move(ClipGrip.END, 0L))
        assertEquals(4_000L, trim.endMs)
    }

    @Test
    fun `a clip shorter than a second cannot be cut but breaks nothing`() {
        val short = ClipTrim(durationMs = 700L)
        short.move(ClipGrip.START, 400L)
        short.move(ClipGrip.END, 100L)
        assertTrue(short.isWhole)
    }

    @Test
    fun `the playhead stays in the part that is kept`() {
        trim.move(ClipGrip.START, 2_000L)
        trim.move(ClipGrip.END, 6_000L)
        trim.move(ClipGrip.PLAYHEAD, 9_000L)
        assertEquals(6_000L, trim.positionMs)
        trim.move(ClipGrip.PLAYHEAD, 1_000L)
        assertEquals(2_000L, trim.positionMs)
    }

    @Test
    fun `playback goes round within the part that is kept`() {
        trim.move(ClipGrip.START, 2_000L)
        trim.move(ClipGrip.END, 6_000L)
        assertTrue(trim.playedTo(5_900L))
        assertEquals(5_900L, trim.positionMs)
        assertFalse(trim.playedTo(6_000L))
        assertEquals(2_000L, trim.positionMs)
    }

    @Test
    fun `a jump while it plays is told from the playback itself`() {
        trim.togglePlaying()
        val before = trim.moves
        trim.playedTo(1_000L)
        assertEquals(before, trim.moves)

        // As a screen reader does it: held, moved and let go before anyone could see it held.
        trim.hold(ClipGrip.PLAYHEAD)
        trim.move(ClipGrip.PLAYHEAD, 7_000L)
        trim.release()

        assertTrue(trim.playing)
        assertEquals(7_000L, trim.positionMs)
        assertTrue(trim.moves > before)
    }

    @Test
    fun `playing from the very end begins again`() {
        trim.move(ClipGrip.PLAYHEAD, 10_000L)
        trim.togglePlaying()
        assertTrue(trim.playing)
        assertEquals(0L, trim.positionMs)
    }

    @Test
    fun `letting go of the end shows the beginning`() {
        trim.move(ClipGrip.START, 1_000L)
        trim.hold(ClipGrip.END)
        trim.move(ClipGrip.END, 5_000L)
        trim.release()
        assertEquals(1_000L, trim.positionMs)
    }

    @Test
    fun `a finger takes hold of the nearest end or else of the playhead`() {
        val scale = ClipTimelineScale(width = 428f, gripWidth = 14f, durationMs = 10_000L)
        assertEquals(14f, scale.x(0L), 0.01f)
        assertEquals(414f, scale.x(10_000L), 0.01f)
        assertEquals(5_000L, scale.ms(214f))

        assertEquals(ClipGrip.START, scale.gripAt(5f, 0L, 10_000L, reach = 22f))
        assertEquals(ClipGrip.END, scale.gripAt(425f, 0L, 10_000L, reach = 22f))
        assertEquals(ClipGrip.PLAYHEAD, scale.gripAt(200f, 0L, 10_000L, reach = 22f))
        // Closest together, each still answers on its own side.
        assertEquals(ClipGrip.START, scale.gripAt(scale.x(4_000L), 4_000L, 5_000L, reach = 22f))
        assertEquals(ClipGrip.END, scale.gripAt(scale.x(5_000L), 4_000L, 5_000L, reach = 22f))
    }

    @Test
    fun `times on the timeline have tenths`() {
        assertEquals("0:03.4", formatClipTime(3_460L))
    }
}
