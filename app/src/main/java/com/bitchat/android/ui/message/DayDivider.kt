package com.bitchat.android.ui.message

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperRuleLabel
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private const val MILLIS_PER_DAY = 86_400_000L

private fun localDayBucket(timestampMs: Long, tz: TimeZone = TimeZone.getDefault()): Long =
    Math.floorDiv(timestampMs + tz.getOffset(timestampMs), MILLIS_PER_DAY)

/** True when [current] falls on a different local calendar day from [previous]. */
fun startsNewDay(previous: BitchatMessage?, current: BitchatMessage): Boolean {
    if (previous == null) return true
    val tz = TimeZone.getDefault()
    return localDayBucket(previous.timestamp.time, tz) != localDayBucket(current.timestamp.time, tz)
}

/** A chat that begins today needs no label: messages without one are read as today's. */
internal fun needsDayDivider(previous: BitchatMessage?, current: BitchatMessage, nowMs: Long): Boolean =
    if (previous == null) localDayBucket(current.timestamp.time) != localDayBucket(nowMs)
    else startsNewDay(previous, current)

/** Today and yesterday go by their names; "3 days ago" would leave the reader to work out the date. */
internal fun isNamedDay(timestampMs: Long, nowMs: Long): Boolean =
    localDayBucket(nowMs) - localDayBucket(timestampMs) in 0L..1L

/** `TODAY`, `YESTERDAY` or `FRI, DEC 18`, localised by the platform, between two hairlines. */
@Composable
fun PaperDayDivider(date: Date, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val nowMs = System.currentTimeMillis()
    val todayBucket = localDayBucket(nowMs)
    val locale = LocalConfiguration.current.locales[0] ?: Locale.ROOT
    val label = remember(date, todayBucket, locale) {
        if (isNamedDay(date.time, nowMs)) {
            DateUtils.getRelativeTimeSpanString(date.time, nowMs, DateUtils.DAY_IN_MILLIS).toString()
        } else {
            // The year is added by itself once it is another one.
            DateUtils.formatDateTime(
                context,
                date.time,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_ABBREV_MONTH or
                    DateUtils.FORMAT_SHOW_WEEKDAY or DateUtils.FORMAT_ABBREV_WEEKDAY,
            )
        }
    }
    // As much room under the rule as over it.
    Box(modifier = modifier.fillMaxWidth().padding(vertical = 14.dp)) {
        PaperRuleLabel(text = label)
    }
}
