package com.bitchat.android.net

import com.bitchat.android.net.TorCircuitHealthPolicy.Companion.FAILURE_MAX_GAP_MS
import com.bitchat.android.net.TorCircuitHealthPolicy.Companion.FAILURE_MIN_SPAN_MS
import com.bitchat.android.net.TorCircuitHealthPolicy.Companion.FIRST_RESTART_AFTER_MS
import com.bitchat.android.net.TorCircuitHealthPolicy.Companion.MAX_RESTART_INTERVAL_MS
import com.bitchat.android.net.TorConnectOutcome.EXIT_ANSWERED
import com.bitchat.android.net.TorConnectOutcome.INCONCLUSIVE
import com.bitchat.android.net.TorConnectOutcome.NO_ANSWER
import com.bitchat.android.net.TorConnectOutcome.NO_CIRCUIT
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TorCircuitHealthPolicyTest {

    private val policy = TorCircuitHealthPolicy()

    @Test
    fun `attempts that keep ending without a circuit are an outage`() {
        policy.onOutcome(NO_CIRCUIT, 0L)
        policy.onOutcome(NO_CIRCUIT, 10_000L)
        assertFalse(policy.failing)

        policy.onOutcome(NO_CIRCUIT, FAILURE_MIN_SPAN_MS)
        assertTrue(policy.failing)
    }

    @Test
    fun `one burst of parallel failures is not an outage`() {
        repeat(20) { policy.onOutcome(NO_CIRCUIT, 0L) }
        policy.onOutcome(NO_CIRCUIT, 1_000L)
        assertFalse(policy.failing)
    }

    @Test
    fun `a single destination that takes Arti a minute per attempt still reveals an outage`() {
        repeat(3) { attempt -> policy.onOutcome(NO_CIRCUIT, attempt * 65_000L) }
        assertTrue(policy.failing)
    }

    @Test
    fun `an answer between failures means there is no outage`() {
        repeat(50) { attempt ->
            policy.onOutcome(NO_CIRCUIT, attempt * 15_000L)
            if (attempt % 2 == 1) policy.onOutcome(EXIT_ANSWERED, attempt * 15_000L)
            assertFalse(policy.failing)
        }
    }

    @Test
    fun `failures separated by long silence are not one outage`() {
        repeat(10) { attempt ->
            policy.onOutcome(NO_CIRCUIT, attempt * (FAILURE_MAX_GAP_MS + 1L))
            assertFalse(policy.failing)
        }
    }

    @Test
    fun `inconclusive attempts neither start nor end an outage`() {
        repeat(100) { attempt -> policy.onOutcome(INCONCLUSIVE, attempt * 10_000L) }
        assertFalse(policy.failing)

        establishOutage(startMs = 1_000_000L)
        policy.onOutcome(INCONCLUSIVE, 1_030_000L)
        assertTrue(policy.failing)
    }

    @Test
    fun `one destination that never answers is not an outage`() {
        repeat(100) { attempt ->
            policy.onStarted("dead.example:443")
            policy.onOutcome(NO_ANSWER, attempt * 15_000L)
            assertFalse(policy.failing)
        }
    }

    @Test
    fun `parallel attempts at one silent destination are not an outage`() {
        repeat(20) { round ->
            repeat(4) { policy.onStarted("dead.example:443") }
            repeat(4) { policy.onOutcome(NO_ANSWER, round * 15_000L) }
            assertFalse(policy.failing)
        }
    }

    @Test
    fun `attempts already under way at the last answer cannot implicate a second destination`() {
        repeat(3) { policy.onStarted("dead.example:443") }
        policy.onStarted("relay.example:443")
        policy.onOutcome(EXIT_ANSWERED, 0L)
        policy.onStarted("dead.example:443")

        repeat(4) { policy.onOutcome(NO_ANSWER, 10_000L + it * 10_000L) }
        assertFalse(policy.failing)
    }

    @Test
    fun `an attempt that spans a long silence still counts against its own destination`() {
        policy.onStarted("dead.example:443")
        policy.onOutcome(NO_ANSWER, 0L)
        repeat(3) { attempt ->
            policy.onStarted("dead.example:443")
            policy.onOutcome(NO_ANSWER, FAILURE_MAX_GAP_MS + 1L + attempt * 15_000L)
        }
        assertFalse(policy.failing)
    }

    @Test
    fun `attempts that reveal nothing do not hide an outage`() {
        repeat(20) {
            policy.onStarted("unsupported.example:25")
            policy.onOutcome(INCONCLUSIVE, 0L)
        }
        silenceFromThreeDestinations(startMs = 60_000L)
        assertTrue(policy.failing)
    }

    @Test
    fun `attempts dropped by a stop do not hide an outage`() {
        repeat(20) { policy.onStarted("dropped.example:443") }
        policy.onProxyStopped()
        silenceFromThreeDestinations(startMs = 60_000L)
        assertTrue(policy.failing)
    }

    @Test
    fun `every separate run of failures is a new doubt`() {
        policy.onOutcome(NO_ANSWER, 0L)
        val first = policy.circuits
        assertEquals(TorCircuitHealth.IN_DOUBT, first.health)
        policy.onOutcome(NO_ANSWER, 10_000L)
        assertEquals("the same doubt", first, policy.circuits)

        policy.onOutcome(NO_ANSWER, 20_000L + FAILURE_MAX_GAP_MS)
        assertEquals(TorCircuitHealth.IN_DOUBT, policy.circuits.health)
        assertNotEquals(first, policy.circuits)
    }

    @Test
    fun `losing the network settles a doubt but not an outage`() {
        policy.onOutcome(NO_CIRCUIT, 0L)
        policy.onNetworkLost()
        assertEquals(TorCircuitHealth.WORKING, policy.circuits.health)

        establishOutage(startMs = 60_000L)
        policy.onNetworkLost()
        assertTrue(policy.failing)
    }

    private fun silenceFromThreeDestinations(startMs: Long) {
        listOf("a", "b", "c").forEachIndexed { i, name ->
            policy.onStarted("$name.example:443")
            policy.onOutcome(NO_ANSWER, startMs + i * 10_000L)
        }
    }

    @Test
    fun `silence from several destinations is an outage but no reason to restart`() {
        val restarts = (0L until 60 * 60_000L step 15_000L).filter { nowMs ->
            listOf("a.example:443", "b.example:443").map { destination ->
                policy.onStarted(destination)
                policy.onOutcome(NO_ANSWER, nowMs)
            }.any { it }
        }
        assertTrue(policy.failing)
        assertEquals(emptyList<Long>(), restarts)
    }

    @Test
    fun `the first answer ends an outage`() {
        establishOutage(startMs = 0L)
        policy.onOutcome(EXIT_ANSWERED, 30_000L)
        assertFalse(policy.failing)

        policy.onOutcome(NO_CIRCUIT, 31_000L)
        assertFalse(policy.failing)
    }

    @Test
    fun `a short outage never asks for a restart`() {
        val restarts = restartTimes(untilMs = FIRST_RESTART_AFTER_MS - 1L)
        assertTrue(policy.failing)
        assertEquals(emptyList<Long>(), restarts)
    }

    @Test
    fun `restarts in a long outage back off to a ceiling`() {
        val restarts = restartTimes(untilMs = 3 * 60 * 60_000L)

        val intervals = (listOf(0L) + restarts).zipWithNext { a, b -> b - a }
        assertEquals(FIRST_RESTART_AFTER_MS, intervals[0])
        assertEquals(2 * FIRST_RESTART_AFTER_MS, intervals[1])
        assertEquals(4 * FIRST_RESTART_AFTER_MS, intervals[2])
        assertTrue(intervals.drop(3).all { it == MAX_RESTART_INTERVAL_MS })
    }

    @Test
    fun `an answer starts the restart backoff over`() {
        restartTimes(untilMs = 60 * 60_000L)
        policy.onOutcome(EXIT_ANSWERED, 60 * 60_000L)

        val start = 61 * 60_000L
        val restarts = restartTimes(startMs = start, untilMs = start + FIRST_RESTART_AFTER_MS)
        assertEquals(listOf(start + FIRST_RESTART_AFTER_MS), restarts)
    }

    private fun establishOutage(startMs: Long) {
        repeat(3) { policy.onOutcome(NO_CIRCUIT, startMs + it * 10_000L) }
        assertTrue(policy.failing)
    }

    /** Fails an attempt every ten seconds and returns the times at which a restart was due. */
    private fun restartTimes(startMs: Long = 0L, untilMs: Long): List<Long> =
        (startMs..untilMs step 10_000L).filter { policy.onOutcome(NO_CIRCUIT, it) }
}
