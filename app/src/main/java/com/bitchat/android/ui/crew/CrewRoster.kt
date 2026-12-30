package com.bitchat.android.ui.crew

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.groups.crew.CrewCheckInOutcome
import com.bitchat.android.groups.crew.CrewCheckInStatus
import com.bitchat.android.groups.crew.CrewMemberPin
import com.bitchat.android.groups.crew.CrewRadarCenter
import com.bitchat.android.groups.crew.CrewRelativeVector
import com.bitchat.android.ui.people.PeerAvatar
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType

/** Urgent members first, then everyone else from nearest to farthest from the radar's center. */
internal fun crewRosterOrder(
    pins: List<CrewMemberPin>,
    center: CrewRadarCenter?
): List<CrewMemberPin> = pins.sortedWith(
    compareByDescending<CrewMemberPin> { it.checkIn?.value?.status?.isUrgent == true }
        .thenBy { pin ->
            val location = pin.place
            if (center != null && location != null) center.vectorTo(location).distanceMeters
            else Double.MAX_VALUE
        }
)

/** Where the names in the crew list start: past the padding, the avatar and its gutter. */
internal val CrewMemberDividerInset = PaperSpacing.Card + 44.dp + 12.dp

@Composable
private fun CrewRow(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 64.dp)
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content
    )
}

/** The line beneath a member's name. The passing of time does not make it another [kind]. */
@Immutable
private data class CrewRowStatus(val icon: ImageVector?, val detail: String?, val age: String?) {
    val kind: Any get() = Triple(icon, detail, age != null)
}

/** A name with what we know about the member beneath it: a status, how long ago, or both. */
@Composable
private fun RowScope.CrewRowText(
    name: String,
    detail: String?,
    age: String?,
    icon: ImageVector?,
    isUrgent: Boolean
) {
    val palette = LocalPaperPalette.current
    val detailColor = if (isUrgent) palette.accentRed else palette.inkMuted
    val detailText: @Composable (String) -> Unit = { text ->
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall.copy(
                fontWeight = if (isUrgent) FontWeight.SemiBold else FontWeight.Normal
            ),
            color = detailColor
        )
    }
    Spacer(modifier = Modifier.width(12.dp))
    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = name,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        val status = CrewRowStatus(icon, detail, age)
        PaperSwap(status, contentKey = { it.kind }) { shown ->
            Box(
                modifier = Modifier
                    .easedTextHeight()
                    // Only the current one is read out while they change over.
                    .then(if (shown.kind == status.kind) Modifier else Modifier.clearAndSetSemantics { })
            ) {
                InlineOrStacked(
                    first = shown.detail?.let {
                        {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (shown.icon != null) {
                                    Icon(
                                        shown.icon,
                                        contentDescription = null,
                                        tint = detailColor,
                                        modifier = Modifier.size(14.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                }
                                detailText(it)
                            }
                        }
                    },
                    separator = { Box(modifier = Modifier.padding(horizontal = 4.dp)) { detailText("·") } },
                    second = shown.age?.let { { detailText(it) } }
                )
            }
        }
    }
    Spacer(modifier = Modifier.width(8.dp))
}

/**
 * [first] and [second] on one line with [separator] between them or, where they do not fit,
 * beneath one another without it. Either breaks between the two, never inside one.
 */
@Composable
private fun InlineOrStacked(
    first: (@Composable () -> Unit)?,
    separator: @Composable () -> Unit,
    second: (@Composable () -> Unit)?
) {
    if (first == null || second == null) {
        (first ?: second)?.invoke()
        return
    }
    Layout(contents = listOf(first, separator, second)) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val (start, between, end) = measurables.map { it.single().measure(loose) }
        val inline = listOf(start, between, end)
        if (inline.sumOf { it.width } <= constraints.maxWidth) {
            val height = inline.maxOf { it.height }
            layout(inline.sumOf { it.width }, height) {
                var x = 0
                inline.forEach {
                    it.placeRelative(x, (height - it.height) / 2)
                    x += it.width
                }
            }
        } else {
            layout(maxOf(start.width, end.width), start.height + end.height) {
                start.placeRelative(0, 0)
                end.placeRelative(0, start.height)
            }
        }
    }
}

