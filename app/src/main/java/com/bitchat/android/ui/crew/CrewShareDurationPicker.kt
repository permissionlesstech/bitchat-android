package com.bitchat.android.ui.crew

import android.text.format.DateUtils
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.groups.crew.CrewShareDuration
import com.bitchat.android.ui.theme.LocalPaperPalette

/**
 * The durations in one track. Each segment is as wide as its label needs plus an equal share of
 * what is left, because "Until I stop" needs far more than "1 h". Where they do not fit side by
 * side, as in very large type, the last one takes a line of its own.
 */
@Composable
internal fun CrewShareDurationPicker(
    selected: CrewShareDuration,
    onSelect: (CrewShareDuration) -> Unit,
    trackColor: Color = LocalPaperPalette.current.segmentedTrack
) {
    Layout(
        modifier = Modifier
            .fillMaxWidth()
            .crewSegmentTrack(trackColor)
            .selectableGroup(),
        content = {
            CrewShareDuration.entries.forEach { duration ->
                DurationSegment(duration, isSelected = duration == selected, onClick = { onSelect(duration) })
            }
        }
    ) { measurables, constraints ->
        val gap = 4.dp.roundToPx()
        val width = constraints.maxWidth
        val natural = measurables.map { it.maxIntrinsicWidth(Constraints.Infinity) }
        val spare = width - gap * (natural.size - 1) - natural.sum()
        val rows = if (spare >= 0) {
            listOf(measurables.zip(natural.map { it + spare / natural.size }))
        } else {
            val short = measurables.dropLast(1)
            val shortWidth = (width - gap * (short.size - 1)) / short.size
            listOf(short.map { it to shortWidth }, listOf(measurables.last() to width))
        }.map { row ->
            val height = row.maxOf { (segment, segmentWidth) -> segment.minIntrinsicHeight(segmentWidth) }
            row.map { (segment, segmentWidth) -> segment.measure(Constraints.fixed(segmentWidth, height)) }
        }
        layout(width, rows.sumOf { it.first().height } + gap * (rows.size - 1)) {
            var y = 0
            rows.forEach { row ->
                var x = 0
                row.forEach {
                    it.placeRelative(x, y)
                    x += it.width + gap
                }
                y += row.first().height + gap
            }
        }
    }
}

@Composable
private fun DurationSegment(duration: CrewShareDuration, isSelected: Boolean, onClick: () -> Unit) {
    val spoken = duration.spokenLabel()
    Box(
        modifier = Modifier
            .crewSegment(isSelected)
            .selectable(selected = isSelected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = spoken }
            .defaultMinSize(minWidth = 44.dp, minHeight = 48.dp)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = stringResource(duration.label()),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            color = crewSegmentTint(isSelected),
            textAlign = TextAlign.Center,
            modifier = Modifier.clearAndSetSemantics { }
        )
    }
}

@StringRes
internal fun CrewShareDuration.label(): Int = when (this) {
    CrewShareDuration.ONE_HOUR -> R.string.crew_share_duration_1_h
    CrewShareDuration.THREE_HOURS -> R.string.crew_share_duration_3_h
    CrewShareDuration.EIGHT_HOURS -> R.string.crew_share_duration_8_h
    CrewShareDuration.UNTIL_STOPPED -> R.string.crew_share_duration_until_stopped
}

/** "3 hours" where the label only has room for "3 h". */
@Composable
private fun CrewShareDuration.spokenLabel(): String {
    val hours = durationMs?.let { (it / DateUtils.HOUR_IN_MILLIS).toInt() }
        ?: return stringResource(label())
    return pluralStringResource(R.plurals.cd_crew_share_duration_hours, hours, hours)
}
