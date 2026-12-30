package com.bitchat.android.nostr.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NostrMiningEstimateTest {
    @Test
    fun `work that takes less than a second has no estimate`() {
        assertNull(NostrProofOfWork.estimateMiningTime(difficulty = 8, hashesPerSecond = 100_000))
    }

    @Test
    fun `longer work is estimated in seconds and minutes`() {
        assertEquals("10s", NostrProofOfWork.estimateMiningTime(difficulty = 20, hashesPerSecond = 100_000))
        assertEquals("2m 47s", NostrProofOfWork.estimateMiningTime(difficulty = 24, hashesPerSecond = 100_000))
    }
}
