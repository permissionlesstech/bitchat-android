package com.bitchat.android.ui

import com.bitchat.android.ui.geohash.GeohashEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class GeohashEntryTest {
    // Synthetic cells near the coordinate origin.
    private val onMap = "s0000"
    private val entry = GeohashEntry()

    @Test
    fun `the field follows the map until something is typed`() {
        assertEquals(onMap, entry.text(onMap))
        assertEquals(onMap, entry.target(onMap))

        entry.type("s1")

        assertEquals("s1", entry.text(onMap))
        assertEquals("s1", entry.target(onMap))
    }

    @Test
    fun `moving the map by hand forgets what was typed`() {
        entry.type("s1")
        entry.followMap()

        assertEquals("s00", entry.text("s00"))
        assertEquals("s00", entry.target("s00"))
    }

    @Test
    fun `an empty field leads nowhere, not to the place on the map`() {
        entry.type("")

        assertEquals("", entry.text(onMap))
        assertNull(entry.target(onMap))
    }
}