/** Our own status and, right beneath it, the buttons that change it. */
@Composable
internal fun CrewOwnRow(
    nickname: String,
    pin: CrewMemberPin?,
    lastCheckIn: CrewCheckInOutcome?,
    nowMs: Long,
    onCheckIn: (CrewCheckInStatus) -> Unit,
    onSosHeld: () -> Unit
) {
    val hasFailed = lastCheckIn?.isSent == false
    val checkIn = pin?.checkIn
    val status = checkIn?.value?.status
    val detail = when {
        hasFailed -> stringResource(R.string.crew_check_in_failed)
        status != null -> stringResource(crewStatusShortLabel(status))
        else -> stringResource(R.string.crew_not_checked_in)
    }
    val isFresh = hasFailed || checkIn == null || nowMs - checkIn.sentAtMs < DateUtils.MINUTE_IN_MILLIS
    val name = stringResource(R.string.crew_you)
    CrewRow(
        modifier = Modifier.semantics(mergeDescendants = true) {
            // Says how a check-in went, but not its age every minute from then on.
            if (isFresh) liveRegion = LiveRegionMode.Polite
        }
    ) {
        PeerAvatar(
            name = nickname.ifBlank { name },
            color = LocalPaperPalette.current.accentOrange,
            modifier = Modifier.clearAndSetSemantics { }
        )
        CrewRowText(
            name = name,
            detail = detail,
            age = checkIn?.takeIf { !hasFailed }?.let { crewRelativeTime(it.sentAtMs, nowMs) },
            icon = status?.takeIf { !hasFailed }?.let(::crewStatusIcon),
            isUrgent = hasFailed || status?.isUrgent == true
        )
        PaperReveal(
            pin?.location?.value?.accuracyMeters?.takeIf { it in 1 until 0xFFFF },
            style = PaperRevealStyle.Inline
        ) {
            Text(
                text = stringResource(R.string.crew_accuracy, formatCrewDistance(it.toDouble())),
                style = PaperType.monoValue.copy(textDirection = TextDirection.Content),
                color = LocalPaperPalette.current.inkFaint
            )
        }
    }
    CrewCheckInButtons(status, onCheckIn, onSosHeld)
}

