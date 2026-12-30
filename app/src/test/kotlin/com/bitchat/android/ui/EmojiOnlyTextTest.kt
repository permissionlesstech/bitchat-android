package com.bitchat.android.ui

import com.bitchat.android.ui.message.countOnlyEmoji
import com.bitchat.android.ui.message.emojiOnlySize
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
    fun `emoji made of several signs count as one`() {
        assertEquals(1, countOnlyEmoji("\uD83D\uDC69\u200D\uD83D\uDE80"))
        assertEquals(1, countOnlyEmoji("\uD83D\uDC68\u200D\uD83D\uDC69\u200D\uD83D\uDC67\u200D\uD83D\uDC66"))
        assertEquals(1, countOnlyEmoji("\uD83D\uDC4D\uD83C\uDFFD"))
        assertEquals(1, countOnlyEmoji("\uD83C\uDFF3\uFE0F\u200D\uD83C\uDF08"))
        assertEquals(1, countOnlyEmoji("1\uFE0F\u20E3"))
        assertEquals(2, countOnlyEmoji("\uD83D\uDC4D\uD83C\uDFFD\uD83D\uDC4D\uD83C\uDFFF"))
    }

    @Test
    fun `signs that phones draw as text are not emoji`() {
        // A mahjong tile, a playing card, an alchemical sign and a letter in a circle.
        assertEquals(0, countOnlyEmoji("\uD83C\uDC00"))
        assertEquals(0, countOnlyEmoji("\uD83C\uDCA1"))
        assertEquals(0, countOnlyEmoji("\uD83D\uDF00"))
        assertEquals(0, countOnlyEmoji("\uD83C\uDD10"))
        // A heart that asks for its text form.
        assertEquals(0, countOnlyEmoji("\u2764\uFE0E"))
        // The red dragon and the joker belong to the same sets, but are emoji.
        assertEquals(2, countOnlyEmoji("\uD83C\uDC04\uD83C\uDCCF"))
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
