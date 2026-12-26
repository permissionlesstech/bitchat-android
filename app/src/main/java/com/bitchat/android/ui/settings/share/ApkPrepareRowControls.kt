package com.bitchat.android.ui.settings.share

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperProgressBar
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.features.apk.UniversalApkManager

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
    val palette = LocalPaperPalette.current
    val bar = when (status) {
        // Only the transfer knows a fraction. Elsewhere an indeterminate bar is honest about
        // having no measure, the same distinction the subtitle already draws.
        is ApkPreparationStatus.Downloading -> ProgressBarState(
            fraction = progressPercent.asProgressFraction()
                .takeIf { status.phase.hasMeasurableProgress && progressPercent > 0 }
        )
        // A paused download keeps its place but reads as resting, not working.
        is ApkPreparationStatus.Resumable ->
            ProgressBarState(status.progressPercent.asProgressFraction(), isResting = true)
        else -> null
    }
    PaperReveal(bar, modifier) { shown ->
        PaperSwap(
            state = shown,
            modifier = Modifier.padding(top = 10.dp),
            contentKey = { it.fraction != null }
        ) { state ->
            if (state.fraction != null) {
                // Progress arrives in steps of whole percents.
                val fraction by animateFloatAsState(
                    targetValue = state.fraction,
                    animationSpec = tween(BitchatMotion.STANDARD_MS),
                    label = "apkProgress"
                )
                PaperProgressBar(
                    fraction = fraction,
                    color = if (state.isResting) palette.inkFaint else null
                )
            } else {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(PaperShapes.Pill),
                    color = palette.ink,
                    trackColor = palette.sunken,
                    strokeCap = StrokeCap.Round,
                    gapSize = 0.dp
                )
            }
        }
    }
}

/** What the bar shows. Without a [fraction] it only says that something is going on. */
private data class ProgressBarState(val fraction: Float?, val isResting: Boolean = false)

/** Percentages arrive from a worker across a process boundary, so they are not trusted to be 0..100. */
private fun Int.asProgressFraction(): Float = (this / 100f).coerceIn(0f, 1f)

/** What the control at the end of the prepare row does. */
private enum class PrepareControl { STOP, GET_UNIVERSAL, DELETE, RETRY }

/** The control for [status] at the end of the prepare row. The slot keeps its width without one. */
@Composable
internal fun PrepareApkControl(status: ApkPreparationStatus, onEvent: (ApkUiEvent) -> Unit) {
    val palette = LocalPaperPalette.current
    val control = when (status) {
        is ApkPreparationStatus.Downloading -> PrepareControl.STOP
        is ApkPreparationStatus.Ready -> when (status.source) {
            UniversalApkManager.ApkSource.INSTALLED -> PrepareControl.GET_UNIVERSAL
            UniversalApkManager.ApkSource.DOWNLOADED -> PrepareControl.DELETE
        }
        is ApkPreparationStatus.Resumable, is ApkPreparationStatus.Error -> PrepareControl.RETRY
        else -> null
    }
    Box(Modifier.size(48.dp)) {
        PaperSwap(control) { shown ->
            // One on its way out must not act on the state that replaced it.
            val isCurrent = shown == control
            when (shown) {
                PrepareControl.STOP -> ApkPrepareRowIconButton(
                    icon = PaperIcons.Close,
                    description = stringResource(R.string.prepare_apk_stop),
                    onClick = { if (isCurrent) onEvent(ApkUiEvent.CancelDownload) }
                )
                PrepareControl.GET_UNIVERSAL -> ApkPrepareRowIconButton(
                    icon = PaperIcons.CloudDownload,
                    description = stringResource(R.string.prepare_apk_get_universal),
                    onClick = { if (isCurrent) onEvent(ApkUiEvent.DownloadUniversalClicked) }
                )
                PrepareControl.DELETE -> ApkPrepareRowIconButton(
                    icon = PaperIcons.Trash,
                    description = stringResource(R.string.prepare_apk_button_delete),
                    onClick = { if (isCurrent) onEvent(ApkUiEvent.DeleteClicked) },
                    tint = palette.accentRed
                )
                PrepareControl.RETRY -> ApkPrepareRowIconButton(
                    icon = PaperIcons.RotateCw,
                    description = stringResource(R.string.prepare_apk_retry),
                    onClick = { if (isCurrent) onEvent(ApkUiEvent.PrepareRowClicked) }
                )
                null -> Unit
            }
        }
    }
}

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
    tint: Color = LocalPaperPalette.current.ink
) {
    val palette = LocalPaperPalette.current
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
                iconSize = 21.dp,
                flat = true,
                enabled = enabled,
                tint = tint
            )
        }
    }
}
