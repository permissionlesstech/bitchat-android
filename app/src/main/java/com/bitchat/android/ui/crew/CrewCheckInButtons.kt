package com.bitchat.android.ui.crew

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.groups.crew.CrewCheckInStatus

/** The statuses in one track, and beneath it SOS, which takes a hold. */
@Composable
internal fun CrewCheckInButtons(
    current: CrewCheckInStatus?,
    onCheckIn: (CrewCheckInStatus) -> Unit,
    onSosHeld: () -> Unit
) {
    Column(
        modifier = Modifier.padding(start = PaperSpacing.Card, end = PaperSpacing.Card, bottom = PaperSpacing.Card),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        // Two by two in large type, where four side by side would break words apart.
        val perRow = if (LocalDensity.current.fontScale > 1.3f) 2 else 4
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .crewSegmentTrack(),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            CrewCheckInStatus.entries.filter { it != CrewCheckInStatus.SOS }.chunked(perRow).forEach { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    row.forEach {
                        CheckInButton(status = it, isCurrent = it == current, onClick = { onCheckIn(it) })
                    }
                }
            }
        }
        SosButton(
            onHeld = onSosHeld,
            // Holding is out of reach with a screen reader, so there SOS asks first.
            onAccessibilityClick = { onCheckIn(CrewCheckInStatus.SOS) }
        )
    }
}

@Composable
private fun RowScope.CheckInButton(
    status: CrewCheckInStatus,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val description = stringResource(crewStatusLabel(status))
    val tint = crewSegmentTint(isCurrent)
    Column(
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .crewSegment(isCurrent)
            .clickable(role = Role.Button, onClick = onClick)
            .clearAndSetSemantics {
                contentDescription = description
                role = Role.Button
                selected = isCurrent
                onClick { onClick(); true }
            }
            .defaultMinSize(minHeight = 56.dp)
            .padding(horizontal = 2.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically)
    ) {
        Icon(crewStatusIcon(status), contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
        Text(
            text = stringResource(crewStatusShortLabel(status)),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
            color = tint,
            textAlign = TextAlign.Center
        )
    }
}
