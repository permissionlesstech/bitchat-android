package com.bitchat.android.ui.message

import java.util.Calendar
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
}
