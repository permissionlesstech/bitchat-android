package com.bitchat.android.features.voice

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HeldBurstTest {
    private val packet = byteArrayOf(1, 2, 3)

    @Test
    fun `the last packet is repeated once per second and never before the receivers time out`() {
        val held = HeldBurst(packet, heldSinceMs = 5_000L)

        assertNull(held.repeatDue(5_999L))
        assertArrayEquals(packet, held.repeatDue(6_000L))
        assertNull(held.repeatDue(6_100L))
        assertArrayEquals(packet, held.repeatDue(7_050L))
    }

    @Test
    fun `a button that is held forever does not keep sending`() {
        val held = HeldBurst(packet, heldSinceMs = 0L)

        val repeats = (0L..300_000L step 100L).count { held.repeatDue(it) != null }

        assertEquals(60, repeats)
    }
}
