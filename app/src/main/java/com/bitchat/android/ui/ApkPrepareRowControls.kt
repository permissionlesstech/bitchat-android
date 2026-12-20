package com.bitchat.android.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Text
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperProgressBar
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * The progress readout for the prepare-for-sharing row.
 *
 * This sits under the row's subtitle so the trailing slot is free to hold a single control. Which
 * of the three renderings applies is decided entirely by [status]; the caller does not choose.
 *
 * Determinate transfer/resume progress uses the thin Soft Paper ink bar; non-transfer phases use
 * an indeterminate bar drawn to the same 3dp ink-on-sunken measure.
 */
@Composable
internal fun ApkDownloadProgressBar(
    status: ApkPreparationStatus,
    progressPercent: Int,
    modifier: Modifier = Modifier
) {
    val palette = LocalBitchatPalette.current
    val barModifier = modifier
        .fillMaxWidth()
        .padding(top = 8.dp)

    when {
        // Only the transfer knows a fraction. Elsewhere an indeterminate bar is honest about
        // having no measure, the same distinction the subtitle already draws.
        status is ApkPreparationStatus.Downloading &&
            status.phase.hasMeasurableProgress &&
            progressPercent > 0 ->
            PaperProgressBar(
                fraction = progressPercent.asProgressFraction(),
                modifier = barModifier
            )

        status is ApkPreparationStatus.Downloading ->
            LinearProgressIndicator(
                modifier = barModifier
                    .height(3.dp)
                    .clip(PaperShapes.Pill),
                color = palette.ink,
                trackColor = palette.sunken,
                strokeCap = StrokeCap.Round,
                gapSize = 0.dp
            )

        // A paused download keeps its place but reads as resting, not working.
        status is ApkPreparationStatus.Resumable ->
            PaperProgressBar(
                fraction = status.progressPercent.asProgressFraction(),
                modifier = barModifier,
                color = palette.inkFaint
            )
    }
}

/** Percentages arrive from a worker across a process boundary, so they are not trusted to be 0..100. */
private fun Int.asProgressFraction(): Float = (this / 100f).coerceIn(0f, 1f)

/**
 * The single trailing control on the prepare row.
 *
 * Every status renders exactly one of these at the same width, so the text column beside it keeps
 * its measure and stops re-wrapping each time the status changes. The visible glyph sits in a
 * 40dp sunken circle; the touch target is the full 48dp box.
 *
 * These buttons carry no visible label, which makes [description] load-bearing rather than
 * decorative: it is both the TalkBack announcement and the long-press tooltip for a sighted user
 * who does not recognise the glyph.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ApkPrepareRowIconButton(
    icon: ImageVector,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = LocalBitchatPalette.current.ink
) {
    val palette = LocalBitchatPalette.current
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(description) } },
        state = rememberTooltipState(),
        modifier = modifier
    ) {
        Box(modifier = Modifier.size(48.dp), contentAlignment = Alignment.Center) {
            PaperIconButton(
                icon = icon,
                contentDescription = description,
                onClick = onClick,
                size = 40.dp,
                iconSize = 19.dp,
                elevated = false,
                enabled = enabled,
                tint = tint,
                container = palette.sunken
            )
        }
    }
}
