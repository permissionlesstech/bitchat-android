package com.bitchat.watch.ui

import android.text.format.DateFormat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/** The clock of a message, the way the watch is set to show time. */
internal fun messageTimeFormat(is24Hour: Boolean, locale: Locale, zone: TimeZone): SimpleDateFormat =
    SimpleDateFormat(if (is24Hour) "HH:mm" else "h:mm a", locale)
        .apply { timeZone = zone }

/** Read again on each composition, so a new time zone or clock setting takes effect. */
@Composable
internal fun rememberMessageTimeFormat(): SimpleDateFormat {
    val is24Hour = DateFormat.is24HourFormat(LocalContext.current)
    val locale = LocalConfiguration.current.locales[0]
    val zone = TimeZone.getDefault()
    return remember(is24Hour, locale, zone.id) { messageTimeFormat(is24Hour, locale, zone) }
}
