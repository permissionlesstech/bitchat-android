package com.bitchat.android.model

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProtocolPrimitivesTest {

    @Test
    fun `toUnsignedInt preserves high-bit wire bytes without sign extension`() {
        assertEquals(0, 0x00.toByte().toUnsignedInt())
        assertEquals(127, 0x7F.toByte().toUnsignedInt())
        assertEquals(128, 0x80.toByte().toUnsignedInt())
        assertEquals(255, 0xFF.toByte().toUnsignedInt())
    }

    @Test
    fun `monotonic millis computes elapsed durations cleanly`() {
        val start = MonotonicMillis(1_000L)
        val deadline = start + 500L
        assertEquals(500L, deadline - start)
        assertTrue(deadline > start)
    }

    @Test
    fun `lowercaseAscii and uppercaseAscii are immune to Turkish locale`() {
        val previous = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals("identity", "IDENTITY".lowercaseAscii())
            assertEquals("IDENTITY", "identity".uppercaseAscii())
        } finally {
            Locale.setDefault(previous)
        }
    }

    @Test
    fun `truncateCodePoints never splits UTF-16 surrogate pairs`() {
        val emoji = "A\uD83D\uDE00B" // A😀B (3 code points, 4 UTF-16 code units)
        assertEquals("A\uD83D\uDE00", emoji.truncateCodePoints(2))
        assertEquals("A", emoji.truncateCodePoints(1))
        assertEquals(emoji, emoji.truncateCodePoints(3))
        assertEquals("", emoji.truncateCodePoints(0))
    }
}
