package com.bitchat.android.ui.message

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.text.SimpleDateFormat
import java.util.Locale

/** 24-hour transcript timestamp; seconds add noise without helping conversation scanning. */
internal const val CHAT_TIMESTAMP_PATTERN = "HH:mm"

/** The transcript time pattern for [locale]: `21:05`, or `9:05 PM` where the user keeps 12 hours. */
internal fun messageTimePattern(locale: Locale, is24Hour: Boolean): String =
    if (is24Hour) CHAT_TIMESTAMP_PATTERN
    else android.text.format.DateFormat.getBestDateTimePattern(locale, "hma")

/** Formats message times the way the phone's clock does. */
@Composable
internal fun rememberMessageTimeFormatter(): SimpleDateFormat {
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val is24Hour = android.text.format.DateFormat.is24HourFormat(LocalContext.current)
    return remember(locale, is24Hour) {
        SimpleDateFormat(messageTimePattern(locale, is24Hour), locale)
    }
}
