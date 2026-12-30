package com.bitchat.android.ui.crew

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrewRadarLayoutTest {
    private val bounds = Rect(0f, 0f, 400f, 400f)
    private val name = Size(60f, 14f)

    private fun label(x: Float, y: Float) = RadarLabel(Offset(x, y), markerRadius = 15f, size = name)

    @Test
    fun `a name goes below its marker when nothing is in the way`() {
        val (slot, rect) = CrewRadarLayout.placeLabels(
            listOf(label(100f, 100f)),
            listOf(RadarObstacle(Offset(100f, 100f), 15f)),
            bounds,
            gap = 3f
        ).single()
        assertEquals(RadarLabelSlot.BELOW, slot)
        assertEquals(118f, rect.top, 0f)
    }

    @Test
    fun `a name moves off the marker in the middle`() {
        // Just above the middle mark: below would cover it.
        val (slot, rect) = CrewRadarLayout.placeLabels(
            listOf(label(200f, 170f)),
            listOf(RadarObstacle(Offset(200f, 170f), 15f), RadarObstacle(Offset(200f, 200f), 14f)),
            bounds,
            gap = 3f
        ).single()
        assertTrue(slot != RadarLabelSlot.BELOW)
        assertFalse(rect.overlaps(Rect(Offset(200f, 200f), 14f)))
    }

    @Test
    fun `a name keeps clear of what stands over the radar`() {
        val caption = Rect(150f, 115f, 250f, 140f)
        val (_, rect) = CrewRadarLayout.placeLabels(
            listOf(label(200f, 100f)),
            listOf(RadarObstacle(Offset(200f, 100f), 15f)),
            bounds,
            gap = 3f,
            taken = listOf(caption)
        ).single()
        assertFalse(rect.overlaps(caption))
    }

    @Test
    fun `labels on a round display stay within its edge`() {
        val center = Offset(200f, 200f)
        listOf(Offset(0f, 330f), Offset(340f, 340f), Offset(10f, 60f), Offset(170f, 395f)).forEach { corner ->
            val rect = CrewRadarLayout.intoCircle(Rect(corner, name), center, radius = 200f)
            assertEquals(name, rect.size)
            listOf(rect.topLeft, rect.topRight, rect.bottomLeft, rect.bottomRight).forEach {
                assertTrue("$corner", (it - center).getDistance() <= 200.01f)
            }
        }
        val inside = Rect(Offset(180f, 100f), name)
        assertEquals(inside, CrewRadarLayout.intoCircle(inside, center, radius = 200f))
    }

    @Test
    fun `names do not cover one another`() {
        val placed = CrewRadarLayout.placeLabels(
            listOf(label(200f, 100f), label(200f, 140f)),
            listOf(RadarObstacle(Offset(200f, 100f), 15f), RadarObstacle(Offset(200f, 140f), 15f)),
            bounds,
            gap = 3f
        )
        assertFalse(placed[0].second.overlaps(placed[1].second))
    }

    @Test
    fun `a name at the edge stays on the canvas`() {
        val rect = CrewRadarLayout.placeLabels(
            listOf(label(395f, 395f)),
            listOf(RadarObstacle(Offset(395f, 395f), 15f)),
            bounds,
            gap = 3f
        ).single().second
        assertTrue(rect.left >= 0f && rect.right <= 400f && rect.top >= 0f && rect.bottom <= 400f)
    }

    @Test
    fun `a name keeps its side while it still fits`() {
        val (slot, _) = CrewRadarLayout.placeLabels(
            listOf(label(100f, 100f)),
            listOf(RadarObstacle(Offset(100f, 100f), 15f)),
            bounds,
            gap = 3f,
            previous = listOf(RadarLabelSlot.RIGHT)
        ).single()
        assertEquals(RadarLabelSlot.RIGHT, slot)
    }

    @Test
    fun `ring distances move to a clear diagonal and stay there`() {
        val center = Offset(200f, 200f)
        val size = Size(30f, 10f)
        fun rects(angle: Float) = (1..3).map {
            CrewRadarLayout.ringLabelRect(center, 50f * it, angle, size, gap = 3f)
        }
        // A member right on the lower right diagonal.
        val member = RadarObstacle(rects(135f)[1].center, 15f)

        val angle = CrewRadarLayout.ringLabelAngle(::rects, listOf(member), emptyList(), bounds, previous = null)
        assertTrue(angle != 135f)
        assertEquals(
            angle,
            CrewRadarLayout.ringLabelAngle(::rects, listOf(member), emptyList(), bounds, previous = angle),
            0f
        )
        assertEquals(
            135f,
            CrewRadarLayout.ringLabelAngle(::rects, emptyList(), emptyList(), bounds, previous = null),
            0f
        )
    }
}
