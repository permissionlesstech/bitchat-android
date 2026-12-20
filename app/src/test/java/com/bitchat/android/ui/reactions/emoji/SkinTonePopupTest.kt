package com.bitchat.android.ui.reactions.emoji

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SkinTonePopupTest {
    private val metrics = VariantPopupMetrics(slot = 40f, gap = 2f, padding = 5f, margin = 8f, offset = 6f)
    private val host = Size(400f, 800f)
    private val tones = listOf("👍", "👍🏻", "👍🏼", "👍🏽", "👍🏾", "👍🏿")

    @Test
    fun `variants are laid out as tones, gender rows, or a two-person grid`() {
        assertEquals(listOf(6), variantRows(tones).map { it.size })
        assertEquals(listOf(6, 6, 6), variantRows(List(18) { "$it" }).map { it.size })
        assertEquals(listOf(1, 5, 5, 5, 5, 5), variantRows(List(26) { "$it" }).map { it.size })
    }

    @Test
    fun `the popup sits above the emoji, centred, and below it when there is no room`() {
        val above = placeVariantPopup(Rect(180f, 400f, 220f, 440f), variantRows(tones), host, metrics)
        assertFalse(above.below)
        assertEquals(200f, above.bounds.center.x, 0.01f)
        assertEquals(394f, above.bounds.bottom, 0.01f)

        val below = placeVariantPopup(Rect(180f, 20f, 220f, 60f), variantRows(tones), host, metrics)
        assertTrue(below.below)
        assertEquals(66f, below.bounds.top, 0.01f)
    }

    @Test
    fun `the popup stays inside the picker near an edge`() {
        val layout = placeVariantPopup(Rect(0f, 400f, 40f, 440f), variantRows(tones), host, metrics)

        assertEquals(8f, layout.bounds.left, 0.01f)
        // The popup grows out of the emoji, 12 px in from its left edge.
        assertEquals(12f / layout.bounds.width, layout.anchorFraction, 0.001f)
    }

    @Test
    fun `sliding picks the nearest tone and letting go there chooses it`() {
        val state = SkinTonePopupState()
        state.metrics = metrics
        state.host = FakeCoordinates(host)
        state.open(EmojiChoice("👍", tones), current = "👍", anchor = Rect(180f, 400f, 220f, 440f))
        val third = state.layout!!.slots[2]

        assertTrue(state.hover(third.center + Offset(0f, 30f)))
        assertEquals(2, state.hovered)
        assertFalse(state.hover(third.center))
        assertEquals("👍🏼", state.release())
        assertFalse(state.isOpen)
    }

    @Test
    fun `letting go away from the tones keeps them open for a tap`() {
        val state = SkinTonePopupState()
        state.metrics = metrics
        state.host = FakeCoordinates(host)
        state.open(EmojiChoice("👍", tones), current = "👍", anchor = Rect(180f, 400f, 220f, 440f))

        assertFalse(state.hover(Offset(200f, 700f)))
        assertNull(state.release())
        assertTrue(state.isOpen)
    }
}
