package com.bitchat.android.ui.walkie

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatFontFamily
import kotlin.math.pow

/** How one voice looks on the river: its colour and the "@name" tag over its stretches. */
@Immutable
internal data class RiverVoiceStyle(val color: Color, val label: String)

/** Width of one column (bar plus gap) on screen. */
private val ColumnStep = 3.5.dp
private val BarWidth = 2.2.dp
private val LabelBand = 26.dp
private val NowInset = 14.dp

/** Every visible voice is at least this loud, so someone talking softly still shows up. */
private const val PRESENCE_LEVEL = 0.05f

/** Pauses up to this many columns keep one tag over a sentence. */
private const val LABEL_MERGE_GAP = 9

/**
 * The shared waveform: one mirrored strip that every voice on the channel draws into, coloured by
 * speaker, scrolling right to left with "now" at the right edge. Overlapping voices add up (in the
 * dark theme) so talking over someone glows brighter, and each stretch carries the speaker's tag,
 * which slides along with it and sticks to the left edge until the stretch scrolls away.
 *
 * Only reads [frameTimeMs] while drawing, so it redraws every frame without recomposing.
 */
@Composable
internal fun WalkieRiver(
    buffer: WalkieRiverBuffer,
    /** Styles by voice key (see [WalkieRiverBuffer.voiceKey]). */
    styles: Map<String, RiverVoiceStyle>,
    frameTimeMs: () -> Long,
    nowColor: () -> Color,
    colors: WalkieDeckColors,
    modifier: Modifier = Modifier
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = remember {
        TextStyle(fontFamily = BitchatFontFamily, fontWeight = FontWeight.SemiBold, fontSize = 10.sp)
    }
    val labelCache = remember { HashMap<String, TextLayoutResult>() }
    val additive = colors.isDark

    // Offscreen, so overlapping voices add up against each other rather than against the screen.
    Canvas(modifier = modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)) {
        val now = frameTimeMs()
        val step = ColumnStep.toPx()
        val barWidth = BarWidth.toPx()
        val left = 10.dp.toPx()
        val right = size.width - NowInset.toPx()
        val top = LabelBand.toPx()
        val mid = top + (size.height - top) / 2f
        val maxHeight = (size.height - top) - 14.dp.toPx()
        val minBar = 2.dp.toPx()
        val radius = CornerRadius(barWidth / 2f)
        val span = (right - left).coerceAtLeast(1f)
        val columnMs = buffer.columnMs.toFloat()

        // Silence reads as the dotted line from chat voice notes. The dots stay still; only
        // voices travel, so a quiet channel does not shimmer.
        val dotRadius = 0.8.dp.toPx()
        var dotX = right
        while (dotX > left) {
            drawCircle(colors.silence, radius = dotRadius, center = Offset(dotX, mid))
            dotX -= step * 2f
        }

        // Column c's left edge: the newest column slides in from the right as time passes.
        fun xOf(column: Long): Float = right - ((now - column * buffer.columnMs) / columnMs) * step

        val newest = buffer.newestColumn
        if (newest >= 0) {
            val blend = if (additive) BlendMode.Plus else BlendMode.SrcOver
            var column = minOf(newest, buffer.columnAt(now))
            var oldestVisible = column
            while (column >= 0 && newest - column < buffer.capacity) {
                val x = xOf(column)
                if (x + barWidth < left) break
                oldestVisible = column
                if (x <= right) {
                    val fade = (0.22f + 0.78f * ((x - left) / span)).coerceIn(0f, 1f)
                    // The newest columns are still being spoken: they glow a little brighter.
                    val fresh = (1f - (right - x) / (step * 6f)).coerceIn(0f, 1f)
                    for (place in 0..1) {
                        val voice = buffer.voiceAt(column, place)
                        if (voice == WalkieRiverBuffer.NONE) continue
                        val style = buffer.voiceKey(voice)?.let(styles::get) ?: continue
                        val level = buffer.levelAt(column, place).coerceAtLeast(PRESENCE_LEVEL)
                        val height = (level.pow(0.8f) * maxHeight).coerceAtLeast(minBar)
                        val y = mid - height / 2f
                        if (additive) {
                            val glow = 1.6.dp.toPx()
                            drawRoundRect(
                                color = style.color.copy(alpha = (0.16f + 0.22f * fresh) * fade),
                                topLeft = Offset(x - glow, y - glow),
                                size = Size(barWidth + glow * 2f, height + glow * 2f),
                                cornerRadius = CornerRadius(barWidth / 2f + glow),
                                blendMode = blend
                            )
                        }
                        drawRoundRect(
                            color = style.color.copy(alpha = fade),
                            topLeft = Offset(x, y),
                            size = Size(barWidth, height),
                            cornerRadius = radius,
                            blendMode = blend
                        )
                    }
                }
                column--
            }

            // One tag per stretch, newest first; a tag that would collide with a newer one waits.
            var occupiedLeft = Float.MAX_VALUE
            for (run in buffer.runs(oldestVisible, LABEL_MERGE_GAP)) {
                val style = buffer.voiceKey(run.voice)?.let(styles::get) ?: continue
                val runRight = (xOf(run.newestColumn) + barWidth).coerceAtMost(right)
                val runLeft = xOf(run.oldestColumn)
                if (runRight < left) continue
                val layout = labelCache.getOrPut(style.label) { textMeasurer.measure(style.label, labelStyle) }
                val padH = 6.dp.toPx()
                val pillWidth = layout.size.width + padH * 2f
                val pillHeight = layout.size.height + 3.dp.toPx()
                val pillX = runLeft.coerceAtLeast(left).coerceAtMost((runRight - pillWidth).coerceAtLeast(left))
                if (pillX + pillWidth > occupiedLeft - 4.dp.toPx()) continue
                occupiedLeft = pillX
                val pillY = 4.dp.toPx()
                drawRoundRect(
                    color = style.color.copy(alpha = if (additive) 0.16f else 0.14f),
                    topLeft = Offset(pillX, pillY),
                    size = Size(pillWidth, pillHeight),
                    cornerRadius = CornerRadius(7.dp.toPx())
                )
                drawText(
                    textLayoutResult = layout,
                    color = style.color,
                    topLeft = Offset(pillX + padH, pillY + 1.5.dp.toPx())
                )
            }
        }

        // "Now": a soft vertical light at the right edge, in the colour of whoever is on air.
        val accent = nowColor()
        val nowX = right + 4.dp.toPx()
        val lineHalf = maxHeight / 2f + 6.dp.toPx()
        drawRect(
            brush = Brush.verticalGradient(
                0f to Color.Transparent,
                0.5f to accent.copy(alpha = 0.85f),
                1f to Color.Transparent,
                startY = mid - lineHalf,
                endY = mid + lineHalf
            ),
            topLeft = Offset(nowX - 0.75.dp.toPx(), mid - lineHalf),
            size = Size(1.5.dp.toPx(), lineHalf * 2f)
        )
        drawCircle(
            brush = Brush.radialGradient(
                listOf(accent.copy(alpha = 0.35f), Color.Transparent),
                center = Offset(nowX, mid),
                radius = 12.dp.toPx()
            ),
            radius = 12.dp.toPx(),
            center = Offset(nowX, mid)
        )
    }
}
