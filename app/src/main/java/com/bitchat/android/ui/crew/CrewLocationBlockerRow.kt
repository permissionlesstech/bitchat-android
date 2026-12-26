package com.bitchat.android.ui.crew

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.easedTextHeight
import com.bitchat.android.ui.theme.LocalPaperPalette

/** A [CrewLocationBlockerRow] under a rule while there is something to resolve. */
@Composable
internal fun CrewRevealedBlocker(blocker: CrewLocationBlocker, onResolve: () -> Unit) {
    PaperReveal(blocker.takeIf { it != CrewLocationBlocker.NONE }) { shown ->
        Column {
            PaperDivider()
            CrewLocationBlockerRow(shown, onResolve)
        }
    }
}

@Composable
internal fun CrewLocationBlockerRow(blocker: CrewLocationBlocker, onResolve: () -> Unit) {
    val palette = LocalPaperPalette.current
    val (message, action) = when (blocker) {
        CrewLocationBlocker.NEEDS_PERMISSION -> R.string.crew_location_needed to R.string.crew_allow
        CrewLocationBlocker.PERMISSION_BLOCKED ->
            R.string.crew_location_permission_blocked to R.string.crew_open_settings
        CrewLocationBlocker.NEEDS_PRECISE -> R.string.crew_location_needs_precise to R.string.crew_allow
        CrewLocationBlocker.PRECISE_BLOCKED ->
            R.string.crew_location_needs_precise to R.string.crew_open_settings
        CrewLocationBlocker.SYSTEM_OFF -> R.string.crew_location_system_off to R.string.crew_open_settings
        CrewLocationBlocker.NONE -> return
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Card, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(message),
            style = MaterialTheme.typography.bodySmall,
            color = palette.accentRed,
            modifier = Modifier
                .weight(1f)
                .easedTextHeight()
                .semantics { liveRegion = LiveRegionMode.Polite }
        )
        PaperButton(
            text = stringResource(action),
            onClick = onResolve,
            style = PaperButtonStyle.Tonal,
            compact = true
        )
    }
}
