package com.bitchat.android.ui

import com.bitchat.android.ui.message.isNamedDay
import com.bitchat.android.ui.message.needsDayDivider
import com.bitchat.android.model.BitchatMessage
import java.util.Calendar
import java.util.Date
import java.util.GregorianCalendar
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DayDividerTest {

    private fun at(day: Int, hour: Int) = GregorianCalendar(2025, Calendar.MARCH, day, hour, 30).timeInMillis

    @Test
    fun `only today and yesterday go by their names`() {
        val now = at(day = 14, hour = 1)

        assertTrue(isNamedDay(at(14, 0), now))
        assertTrue(isNamedDay(at(13, 0), now))
        assertFalse(isNamedDay(at(12, 23), now))
        assertFalse("from a phone whose clock is ahead", isNamedDay(at(15, 2), now))
    }

    private fun message(day: Int, hour: Int) =
        BitchatMessage(sender = "alice", content = "hi", timestamp = Date(at(day, hour)))

    @Test
    fun `a chat that begins today has no day label`() {
        val now = at(day = 14, hour = 12)

        assertFalse(needsDayDivider(null, message(14, 9), now))
        assertFalse(needsDayDivider(message(14, 9), message(14, 10), now))
    }

    @Test
    fun `today is labelled below an earlier day`() {
        assertTrue(needsDayDivider(message(13, 23), message(14, 0), nowMs = at(14, 12)))
    }

    @Test
    fun `a chat that begins on another day says which`() {
        assertTrue(needsDayDivider(null, message(13, 23), nowMs = at(14, 0)))
        assertTrue(needsDayDivider(null, message(2, 9), nowMs = at(14, 12)))
    }
}
