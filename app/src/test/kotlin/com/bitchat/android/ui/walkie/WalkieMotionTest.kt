package com.bitchat.android.ui.walkie

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WalkieMotionTest {

    private fun chip(name: String, width: Float) =
        TunerChip(TunerStation(name, name, Color.Blue, live = false, isPrivate = true), layout = null, width = width)

    private fun TunerRail.show(vararg chips: TunerChip) =
        update(chips.toList(), TunerStops.centers(FloatArray(chips.size) { chips[it].width }, gap = 10f))

    /** Where a chip is on screen, from the centre. */
    private fun TunerRail.at(name: String) = centerOf(name) - offset

    @Test
    fun aTapFindsTheChipThatIsDrawnThere() {
        val rail = TunerRail(start = 50f)
        rail.show(chip("mesh", 40f), chip("bob", 40f), chip("carol", 40f))
        val drawnAt = rail.centerOf("bob")
        rail.show(chip("mesh", 40f), chip("carol", 40f))
        // On the way out, and still what a finger there touches.
        assertEquals("bob", rail.keyAt(rail.offset + drawnAt - 50f))
        rail.forget("bob")

        rail.show(chip("mesh", 40f), chip("alice", 40f), chip("carol", 40f))
        assertEquals("mesh", rail.keyAt(rail.centerOf("mesh")))
    }

    @Test
    fun aNewcomerBeforeTheTunedChipMovesOnlyWhatIsBeforeIt() {
        val rail = TunerRail(start = 50f)
        rail.show(chip("mesh", 40f), chip("carol", 40f))
        assertEquals(0f, rail.at("carol"), 0f)

        rail.show(chip("mesh", 40f), chip("bob", 80f), chip("carol", 40f))
        assertEquals("nothing jumps", -50f, rail.at("mesh"), 0.001f)
        assertEquals(0f, rail.at("carol"), 0.001f)
        rail.arrival = 0.5f
        assertEquals(-95f, rail.at("mesh"), 0.001f)
        assertEquals("the tuned one stays put", 0f, rail.at("carol"), 0.001f)
        rail.arrival = 1f
        assertEquals(-140f, rail.at("mesh"), 0.001f)
        assertEquals(0f, rail.at("carol"), 0.001f)
    }

    @Test
    fun aGlideUnderWayMovesAlongWithTheRail() {
        val rail = TunerRail(start = 50f)
        rail.show(chip("mesh", 40f), chip("carol", 40f))
        // Set out from carol for someone 100 further on.
        rail.travel = 60f
        rail.show(chip("bob", 80f), chip("mesh", 40f), chip("carol", 40f))
        assertEquals(-10f, rail.at("carol"), 0.001f)
        rail.travel = 70f
        assertEquals(-20f, rail.at("carol"), 0.001f)
    }

    @Test
    fun whoLeavesStaysInPlaceUntilFadedAndTheOthersCloseTheGap() {
        val rail = TunerRail()
        rail.show(chip("mesh", 40f), chip("bob", 80f), chip("carol", 40f))
        rail.show(chip("mesh", 40f), chip("carol", 40f))
        assertEquals(listOf("bob"), rail.leaving.map { it.key })
        assertEquals(140f, rail.at("carol"), 0.001f)
        rail.arrival = 1f
        assertEquals(70f, rail.at("bob"), 0.001f)
        assertEquals(50f, rail.at("carol"), 0.001f)
        rail.forget("bob")
        assertTrue(rail.leaving.isEmpty())
    }

    @Test
    fun aNameThatArrivesWidensItsChipOverTime() {
        val rail = TunerRail()
        rail.show(chip("mesh", 40f), chip("bob", 80f))
        rail.show(chip("mesh", 40f), chip("bob", 120f))
        assertEquals(80f, rail.widthOf("bob"), 0.001f)
        rail.arrival = 1f
        assertEquals(120f, rail.widthOf("bob"), 0.001f)
    }

    private fun run(voice: Int, from: Long, to: Long) = WalkieRiverBuffer.Run(voice, from, to)

    @Test
    fun aTagFadesInAlsoAfterALongPause() {
        val tags = RiverTags()
        tags.begin(0)
        tags.end()
        val alphas = (0L..12L).map { frame ->
            tags.begin(60_000 + frame * 16)
            tags.tagOf(run(1, 500, 500 + frame), place = 200f, isAside = false).alpha.also { tags.end() }
        }
        assertEquals(0f, alphas.first(), 0f)
        assertEquals(1f, alphas.last(), 0f)
        assertTrue("$alphas", alphas.zipWithNext { a, b -> b - a }.max() < 0.2f)
    }

    @Test
    fun aTagMakesWayForANewerOneAndFadesWhereThereIsNoRoom() {
        val tags = RiverTags()
        fun frame(nowMs: Long, place: Float?, isAside: Boolean): RiverTags.Tag {
            tags.begin(nowMs)
            // Its end moves on as it is spoken, its start as it scrolls away.
            val tag = tags.tagOf(run(1, nowMs / 160, 100 + nowMs / 16), place, isAside)
            tags.end()
            return tag
        }
        frame(0, 200f, false)
        val places = (1L..14L).map { frame(it * 16, 150f, true).x }
        assertEquals(200f, places.first(), 0.001f)
        assertEquals(150f, places.last(), 0.001f)
        assertTrue("$places", places.zipWithNext { a, b -> a - b }.max() < 15f)

        val leaving = frame(15 * 16, null, false)
        assertTrue(leaving.alpha in 0.5f..0.95f)
        assertEquals(150f, leaving.x, 0.001f)
        assertEquals(0f, frame(30 * 16, null, false).alpha, 0f)
    }
}
