package com.bitchat.watch.ui.crew

import androidx.compose.ui.graphics.vector.ImageVector
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.groups.CrewCardinal
import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.groups.CrewMemberPin
import com.bitchat.android.groups.CrewShare
import com.bitchat.android.groups.CrewShareDuration
import com.bitchat.android.groups.CrewShareHealth
import java.text.NumberFormat
import kotlin.math.roundToInt

// How the watch puts Crew Mode into words, short enough for its display.

internal val CrewCheckInStatus.label: String
    get() = when (this) {
        CrewCheckInStatus.SAFE -> "Safe"
        CrewCheckInStatus.MOVING -> "Moving"
        CrewCheckInStatus.AT_MEETUP -> "Meetup"
        CrewCheckInStatus.NEED_HELP -> "Need help"
        CrewCheckInStatus.SOS -> "SOS"
    }

internal val CrewCheckInStatus.icon: ImageVector
    get() = when (this) {
        CrewCheckInStatus.SAFE -> PaperIcons.CircleCheck
        CrewCheckInStatus.MOVING -> PaperIcons.Footprints
        CrewCheckInStatus.AT_MEETUP -> PaperIcons.Flag
        CrewCheckInStatus.NEED_HELP -> PaperIcons.LifeBuoy
        CrewCheckInStatus.SOS -> PaperIcons.Siren
    }

internal val CrewShareDuration.label: String
    get() = when (this) {
        CrewShareDuration.ONE_HOUR -> "1 h"
        CrewShareDuration.FOUR_HOURS -> "4 h"
        CrewShareDuration.EIGHT_HOURS -> "8 h"
        CrewShareDuration.TWENTY_FOUR_HOURS -> "24 h"
        CrewShareDuration.UNTIL_STOPPED -> "∞"
    }

internal val CrewShareDuration.spoken: String
    get() = when (this) {
        CrewShareDuration.ONE_HOUR -> "for 1 hour"
        CrewShareDuration.FOUR_HOURS -> "for 4 hours"
        CrewShareDuration.EIGHT_HOURS -> "for 8 hours"
        CrewShareDuration.TWENTY_FOUR_HOURS -> "for 24 hours"
        CrewShareDuration.UNTIL_STOPPED -> "until you stop"
    }

internal val CrewCardinal.spoken: String
    get() = when (this) {
        CrewCardinal.N -> "north"
        CrewCardinal.NE -> "northeast"
        CrewCardinal.E -> "east"
        CrewCardinal.SE -> "southeast"
        CrewCardinal.S -> "south"
        CrewCardinal.SW -> "southwest"
        CrewCardinal.W -> "west"
        CrewCardinal.NW -> "northwest"
    }

internal fun distanceLabel(meters: Double): String =
    if (meters < 1000) {
        "${meters.roundToInt()} m"
    } else {
        val kilometers = NumberFormat.getNumberInstance().apply {
            maximumFractionDigits = if (meters < 10_000) 1 else 0
        }.format(meters / 1000)
        "$kilometers km"
    }

internal fun ageLabel(sentAtMs: Long, nowMs: Long): String {
    val minutes = (nowMs - sentAtMs) / MINUTE_MS
    return when {
        minutes < 1 -> "now"
        minutes < 60 -> "$minutes min"
        else -> "${minutes / 60} h"
    }
}

/** What is left of [share], or null when it goes on until stopped. */
internal fun timeLeftLabel(share: CrewShare, nowMs: Long): String? {
    val leftMs = ((share.untilMs ?: return null) - nowMs).coerceAtLeast(0)
    return if (leftMs >= 2 * HOUR_MS) {
        // To the nearest hour, so that a share of four hours does not start out at three.
        "${(leftMs.toDouble() / HOUR_MS).roundToInt()} h"
    } else {
        "${((leftMs + MINUTE_MS - 1) / MINUTE_MS).coerceAtLeast(1)} min"
    }
}

/** What sharing is doing right now, and whether that is a problem the user should see. */
internal fun shareLabel(share: CrewShare, health: CrewShareHealth, nowMs: Long): Pair<String, Boolean> =
    when (health) {
        CrewShareHealth.IDLE, CrewShareHealth.LOCATING -> "Finding you…" to false
        CrewShareHealth.LIVE ->
            listOfNotNull("Live", timeLeftLabel(share, nowMs)).joinToString(" · ") to false
        CrewShareHealth.NO_FIX -> "No fix. Go outdoors" to true
        CrewShareHealth.UNAVAILABLE -> "No location" to true
        CrewShareHealth.NOT_SENT -> "No one in range" to true
    }

/** The latest of [alerts], and how many more there are. */
internal fun alertLabel(alerts: List<CrewMemberPin>): String {
    val pin = alerts.first()
    val what = if (pin.checkIn?.value?.status == CrewCheckInStatus.SOS) "sent SOS" else "needs help"
    return "${pin.nickname} $what" + if (alerts.size > 1) " +${alerts.size - 1}" else ""
}

private const val MINUTE_MS = 60_000L
private const val HOUR_MS = 60 * MINUTE_MS
