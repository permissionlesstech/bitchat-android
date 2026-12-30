package com.bitchat.android.ui.walkie

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.currentCoroutineContext

/**
 * How one voice looks on the river: its colour and the name on the flag planted at the start of
 * each stretch. A [ghost] is a take that was thrown away: drawn grey and struck through, fading
 * with [alpha] until it is gone.
 */
@Immutable
internal data class RiverVoiceStyle(
    val color: Color,
    val label: String,
    val ghost: Boolean = false,
    val alpha: Float = 1f
)

/**
 * The shared waveform: one mirrored strip that every voice on the channel draws into, coloured by
 * speaker, scrolling right to left with "now" at the right edge. Overlapping voices add up (in the
 * dark theme) so talking over someone glows brighter, and each stretch carries the speaker's name
 * on a flag whose stem is planted in the wave where they started, riding along with it and
 * sticking to the left edge until the stretch scrolls away.
 *
 * Only reads [frameTimeMs] while drawing, so it redraws every frame without recomposing.
 */
@Composable
internal fun WalkieRiver(
    buffer: WalkieRiverBuffer,
    /** How each voice looks, by voice key (see [WalkieRiverBuffer.voiceKey]); read while drawing. */
    styleOf: (String) -> RiverVoiceStyle?,
    frameTimeMs: () -> Long,
    nowColor: () -> Color,
    colors: WalkieDeckColors,
    modifier: Modifier = Modifier,
    /** How much of the silence line and the "now" light to show (the radar hides them). */
    idleAlpha: () -> Float = { 1f }
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember(colors.nameFont) {
        TextStyle(fontFamily = colors.nameFont, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
    }
    val flags = remember(labelStyle) { RiverFlags(labelStyle) }
    val tags = remember(buffer) { RiverTags() }
    LaunchedEffect(tags) { tags.durationScale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f }

    // Offscreen, so overlapping voices add up against each other rather than against the screen.
    Canvas(modifier = modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
        val now = frameTimeMs()
        val frame = RiverFrame(this, buffer, styleOf, now, colors)
        val idle = idleAlpha().coerceIn(0f, 1f)
        frame.drawSilence(idle)
        tags.begin(now)
        if (buffer.newestColumn >= 0) {
            val oldestVisible = frame.drawVoices()
            frame.drawFlags(flags, tags, textMeasurer, oldestVisible)
        }
        tags.end()
        frame.drawNow(nowColor(), idle)
    }
}