@Composable
internal fun CrewMemberRow(
    pin: CrewMemberPin,
    center: CrewRadarCenter?,
    nowMs: Long,
    heading: () -> Float
) {
    val palette = LocalPaperPalette.current
    val checkIn = pin.checkIn
    val status = checkIn?.value?.status
    val isUrgent = status?.isUrgent == true
    val location = pin.place
    val centerMember = (center as? CrewRadarCenter.Member)?.pin
    val isCenter = centerMember?.fingerprint == pin.fingerprint
    // From us with a direction, or from the member at the center without one.
    val vector = if (
        !isCenter && location != null &&
        (center is CrewRadarCenter.Self || center is CrewRadarCenter.Member)
    ) {
        center.vectorTo(location)
    } else {
        null
    }
    val fromName = centerMember?.nickname
    val isPast = pin.location == null && pin.lastSeen != null
    val lastSeen = stringResource(R.string.crew_last_seen)
    val age = (checkIn?.sentAtMs ?: pin.placeAtMs ?: pin.lastSeen?.heardAtMs)?.let { crewRelativeTime(it, nowMs) }
    val detail = status?.let { stringResource(crewStatusShortLabel(it)) } ?: lastSeen.takeIf { isPast }
    val trailing = when {
        // Where they were, or where whoever heard them was.
        vector != null && isPast -> "~" + formatCrewDistance(vector.distanceMeters)
        vector != null -> formatCrewDistance(vector.distanceMeters)
        isCenter -> stringResource(R.string.crew_member_is_center)
        // The row already says "Last seen", and how far away takes a position of ours.
        location != null && isPast -> ""
        location != null -> stringResource(R.string.crew_member_no_reference)
        else -> stringResource(R.string.crew_member_no_pin)
    }
    val description = listOfNotNull(
        vector?.let {
            if (fromName != null) {
                stringResource(R.string.cd_crew_member_from, pin.nickname, trailing, fromName)
            } else {
                stringResource(
                    R.string.cd_crew_radar_member,
                    pin.nickname,
                    trailing,
                    stringResource(it.cardinal.labels().spoken)
                )
            }
        } ?: pin.nickname,
        trailing.takeIf { vector == null && it.isNotEmpty() },
        status?.let { stringResource(crewStatusLabel(it)) },
        lastSeen.takeIf { isPast && status == null },
        age,
        pin.batteryPercent?.let { stringResource(R.string.cd_crew_battery, it) }
    ).joinToString(", ")

    CrewRow(
        modifier = Modifier
            .background(
                if (isUrgent) palette.accentRed.copy(alpha = if (palette.isDark) 0.10f else 0.06f)
                else Color.Transparent
            )
            .clearAndSetSemantics { contentDescription = description }
    ) {
        CrewMemberAvatar(pin)
        CrewRowText(pin.nickname, detail, age, status?.let(::crewStatusIcon), isUrgent)
        Column(horizontalAlignment = Alignment.End) {
            PaperSwap(
                CrewRowPlace(trailing, vector, hasArrow = vector != null && fromName == null),
                alignment = Alignment.CenterEnd,
                contentKey = { it.kind }
            ) { shown ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (shown.vector != null && shown.hasArrow) {
                        CrewBearingArrow(
                            shown.vector,
                            if (isUrgent) palette.accentRed else crewMemberColor(pin, isSelf = false),
                            15.dp,
                            heading
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = shown.text,
                        style = if (shown.vector != null) {
                            PaperType.monoValue.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        } else {
                            PaperType.monoValue
                        },
                        color = when {
                            shown.vector == null -> palette.inkFaint
                            isPast -> palette.inkMuted
                            else -> palette.ink
                        }
                    )
                }
            }
            PaperReveal(pin.batteryPercent) { BatteryLevel(it, modifier = Modifier.padding(top = 2.dp)) }
        }
    }
}

/** Where a member is, at the end of their row. Another distance does not make it another [kind]. */
@Immutable
private data class CrewRowPlace(val text: String, val vector: CrewRelativeVector?, val hasArrow: Boolean) {
    val kind: Any get() = if (vector != null) hasArrow else text
}

@Composable
private fun BatteryLevel(percent: Int, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val tint = if (percent > LOW_BATTERY_PERCENT) palette.inkFaint else palette.accentOrange
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Canvas(modifier = Modifier.size(width = 17.dp, height = 9.dp)) {
            val line = 1.dp.toPx()
            val body = Size(14.dp.toPx(), size.height)
            drawRoundRect(
                tint,
                topLeft = Offset(line / 2, line / 2),
                size = Size(body.width - line, body.height - line),
                cornerRadius = CornerRadius(2.dp.toPx()),
                style = Stroke(line)
            )
            drawRoundRect(
                tint,
                topLeft = Offset(line * 2, line * 2),
                size = Size((body.width - line * 4) * percent.coerceIn(0, 100) / 100f, body.height - line * 4),
                cornerRadius = CornerRadius(line / 2)
            )
            drawLine(
                tint,
                Offset(size.width - line, size.height / 3),
                Offset(size.width - line, size.height * 2 / 3),
                line * 1.3f
            )
        }
        Spacer(modifier = Modifier.width(5.dp))
        Text(
            text = stringResource(R.string.crew_battery, percent),
            style = PaperType.monoValue.copy(fontSize = 11.sp, lineHeight = 15.sp),
            color = tint
        )
    }
}

private const val LOW_BATTERY_PERCENT = 20
