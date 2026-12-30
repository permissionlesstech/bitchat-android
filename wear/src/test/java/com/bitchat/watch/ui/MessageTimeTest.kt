package com.bitchat.watch.ui

import java.util.Date
import java.util.Locale
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class MessageTimeTest {
    private val afternoon = Date(13 * 3_600_000L + 5 * 60_000L)
    private fun show(is24Hour: Boolean, zone: String = "UTC") =
        messageTimeFormat(is24Hour, Locale.US, TimeZone.getTimeZone(zone)).format(afternoon)

    @Test
    fun `a 24 hour watch shows the hour past twelve`() {
        assertEquals("13:05", show(is24Hour = true))
    }

    @Test
    fun `a 12 hour watch shows the half of the day`() {
        val shown = show(is24Hour = false)
        assertTrue(shown, shown.startsWith("1:05"))
        assertTrue(shown, shown.endsWith("PM"))
    }

    @Test
    fun `the time follows the zone it is asked for`() {
        assertEquals("18:35", show(is24Hour = true, zone = "Asia/Kolkata"))
    }

    @Test
    fun `a 12 hour watch follows the locale field order`() {
        val korean = messageTimeFormat(false, Locale.KOREA, TimeZone.getTimeZone("UTC")).format(afternoon)
        assertTrue(korean, korean.contains("1:05"))
        assertTrue(korean, korean.indexOf("1:05") > 0)
    }
}
