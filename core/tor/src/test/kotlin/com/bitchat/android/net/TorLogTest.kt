package com.bitchat.android.net

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TorLogTest {

    @Test
    fun `keeps only the newest lines, oldest first, with stable ids`() {
        val log = TorLog(capacity = 3, clock = { 7L })
        repeat(5) { log.append("line $it") }

        assertEquals(listOf("line 2", "line 3", "line 4"), log.snapshot().map { it.text })
        assertEquals(listOf(2L, 3L, 4L), log.snapshot().map { it.id })
        assertEquals(7L, log.snapshot().first().timestampMs)
    }

    @Test
    fun `lines logged before anyone observes are delivered on subscription`() = runTest {
        val log = TorLog()
        log.append("early")

        assertEquals(listOf("early"), log.lines.first().map { it.text })
    }

    @Test
    fun `a burst reaches observers as one list that includes the last line`() = runTest {
        val log = TorLog()
        val seen = mutableListOf<List<String>>()
        backgroundScope.launch { log.lines.collect { lines -> seen += lines.map { it.text } } }
        runCurrent()

        repeat(50) { log.append("line $it") }
        advanceTimeBy(1_000L)
        runCurrent()

        assertTrue("expected few updates, got ${seen.size}", seen.size <= 3)
        assertEquals("line 49", seen.last().last())
        assertEquals(50, seen.last().size)
    }

    @Test
    fun `clear empties the log and never reuses an id`() {
        val log = TorLog()
        log.append("before")
        log.clear()
        assertTrue(log.snapshot().isEmpty())

        log.append("after")
        assertEquals(1L, log.snapshot().single().id)
    }

    @Test
    fun `only lines reported through log_error count as errors`() {
        val log = TorLog()
        log.append("ERROR: SOCKS connection error")
        log.append("AMEx: state changed to Starting")

        val (error, info) = log.snapshot()
        assertTrue(error.isError)
        assertFalse(info.isError)
    }
}
