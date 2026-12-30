package com.bitchat.android.nostr.relay

import com.bitchat.android.net.TorCircuitHealth.FAILING
import com.bitchat.android.net.TorCircuitHealth.IN_DOUBT
import com.bitchat.android.net.TorCircuitHealth.WORKING
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TorProbePolicyTest {
    @Test
    fun `a working Tor is not probed`() {
        assertNull(TorProbePolicy.nextDelayMs(WORKING, probes = 0, elapsedMs = 0L, inBackground = false))
    }

    @Test
    fun `a doubt costs a few probes and no more`() {
        val probes = generateSequence(0) { it + 1 }.takeWhile {
            TorProbePolicy.nextDelayMs(IN_DOUBT, it, it * 10_000L, inBackground = false) != null
        }.count()
        assertEquals(TorProbePolicy.MAX_PROBES_IN_DOUBT, probes)
        assertNull(
            "no relay to try for minutes",
            TorProbePolicy.nextDelayMs(IN_DOUBT, 0, TorProbePolicy.MAX_DOUBT_MS, inBackground = false)
        )
    }

    @Test
    fun `an outage is probed without end, more slowly when it is long or nobody is looking`() {
        fun delayMs(elapsedMs: Long, inBackground: Boolean): Long {
            val delayMs = TorProbePolicy.nextDelayMs(FAILING, 1_000, elapsedMs, inBackground)
            assertNotNull(delayMs)
            return delayMs!!
        }
        val fresh = delayMs(0L, inBackground = false)
        val long = delayMs(TorProbePolicy.LONG_OUTAGE_MS, inBackground = false)
        assertTrue(fresh <= 15_000L)
        assertTrue(long > fresh)
        assertTrue(delayMs(0L, inBackground = true) > fresh)
        assertTrue(delayMs(TorProbePolicy.LONG_OUTAGE_MS, inBackground = true) > long)
    }
}
