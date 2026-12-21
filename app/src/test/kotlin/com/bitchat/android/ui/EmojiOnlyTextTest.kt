package com.bitchat.android.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class EmojiOnlyTextTest {

    @Test
    fun `counts pictures, signs in emoji form and flags`() {
        assertEquals(1, countOnlyEmoji("\uD83D\uDE00"))
        assertEquals(2, countOnlyEmoji(" \uD83D\uDE00 \u2764\uFE0F "))
        assertEquals(1, countOnlyEmoji("\u26A1"))
        assertEquals(1, countOnlyEmoji("\uD83C\uDDE8\uD83C\uDDED"))
    }

    @Test
    fun `text, digits and plain signs are not emoji`() {
        assertEquals(0, countOnlyEmoji(""))
        assertEquals(0, countOnlyEmoji("ok \uD83D\uDE00"))
        assertEquals(0, countOnlyEmoji("12"))
        assertEquals(0, countOnlyEmoji("?!"))
        assertEquals(0, countOnlyEmoji("\u2192"))
    }

    @Test
    fun `only a few emoji are enlarged`() {
        assertNotNull(emojiOnlySize("\uD83D\uDE00".repeat(6)))
        assertNull(emojiOnlySize("\uD83D\uDE00".repeat(7)))
        assertNull(emojiOnlySize("hello"))
    }
}
