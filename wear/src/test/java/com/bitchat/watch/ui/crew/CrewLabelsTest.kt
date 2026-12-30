package com.bitchat.watch.ui.crew

import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewShare
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.groups.crew.CrewShareHealth
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrewLabelsTest {
    private val now = CrewTestData.NOW

    private fun caption(state: CrewState) = radarCaption(state, CrewActions()) { }

    @Test
    fun `time left is rounded so that a new share does not look shorter`() {
        fun left(minutes: Long) = timeLeftLabel(CrewShare(CrewShareDuration.THREE_HOURS, now + minutes * 60_000), now)
        assertEquals("3 h", left(179))
        assertEquals("119 min", left(119))
        assertEquals("1 min", left(0))
        assertEquals(null, timeLeftLabel(CrewShare(CrewShareDuration.UNTIL_STOPPED, null), now))
    }

    @Test
    fun `the latest call for help is named and the rest counted`() {
        val alerts = listOf(
            CrewTestData.pin("alice", status = CrewCheckInStatus.SOS),
            CrewTestData.pin("bob", status = CrewCheckInStatus.NEED_HELP)
        )
        assertEquals("alice sent SOS +1", alertLabel(alerts))
        assertEquals("bob needs help", alertLabel(alerts.drop(1)))
    }

    @Test
    fun `a share that reaches no one is a problem and one on its way is not`() {
        val share = CrewShare(CrewShareDuration.ONE_HOUR, now + 60_000)
        assertEquals("No one in range" to true, shareLabel(share, CrewShareHealth.NOT_SENT, now))
        assertFalse(shareLabel(share, CrewShareHealth.LOCATING, now).second)
    }

    @Test
    fun `our own position is only called shared while it is`() {
        val local = CrewTestData.state(localPosition = CrewTestData.place(0.0, 0.0))
        assertEquals("Not shared", caption(local).text)
        assertEquals("Finding you…", caption(CrewTestData.state().copy(showsPosition = true)).text)
        assertEquals("Show me", caption(CrewTestData.state(CrewTestData.crew)).text)
    }

    @Test
    fun `pointing the watch at someone is felt once, also with a trembling hand`() {
        val facing = RadarFacing()
        assertFalse(facing.update(mapOf("alice" to 40f, "bob" to 200f)))
        assertTrue(facing.update(mapOf("alice" to 4f, "bob" to 164f)))
        assertFalse(facing.update(mapOf("alice" to 350f, "bob" to 150f)))
        assertFalse(facing.update(mapOf("alice" to 2f, "bob" to 162f)))
        assertFalse(facing.update(mapOf("alice" to 30f, "bob" to 190f)))
        assertTrue(facing.update(mapOf("alice" to 358f, "bob" to 158f)))
    }

    @Test
    fun `turning straight from one member to another is felt again`() {
        val facing = RadarFacing()
        assertTrue(facing.update(mapOf("alice" to 0f, "bob" to 30f)))
        assertTrue(facing.update(mapOf("alice" to 330f, "bob" to 0f)))
    }
}
