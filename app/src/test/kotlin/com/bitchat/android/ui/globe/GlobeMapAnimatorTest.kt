package com.bitchat.android.ui.globe

import androidx.compose.ui.geometry.Offset
import com.bitchat.android.geohash.Geohash
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The map's names and cell frames, sampled frame by frame. Cells are of a synthetic grid at 0, 0. */
class GlobeMapAnimatorTest {

    private val frame = 16_000_000L
    private var now = 1_000_000_000L

    private val west = Geohash.encode(1.0, 1.0, 3)
    private val east = Geohash.encode(1.0, 2.5, 3)

    private fun GlobeMapAnimator.nextFrame(after: Long = frame) {
        now += after
        beginFrame(now)
    }

    private fun assertGlides(values: List<Float>, from: Float, to: Float) {
        assertEquals("starts at", from, values.first(), 0.001f)
        assertEquals("ends at", to, values.last(), 0.001f)
        val largest = values.zipWithNext { a, b -> abs(b - a) }.max()
        assertTrue("largest step $largest: $values", largest < abs(to - from) * 0.3f)
    }

    @Test
    fun `the first frame shows the selection at once`() {
        val animator = GlobeMapAnimator()
        animator.nextFrame()
        animator.updateCells(west)

        assertEquals(1f, animator.selectedCell?.selectedFrame)
        assertEquals(9, animator.cells.size)
        assertTrue(animator.cells.filter { it.isNeighbor }.all { it.neighborFrame == 1f })
        assertFalse(animator.isAnimating)
    }

    @Test
    fun `crossing into the next cell trades frames over time and comes to rest`() {
        val animator = GlobeMapAnimator()
        animator.nextFrame()
        animator.updateCells(west)
        val old = checkNotNull(animator.selectedCell)
        val new = animator.cells.first { it.geohash == east }
        val shared = animator.cells.filter { it.geohash in Geohash.neighborsSamePrecision(east) && it != old }

        val leaving = mutableListOf(old.selectedFrame)
        val coming = mutableListOf(new.selectedFrame)
        // A long rest before, which must not count as time that has passed.
        animator.nextFrame(after = 5_000_000_000L)
        repeat(30) {
            animator.updateCells(east)
            leaving += old.selectedFrame
            coming += new.selectedFrame
            assertTrue("cells of both grids stay", shared.isNotEmpty() && shared.all { it.neighborFrame == 1f })
            animator.nextFrame()
        }

        assertGlides(leaving, 1f, 0f)
        assertGlides(coming, 0f, 1f)
        animator.updateCells(east)
        assertFalse(animator.isAnimating)
        assertEquals("the old cells are let go of", 9, animator.cells.size)
    }

    @Test
    fun `a flight past many cells does not pile them up`() {
        val animator = GlobeMapAnimator()
        for (step in 0 until 400) {
            animator.nextFrame()
            animator.updateCells(Geohash.encode(1.0, step * 0.4 - 80, 1 + step % 8))
            assertTrue(animator.cells.size <= GlobeMapAnimator.MAX_CELLS)
            assertNotNull(animator.selectedCell)
        }
    }

    private val city = LandData.City("Somewhere", 0f, 0f, rank = 1, capital = true, megacity = false)

    /** One frame of a name 50 wide beside a dot at 100, 50, with [blocked] in the way. */
    private fun GlobeMapAnimator.placeCity(vararg blocked: Pair<Float, Float>): CityTracks {
        nextFrame()
        val tracks = updateCities(listOfCity)
        val labels = LabelPlacer().apply { reset(emptyList(), Offset.Zero, padding = 3f) }
        blocked.forEach { (from, to) -> labels.block(from, 40f, to, 60f) }
        tracks.x[0] = 100f
        tracks.y[0] = 50f
        tracks.nameWidth[0] = 50f
        tracks.dot[0] = labels.block(98f, 48f, 102f, 52f)
        placeCityName(0, true, labels, gap = 6f, top = 45f, bottom = 55f, screenWidth = 400f, tolerance = 2f)
        return tracks
    }

    private val listOfCity = listOf(city)

    @Test
    fun `a name crosses to the other side of its dot and stays there while it fits`() {
        val animator = GlobeMapAnimator()
        val tracks = animator.placeCity()
        assertEquals(1f, tracks.right[0])

        val right = mutableListOf(1f)
        val left = mutableListOf(0f)
        repeat(20) {
            animator.placeCity(130f to 140f)
            right += tracks.right[0]
            left += tracks.left[0]
        }
        assertGlides(right, 1f, 0f)
        assertGlides(left, 0f, 1f)
        assertFalse(animator.isAnimating)

        // The right is free again, but the left still fits.
        repeat(20) { animator.placeCity() }
        assertEquals(1f, tracks.left[0])
        assertEquals(0f, tracks.right[0])
    }

    @Test
    fun `a name that is shown may come closer to others than a new one`() {
        // 2 px from the end of the name, within the padding of 3.
        val near = 158f to 170f
        val shown = GlobeMapAnimator()
        shown.placeCity()
        assertEquals(1f, shown.placeCity(near).right[0])
        val new = GlobeMapAnimator().placeCity(near)
        assertEquals("a new one goes to the free side", 1f, new.left[0])
    }

    @Test
    fun `a name without room fades out where it was`() {
        val animator = GlobeMapAnimator()
        val tracks = animator.placeCity()
        val alphas = mutableListOf(1f)
        repeat(20) {
            animator.placeCity(130f to 140f, 60f to 70f)
            alphas += tracks.right[0]
            assertEquals(0f, tracks.left[0])
        }
        assertGlides(alphas, 1f, 0f)
    }

    @Test
    fun `the name of the selected cell slides from its middle to under the crosshair`() {
        val animator = GlobeMapAnimator()
        fun place(isMiddleFree: Boolean): Float {
            animator.nextFrame()
            animator.updateCells(west)
            val labels = LabelPlacer().apply { reset(emptyList(), Offset.Zero, padding = 3f) }
            if (!isMiddleFree) labels.block(90f, 90f, 110f, 110f)
            return animator.placeName(
                checkNotNull(animator.selectedCell), labels, x = 100f, halfWidth = 20f, halfHeight = 6f,
                middle = 100f, below = 130f, above = 70f, tolerance = 2f
            )
        }
        val ys = mutableListOf(place(isMiddleFree = true))
        repeat(40) { ys += place(isMiddleFree = false) }

        assertGlides(ys, 100f, 130f)
        assertFalse(animator.isAnimating)
        assertEquals(1f, animator.selectedCell?.name)
    }

    @Test
    fun `without animations every change is instant`() {
        val animator = GlobeMapAnimator(durationScale = 0f)
        animator.nextFrame()
        animator.updateCells(west)
        animator.nextFrame()
        animator.updateCells(east)

        assertEquals(1f, animator.selectedCell?.selectedFrame)
        assertFalse(animator.isAnimating)
    }

    @Test
    fun `the dots of smaller cities come in over a stretch of zoom`() {
        assertEquals(1f, cityRankAlpha(rank = 0, zoom = 1f))
        assertEquals(0f, cityRankAlpha(rank = 3, zoom = 2f))
        assertTrue(cityRankAlpha(rank = 3, zoom = 2.3f) in 0.01f..0.99f)
        assertEquals(1f, cityRankAlpha(rank = 3, zoom = 3f))
        assertEquals(0f, cityRankAlpha(rank = 9, zoom = 30f))
        assertEquals(1f, cityRankAlpha(rank = 9, zoom = 60f))
    }
}
