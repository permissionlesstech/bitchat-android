package com.bitchat.watch.mesh

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PresenceRefreshLoopTest {
    private val hour = 3_600_000L

    @Test
    fun earlyWakeWaitsForWallClockWithoutSpinning() = runTest {
        var now = hour - 2_000
        var reads = 0
        var offers = 0
        backgroundScope.launch {
            runPresenceRefreshLoop(nowMs = {
                reads++
                now
            }) { offers++ }
        }
        runCurrent()
        now = hour - 1
        advanceTimeBy(2_000)
        runCurrent()
        val readsAtWake = reads
        advanceTimeBy(999)
        runCurrent()
        assertEquals(readsAtWake, reads)
        assertEquals(0, offers)
        now = hour
        advanceTimeBy(1)
        runCurrent()
        assertEquals(1, offers)
    }

    @Test
    fun dozeSkipsMissedHoursAndRealignsToNextWallClockBoundary() = runTest {
        var now = hour - 5_000
        val offers = mutableListOf<Long>()
        val job = backgroundScope.launch {
            runPresenceRefreshLoop(nowMs = { now }) { offers += now / hour }
        }
        runCurrent()
        now = 4 * hour - 7_000
        advanceTimeBy(5_000)
        runCurrent()
        assertEquals(listOf(3L), offers)
        now = 4 * hour
        advanceTimeBy(7_000)
        runCurrent()
        assertEquals(listOf(3L, 4L), offers)
        job.cancel()
        now = 5 * hour
        advanceTimeBy(hour)
        runCurrent()
        assertEquals(listOf(3L, 4L), offers)
    }
}
