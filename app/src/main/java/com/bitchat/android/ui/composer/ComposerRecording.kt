package com.bitchat.android.ui.composer

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toSize
import com.bitchat.android.R
import com.bitchat.android.core.ui.ComposerButtonDisc
import com.bitchat.android.core.ui.ComposerButtonSize
import com.bitchat.android.core.ui.ComposerIconSize
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.features.voice.normalizeAmplitudeSample
import com.bitchat.android.ui.media.RealtimeScrollingWaveform
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlin.math.roundToInt

/** From here on the time left is shown instead of the time gone. */
private const val CountdownMs = 3_000L

/** Above this text size the cancel button has to speak for itself. */
private const val CancelLabelMaxFontScale = 1.3f

/**
 * What the field shows while recording: the time, the voice and the way to cancel. Near the limit
 * it counts down, and at the limit it says that nothing is sent before the finger lifts.
 */
@Composable
internal fun RecordingStatus(
    elapsedMs: Long,
    amplitude: Int,
    isLive: Boolean,
    isFull: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    PaperSwap(isFull, modifier, Alignment.CenterStart) { showsFull ->
        if (showsFull) {
            Text(
                text = stringResource(R.string.voice_recording_full),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
                    .semantics { liveRegion = LiveRegionMode.Assertive }
            )
        } else {
            RecordingProgress(elapsedMs, amplitude, isLive)
        }
    }
}

@Composable
private fun RecordingProgress(elapsedMs: Long, amplitude: Int, isLive: Boolean) {
    val palette = LocalPaperPalette.current
    val leftMs = MaxRecordingMs - elapsedMs
    val seconds = (elapsedMs / 1000).toInt()
    val isCountdown = leftMs <= CountdownMs
    val time = if (isCountdown) {
        // Rounded up, so it reaches zero only when the recording ends.
        stringResource(R.string.voice_seconds_left, ((leftMs + 999) / 1000).toInt().coerceAtLeast(1))
    } else {
        (if (isLive) stringResource(R.string.voice_live_label).uppercase() + " " else "") +
            "%d:%02d".format(seconds / 60, seconds % 60)
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The digits just change. Only the turn into a countdown fades, and moves what follows.
        PaperSwap(isCountdown to time, contentKey = { it.first }) { (_, shown) ->
            Text(
                text = shown,
                style = PaperType.monoValue,
                color = palette.accentRed,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(10.dp))
        RealtimeScrollingWaveform(
            modifier = Modifier.weight(1f).height(22.dp),
            amplitudeNorm = normalizeAmplitudeSample(amplitude)
        )
        if (LocalDensity.current.fontScale <= CancelLabelMaxFontScale) {
            Spacer(Modifier.width(6.dp))
            // Points at the cancel button, which is where the finger has to go.
            Text(
                text = stringResource(R.string.cancel),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkFaint,
                maxLines = 1
            )
            Icon(
                imageVector = PaperIcons.ChevronRight,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

/**
 * Slide-to-cancel target shown beside the record button while capturing. It always shows the
 * cancel glyph so the destination is unambiguous; as the finger approaches it leans toward
 * it (magnetic pull) and blushes red, and on contact it blooms. Release there cancels;
 * sliding back out returns to send mode. All motion is spring-driven so it stays fluid.
 */
@Composable
internal fun RecordingCancelButton(
    hover: Boolean,
    proximity: Float,
    pull: Offset,
    onBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme

    val pullAnim by animateOffsetAsState(
        targetValue = pull,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "cancelPull"
    )
    val scale by animateFloatAsState(
        targetValue = if (hover) 1.28f else 1f + 0.1f * proximity,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "cancelScale"
    )
    val container = androidx.compose.ui.graphics.lerp(
        palette.sunken,
        palette.accentRed,
        if (hover) 1f else proximity * 0.85f
    )
    val tint = androidx.compose.ui.graphics.lerp(
        palette.inkMuted,
        palette.onAccentRed,
        if (hover) 1f else proximity * 0.6f
    )

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                onBounds(Rect(coords.localToRoot(Offset.Zero), coords.size.toSize()))
            }
            .size(ComposerButtonSize),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(ComposerButtonDisc)
                .scale(scale)
                .offset { IntOffset(pullAnim.x.roundToInt(), pullAnim.y.roundToInt()) }
                .background(container, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_cancel_recording),
                tint = tint,
                modifier = Modifier.size(ComposerIconSize)
            )
        }
    }
}
