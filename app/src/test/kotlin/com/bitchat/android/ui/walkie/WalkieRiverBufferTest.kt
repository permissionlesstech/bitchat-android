package com.bitchat.android.ui.walkie

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkieRiverBufferTest {
    private val none = WalkieRiverBuffer.NONE

    @Test
    fun eachColumnKeepsTheLoudestLevelOfAVoice() {
        val river = WalkieRiverBuffer(capacity = 16, columnMs = 100)
        val you = river.voiceId("self")
        river.record(1_000, you, 0.2f)
        river.record(1_050, you, 0.7f)
        river.record(1_090, you, 0.4f)
        assertEquals(10L, river.newestColumn)
        assertEquals(you, river.voiceAt(10, 0))
        assertEquals(0.7f, river.levelAt(10, 0), 0f)
    }

    @Test
    fun twoVoicesShareAColumnAndAThirdReplacesTheQuieter() {
        val river = WalkieRiverBuffer(capacity = 16, columnMs = 100)
        val you = river.voiceId("self")
        val amy = river.voiceId("peer:a")
        val bob = river.voiceId("peer:b")
        river.record(500, you, 0.3f)
        river.record(510, amy, 0.6f)
        assertEquals(setOf(you, amy), setOf(river.voiceAt(5, 0), river.voiceAt(5, 1)))

        river.record(520, bob, 0.5f)
        assertEquals(setOf(amy, bob), setOf(river.voiceAt(5, 0), river.voiceAt(5, 1)))
    }

    @Test
    fun columnsTheClockSkipsAreSilentAndOldOnesFallOffTheEnd() {
        val river = WalkieRiverBuffer(capacity = 4, columnMs = 100)
        val you = river.voiceId("self")
        river.record(0, you, 1f)
        river.advance(250)
        assertEquals(none, river.voiceAt(1, 0))
        assertEquals(none, river.voiceAt(2, 0))
        assertEquals(you, river.voiceAt(0, 0))

        river.advance(1_000)
        assertEquals("beyond capacity the past is gone", none, river.voiceAt(0, 0))
        assertEquals(0f, river.levelAt(0, 0), 0f)
    }

    @Test
    fun aLateSampleLandsInItsColumnButOneOlderThanTheStripIsDropped() {
        val river = WalkieRiverBuffer(capacity = 4, columnMs = 100)
        val you = river.voiceId("self")
        river.advance(900)
        river.record(700, you, 0.5f)
        assertEquals(you, river.voiceAt(7, 0))
        river.record(100, you, 1f)
        assertEquals(none, river.voiceAt(1, 0))
        assertEquals(9L, river.newestColumn)
    }

    @Test
    fun aSlowFrameDoesNotLeaveHolesInAContinuousVoice() {
        val river = WalkieRiverBuffer(capacity = 64, columnMs = 100)
        val you = river.voiceId("self")
        river.record(1_000, you, 0.4f)
        // The next frame arrives 450 ms later, four columns on.
        river.recordSpan(1_000, 1_450, you, 0.6f)
        (10..14).forEach { assertEquals("column $it", you, river.voiceAt(it.toLong(), 0)) }
        assertEquals(0.4f, river.levelAt(10, 0), 0f)
        assertEquals(0.6f, river.levelAt(12, 0), 0f)
    }

    @Test
    fun aVeryLongGapIsOnlyPartlyFilled() {
        val river = WalkieRiverBuffer(capacity = 64, columnMs = 100)
        val you = river.voiceId("self")
        river.recordSpan(0, 4_000, you, 0.5f)
        assertEquals(none, river.voiceAt(40L - WalkieRiverBuffer.MAX_FILL_COLUMNS, 0))
        assertEquals(you, river.voiceAt(40L - WalkieRiverBuffer.MAX_FILL_COLUMNS + 1, 0))
    }

    @Test
    fun shortPausesStayInOneStretchAndLongOnesSplitIt() {
        val river = WalkieRiverBuffer(capacity = 64, columnMs = 100)
        val amy = river.voiceId("peer:a")
        // Columns 0-2, a 2-column pause, 5-6, then a long pause, 20-21.
        listOf(0, 1, 2, 5, 6, 20, 21).forEach { river.record(it * 100L, amy, 0.5f) }

        val runs = river.runs(oldestColumn = 0, mergeGap = 3)
        assertEquals(
            listOf(
                WalkieRiverBuffer.Run(amy, oldestColumn = 20, newestColumn = 21),
                WalkieRiverBuffer.Run(amy, oldestColumn = 0, newestColumn = 6)
            ),
            runs
        )
    }

    @Test
    fun overlappingVoicesEachGetTheirOwnStretch() {
        val river = WalkieRiverBuffer(capacity = 64, columnMs = 100)
        val you = river.voiceId("self")
        val amy = river.voiceId("peer:a")
        (0..4).forEach { river.record(it * 100L, amy, 0.5f) }
        (3..6).forEach { river.record(it * 100L, you, 0.5f) }

        val runs = river.runs(oldestColumn = 0, mergeGap = 2).toSet()
        assertEquals(
            setOf(
                WalkieRiverBuffer.Run(you, oldestColumn = 3, newestColumn = 6),
                WalkieRiverBuffer.Run(amy, oldestColumn = 0, newestColumn = 4)
            ),
            runs
        )
    }

    @Test
    fun quietMeansNothingAudibleForTheWholeWindow() {
        val river = WalkieRiverBuffer(capacity = 16, columnMs = 100)
        assertTrue(river.isQuiet(0, 1_000))
        val you = river.voiceId("self")
        river.record(500, you, 0f)
        assertTrue("silence on air is not sound", river.isQuiet(600, 1_000))
        river.record(700, you, 0.3f)
        assertFalse(river.isQuiet(1_500, 1_000))
        assertTrue(river.isQuiet(1_701, 1_000))
    }

    @Test
    fun voiceIdsAreStablePerKey() {
        val river = WalkieRiverBuffer()
        val first = river.voiceId("peer:a")
        assertEquals(first, river.voiceId("peer:a"))
        assertEquals("peer:a", river.voiceKey(first))
        assertEquals(null, river.voiceKey(99))
    }

    @Test
    fun anErasedTakeLeavesNoTraceAndItsNeighbourKeepsItsPlace() {
        val river = WalkieRiverBuffer(capacity = 16, columnMs = 100)
        val take = river.voiceId("self:1")
        val amy = river.voiceId("peer:a")
        river.record(500, take, 0.4f)
        river.record(510, amy, 0.6f)
        river.record(600, take, 0.5f)

        river.erase(take)

        assertEquals(amy, river.voiceAt(5, 0))
        assertEquals(0.6f, river.levelAt(5, 0), 0f)
        assertEquals(none, river.voiceAt(5, 1))
        assertEquals(none, river.voiceAt(6, 0))
        assertTrue(river.runs(oldestColumn = 0, mergeGap = 2).none { it.voice == take })
    }

    @Test
    fun eachTakeIsItsOwnVoiceSoOnlyTheThrownAwayOneIsErased() {
        val river = WalkieRiverBuffer(capacity = 16, columnMs = 100)
        val sent = river.voiceId("self:1")
        val discarded = river.voiceId("self:2")
        river.record(200, sent, 0.5f)
        river.record(800, discarded, 0.5f)

        river.erase(discarded)

        assertEquals(sent, river.voiceAt(2, 0))
        assertEquals(none, river.voiceAt(8, 0))
    }

    @Test
    fun erasingTheOnlyVoiceLeavesTheStripQuiet() {
        val buffer = WalkieRiverBuffer()
        val me = buffer.voiceId("me")
        buffer.record(1_000L, me, 0.8f)
        buffer.erase(me)
        assertTrue(buffer.isQuiet(1_100L, 12_000L))
    }

    @Test
    fun erasingATakeGoesBackToTheLastSoundBeforeIt() {
        val buffer = WalkieRiverBuffer()
        buffer.record(1_000L, buffer.voiceId("bob"), 0.5f)
        val me = buffer.voiceId("me")
        buffer.record(9_000L, me, 0.8f)
        buffer.erase(me)
        assertEquals(1_000L, buffer.lastSoundMs)
    }

    @Test
    fun erasingAVoiceThatSharedAColumnKeepsTheOtherAudible() {
        val buffer = WalkieRiverBuffer()
        buffer.record(1_000L, buffer.voiceId("bob"), 0.5f)
        val me = buffer.voiceId("me")
        buffer.record(1_000L, me, 0.8f)
        buffer.erase(me)
        assertEquals(1_000L, buffer.lastSoundMs)
    }
}
