package com.bitchat.android.ui.crew

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.groups.crew.CrewCardinal
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.util.RtlBidiHelper
import java.text.NumberFormat
import kotlin.math.roundToInt

/** The glyph for a status in our own interface; the message a check-in posts keeps its emoji. */
internal fun crewStatusIcon(status: CrewCheckInStatus): ImageVector = when (status) {
    CrewCheckInStatus.SAFE -> PaperIcons.CircleCheck
    CrewCheckInStatus.MOVING -> PaperIcons.Footprints
    CrewCheckInStatus.AT_MEETUP -> PaperIcons.Flag
    CrewCheckInStatus.NEED_HELP -> PaperIcons.LifeBuoy
    CrewCheckInStatus.SOS -> PaperIcons.Siren
}

/** For places that a small phone leaves little room for. */
@StringRes
internal fun crewStatusShortLabel(status: CrewCheckInStatus): Int =
    if (status == CrewCheckInStatus.AT_MEETUP) R.string.crew_status_meetup_short else crewStatusLabel(status)

@StringRes
internal fun crewStatusLabel(status: CrewCheckInStatus): Int = when (status) {
    CrewCheckInStatus.SAFE -> R.string.crew_status_safe
    CrewCheckInStatus.MOVING -> R.string.crew_status_moving
    CrewCheckInStatus.AT_MEETUP -> R.string.crew_status_at_meetup
    CrewCheckInStatus.NEED_HELP -> R.string.crew_status_need_help
    CrewCheckInStatus.SOS -> R.string.crew_status_sos
}

@Composable
internal fun formatCrewDistance(meters: Double): String =
    if (meters < 1000) {
        RtlBidiHelper.isolate(stringResource(R.string.crew_distance_meters, meters.roundToInt()))
    } else {
        val kilometers = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (meters < 10_000) 1 else 0
        }.format(meters / 1000)
        RtlBidiHelper.isolate(stringResource(R.string.crew_distance_kilometers, kilometers))
    }

@Composable
internal fun crewRelativeTime(timeMs: Long, nowMs: Long): String =
    if (nowMs - timeMs < DateUtils.MINUTE_IN_MILLIS) {
        stringResource(R.string.crew_just_now)
    } else {
        DateUtils.getRelativeTimeSpanString(
            timeMs, nowMs, DateUtils.MINUTE_IN_MILLIS, DateUtils.FORMAT_ABBREV_RELATIVE
        ).toString()
    }

/** How a direction is written next to a distance, and how TalkBack says it. */
internal class CrewCardinalLabels(@StringRes val short: Int, @StringRes val spoken: Int)

internal fun CrewCardinal.labels(): CrewCardinalLabels = when (this) {
    CrewCardinal.N -> CrewCardinalLabels(R.string.crew_direction_n, R.string.cd_crew_direction_n)
    CrewCardinal.NE -> CrewCardinalLabels(R.string.crew_direction_ne, R.string.cd_crew_direction_ne)
    CrewCardinal.E -> CrewCardinalLabels(R.string.crew_direction_e, R.string.cd_crew_direction_e)
    CrewCardinal.SE -> CrewCardinalLabels(R.string.crew_direction_se, R.string.cd_crew_direction_se)
    CrewCardinal.S -> CrewCardinalLabels(R.string.crew_direction_s, R.string.cd_crew_direction_s)
    CrewCardinal.SW -> CrewCardinalLabels(R.string.crew_direction_sw, R.string.cd_crew_direction_sw)
    CrewCardinal.W -> CrewCardinalLabels(R.string.crew_direction_w, R.string.cd_crew_direction_w)
    CrewCardinal.NW -> CrewCardinalLabels(R.string.crew_direction_nw, R.string.cd_crew_direction_nw)
}

@Composable
internal fun crewMinutes(durationMs: Long): String {
    val count = (durationMs / DateUtils.MINUTE_IN_MILLIS).toInt()
    return pluralStringResource(R.plurals.crew_duration_minutes, count, count)
}

@Composable
internal fun crewSeconds(durationMs: Long): String {
    val count = (durationMs / DateUtils.SECOND_IN_MILLIS).toInt()
    return pluralStringResource(R.plurals.crew_duration_seconds, count, count)
}
