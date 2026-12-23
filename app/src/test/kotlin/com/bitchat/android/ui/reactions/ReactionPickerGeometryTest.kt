package com.bitchat.android.ui.reactions

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class ReactionPickerGeometryTest {

    // Seven 40 px slots in a bar from x = 0 to 280, y = 100 to 150.
    private val slots = ReactionSlots(Rect(0f, 100f, 280f, 150f), List(7) { 20f + it * 40f })
    private val metrics = SnapMetrics(captureDistance = 20f, releaseDistance = 60f, switchResistance = 8f)

    private fun snap(x: Float, y: Float, current: Int = -1) =
        snapToReaction(Offset(x, y), slots, current, metrics)

    @Test
    fun `the nearest emoji grabs a finger that comes close to the bar`() {
        assertEquals(2, snap(95f, 160f))
        assertEquals(-1, snap(95f, 175f))
    }

    @Test
    fun `a held emoji lets go only well clear of the bar`() {
        assertEquals(2, snap(100f, 200f, current = 2))
        assertEquals(-1, snap(100f, 215f, current = 2))
    }

    @Test
    fun `a neighbour takes over only once clearly nearer`() {
        // Midway between slot 2 (100) and 3 (140): stays with 2.
        assertEquals(2, snap(122f, 125f, current = 2))
        assertEquals(3, snap(126f, 125f, current = 2))
    }

    @Test
    fun `the far ends of the bar stay reachable past its edges`() {
        assertEquals(0, snap(-15f, 125f))
        assertEquals(6, snap(295f, 125f))
    }

    @Test
    fun `bar above and menu below when there is room`() {
        val placement = place(rowTop = 400f, rowBottom = 460f)
        assertEquals(400f - 8f - 50f, placement.barTop)
        assertEquals(468f, placement.menuTop)
    }

    @Test
    fun `near the top both go below the message`() {
        val placement = place(rowTop = 60f, rowBottom = 120f)
        assertEquals(128f, placement.barTop)
        assertEquals(186f, placement.menuTop)
    }

    @Test
    fun `near the bottom the menu stays on screen and never covers the bar`() {
        val placement = place(rowTop = 700f, rowBottom = 780f)
        assertEquals(800f - 200f, placement.menuTop)
        assertEquals(600f - 8f - 50f, placement.barTop)
    }

    @Test
    fun `a message taller than the screen keeps both on screen`() {
        val placement = place(rowTop = -500f, rowBottom = 2000f)
        assertEquals(50f, placement.barTop)
        assertEquals(600f, placement.menuTop)
    }

    @Test
    fun `a message near the bottom rises until its menu fits below it`() {
        assertEquals(0f, lift(rowTop = 400f, rowBottom = 460f))
        // 780 + gap 8 + menu 200 = 988, 188 past the safe bottom.
        assertEquals(188f, lift(rowTop = 700f, rowBottom = 780f))
    }

    @Test
    fun `a tall message rises only while the bar keeps its place above it`() {
        assertEquals(200f - 8f - 50f - 50f, lift(rowTop = 200f, rowBottom = 780f))
        assertEquals(0f, lift(rowTop = -500f, rowBottom = 2000f))
    }

    private fun lift(rowTop: Float, rowBottom: Float) = reactionPickerLift(
        rowTop = rowTop,
        rowBottom = rowBottom,
        barHeight = 50f,
        menuHeight = 200f,
        safeTop = 50f,
        safeBottom = 800f,
        gap = 8f,
    )

    private fun place(rowTop: Float, rowBottom: Float) = placeReactionPicker(
        rowTop = rowTop,
        rowBottom = rowBottom,
        barHeight = 50f,
        menuHeight = 200f,
        safeTop = 50f,
        safeBottom = 800f,
        gap = 8f,
    )
}
