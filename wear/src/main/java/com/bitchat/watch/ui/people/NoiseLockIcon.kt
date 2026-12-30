package com.bitchat.watch.ui.people

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.wear.compose.material3.Icon
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.watch.ui.WearGlyphs
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.wearTween

enum class NoiseSessionUiState { Idle, Handshaking, Established }

/**
 * Noise session lock icon, same visual language as the phone's NoiseSessionIcon: quiet grey
 * open lock when idle, orange open lock with a soft pulse while the handshake is in flight,
 * quiet closed lock once established. Tint and glyph transitions land together.
 */
@Composable
fun NoiseLockIcon(
    state: NoiseSessionUiState,
    modifier: Modifier = Modifier,
    size: androidx.compose.ui.unit.Dp = 13.dp
) {
    val palette = LocalPaperPalette.current

    val targetTint = when (state) {
        NoiseSessionUiState.Handshaking -> palette.accentOrange
        NoiseSessionUiState.Established -> palette.inkMuted
        NoiseSessionUiState.Idle -> palette.inkFaint
    }
    val tint by animateColorAsState(
        targetValue = targetTint,
        animationSpec = tween(480, easing = FastOutSlowInEasing),
        label = "noiseLockTint"
    )

    val handshaking = state == NoiseSessionUiState.Handshaking
    val pulsing = animateFloatAsState(
        targetValue = if (handshaking) 1f else 0f,
        animationSpec = wearTween(BitchatMotion.STANDARD_MS),
        label = "noiseLockPulsing"
    )
    // The pulse runs on while it eases out, and only then stops.
    val isPulsing by remember(handshaking) { derivedStateOf { handshaking || pulsing.value > 0f } }
    val pulseAlpha = if (isPulsing) {
        val transition = rememberInfiniteTransition(label = "noiseLockPulse")
        transition.animateFloat(
            initialValue = 0.45f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(600, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse
            ),
            label = "noiseLockPulseAlpha"
        )
    } else null

    WearSwap(
        state = state,
        modifier = modifier
            .size(size)
            .graphicsLayer {
                alpha = 1f - pulsing.value * (1f - (pulseAlpha?.value ?: 1f))
            },
        contentKey = { it == NoiseSessionUiState.Established }
    ) { shown ->
        Icon(
            imageVector = if (shown == NoiseSessionUiState.Established) WearGlyphs.Lock
            else WearGlyphs.LockOpen,
            contentDescription = when (shown) {
                NoiseSessionUiState.Handshaking -> "handshake in progress"
                NoiseSessionUiState.Established -> "encrypted"
                NoiseSessionUiState.Idle -> "not encrypted yet"
            },
            tint = tint,
            modifier = Modifier.size(size)
        )
    }
}
