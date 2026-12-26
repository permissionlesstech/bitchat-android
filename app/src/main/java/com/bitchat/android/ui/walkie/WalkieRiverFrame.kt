package com.bitchat.android.ui.walkie

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.dp
import kotlin.math.pow

/** Width of one column (bar plus gap) on screen. */
private val ColumnStep = 3.5.dp
private val BarWidth = 2.2.dp
private val LabelBand = 30.dp
private val NowInset = 14.dp

/** Every visible voice is at least this loud, so someone talking softly still shows up. */
private const val PRESENCE_LEVEL = 0.05f

/** Pauses up to this many columns keep one tag over a sentence. */
private const val LABEL_MERGE_GAP = 9

/** The names on the flags: measured once each, and which of them a frame already shows. */
internal class RiverFlags(private val labelStyle: TextStyle) {
    private val layouts = HashMap<String, TextLayoutResult>()
    val named = HashSet<String>()

    fun layoutOf(label: String, textMeasurer: TextMeasurer): TextLayoutResult =
        layouts.getOrPut(label) { textMeasurer.measure(label, labelStyle) }
}

/** One frame of the river at [now]: where every column sits, and how it is drawn. */
internal class RiverFrame(
    scope: DrawScope,
    private val buffer: WalkieRiverBuffer,
    private val styleOf: (String) -> RiverVoiceStyle?,
    private val now: Long,
    private val colors: WalkieDeckColors
) : DrawScope by scope {
    private val step = ColumnStep.toPx()
    private val barWidth = BarWidth.toPx()
    private val left = 10.dp.toPx()
    private val right = size.width - NowInset.toPx()
    private val top = LabelBand.toPx()
    private val mid = top + (size.height - top) / 2f
    private val maxHeight = (size.height - top) - 14.dp.toPx()
    private val columnMs = buffer.columnMs.toFloat()

    /** Overlapping voices add up in the dark. */
    private val additive = colors.isDark && !colors.isFlat

    /** Column c's left edge: the newest column slides in from the right as time passes. */
    private fun xOf(column: Long): Float = right - ((now - column * buffer.columnMs) / columnMs) * step

    /**
     * Silence reads as the dotted line from chat voice notes. The dots stay still; only
     * voices travel, so a quiet channel does not shimmer.
     */
    fun drawSilence(idle: Float) {
        val dotRadius = 0.8.dp.toPx()
        var dotX = right
        while (dotX > left && idle > 0.01f) {
            drawCircle(colors.silence.copy(alpha = colors.silence.alpha * idle), radius = dotRadius, center = Offset(dotX, mid))
            dotX -= step * 2f
        }
    }

    /** Draws every bar still in view, newest first, and returns the oldest column drawn. */
    fun drawVoices(): Long {
        val minBar = 2.dp.toPx()
        val radius = CornerRadius(barWidth / 2f)
        val span = (right - left).coerceAtLeast(1f)
        val newest = buffer.newestColumn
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
                    val style = buffer.voiceKey(voice)?.let(styleOf) ?: continue
                    if (style.alpha <= 0f) continue
                    val level = buffer.levelAt(column, place).coerceAtLeast(PRESENCE_LEVEL)
                    val height = (level.pow(0.8f) * maxHeight * if (style.ghost) 0.6f else 1f).coerceAtLeast(minBar)
                    val y = mid - height / 2f
                    if (style.ghost) {
                        drawRoundRect(
                            color = colors.ghost.copy(alpha = style.alpha * fade),
                            topLeft = Offset(x, y),
                            size = Size(barWidth, height),
                            cornerRadius = radius
                        )
                        continue
                    }
                    if (additive) {
                        val glow = 1.6.dp.toPx()
                        drawRoundRect(
                            color = style.color.copy(alpha = (0.16f + 0.22f * fresh) * fade * style.alpha),
                            topLeft = Offset(x - glow, y - glow),
                            size = Size(barWidth + glow * 2f, height + glow * 2f),
                            cornerRadius = CornerRadius(barWidth / 2f + glow),
                            blendMode = blend
                        )
                    }
                    drawRoundRect(
                        color = style.color.copy(alpha = fade * style.alpha),
                        topLeft = Offset(x, y),
                        size = Size(barWidth, height),
                        cornerRadius = radius,
                        blendMode = blend
                    )
                }
            }
            column--
        }
        return oldestVisible
    }

    /**
     * One flag per stretch, newest first. A flag that would collide with a newer one waits,
     * unless it is the only name its speaker has on screen: then it moves aside.
     */
    fun drawFlags(flags: RiverFlags, tags: RiverTags, textMeasurer: TextMeasurer, oldestVisible: Long) {
        var occupiedLeft = Float.MAX_VALUE
        flags.named.clear()
        for (run in buffer.runs(oldestVisible, LABEL_MERGE_GAP)) {
            val style = buffer.voiceKey(run.voice)?.let(styleOf) ?: continue
            if (style.alpha <= 0f) continue
            val runRight = (xOf(run.newestColumn) + barWidth).coerceAtMost(right)
            val runLeft = xOf(run.oldestColumn)
            if (runRight < left) continue
            val ink = if (style.ghost) colors.ghost else style.color

            if (style.ghost) drawStrike(ink.copy(alpha = 0.9f * style.alpha), runLeft, runRight)

            val layout = flags.layoutOf(style.label, textMeasurer)
            val padH = 6.dp.toPx()
            val pillWidth = layout.size.width + padH * 2f
            val pillHeight = layout.size.height + 3.dp.toPx()
            val ownX = runLeft.coerceAtLeast(left).coerceAtMost((runRight - pillWidth).coerceAtLeast(left))
            val freeX = occupiedLeft - 4.dp.toPx() - pillWidth
            val place = minOf(ownX, freeX)
            val fits = place >= ownX || (style.label !in flags.named && place >= left)
            if (fits) {
                flags.named += style.label
                occupiedLeft = place
            }
            val tag = tags.tagOf(run, place.takeIf { fits }, isAside = place < ownX)
            if (tag.alpha <= 0f) continue
            val pillX = tag.x
            val fade = style.alpha * tag.alpha
            val pillY = 4.dp.toPx()

            drawStem(run, style.ghost, ink, fade, runLeft, pillX, pillWidth, pillY + pillHeight)
            drawPill(layout, ink, fade, padH, Offset(pillX, pillY), Size(pillWidth, pillHeight))
        }
    }

    /** A ghost is struck through: a dashed line along the take that was thrown away. */
    private fun drawStrike(color: Color, runLeft: Float, runRight: Float) {
        var dashX = runLeft.coerceAtLeast(left)
        val dash = 3.dp.toPx()
        while (dashX < runRight) {
            drawRect(
                color = color,
                topLeft = Offset(dashX, mid - 0.5.dp.toPx()),
                size = Size(minOf(dash, runRight - dashX), 1.dp.toPx())
            )
            dashX += dash * 2f
        }
    }

    /** The stem: from the flag down to the top of the wave where the stretch begins. */
    private fun drawStem(
        run: WalkieRiverBuffer.Run,
        isGhost: Boolean,
        ink: Color,
        fade: Float,
        runLeft: Float,
        pillX: Float,
        pillWidth: Float,
        stemTop: Float
    ) {
        val stemX = (pillX + 1.dp.toPx()).coerceAtLeast(runLeft)
        val stemColumn = buffer.columnAt((now - ((right - stemX) / step) * columnMs).toLong())
        var stemLevel = PRESENCE_LEVEL
        for (place in 0..1) {
            if (buffer.voiceAt(stemColumn, place) == run.voice) {
                stemLevel = buffer.levelAt(stemColumn, place).coerceAtLeast(PRESENCE_LEVEL)
            }
        }
        val stemBottom = mid - (stemLevel.pow(0.8f) * maxHeight * if (isGhost) 0.3f else 0.5f) - 3.dp.toPx()
        val isAtStretch = stemX <= pillX + pillWidth
        if (stemBottom > stemTop + 2.dp.toPx() && !isGhost && isAtStretch) {
            drawLine(
                color = ink.copy(alpha = 0.6f * fade),
                start = Offset(stemX, stemTop),
                end = Offset(stemX, stemBottom),
                strokeWidth = 1.dp.toPx()
            )
            drawCircle(ink.copy(alpha = fade), radius = 1.6.dp.toPx(), center = Offset(stemX, stemBottom))
        }
    }

    private fun drawPill(
        layout: TextLayoutResult,
        ink: Color,
        fade: Float,
        padH: Float,
        topLeft: Offset,
        size: Size
    ) {
        val pillRadius = CornerRadius(size.height / 2f)
        drawRoundRect(
            color = ink.copy(alpha = (if (additive) 0.22f else 0.16f) * fade),
            topLeft = topLeft,
            size = size,
            cornerRadius = pillRadius
        )
        drawRoundRect(
            color = ink.copy(alpha = 0.6f * fade),
            topLeft = topLeft,
            size = size,
            cornerRadius = pillRadius,
            style = Stroke(width = 1.dp.toPx())
        )
        drawText(
            textLayoutResult = layout,
            color = ink.copy(alpha = fade),
            topLeft = Offset(topLeft.x + padH, topLeft.y + 1.5.dp.toPx())
        )
    }

    /** "Now": a soft vertical light at the right edge, in the [color] of whoever is on air. */
    fun drawNow(color: Color, idle: Float) {
        val accent = color.copy(alpha = color.alpha * idle)
        val nowX = right + 4.dp.toPx()
        val lineHalf = maxHeight / 2f + 6.dp.toPx()
        if (colors.isFlat) {
            drawRect(
                color = accent.copy(alpha = accent.alpha * 0.35f),
                topLeft = Offset(nowX - 0.75.dp.toPx(), mid - lineHalf),
                size = Size(1.5.dp.toPx(), lineHalf * 2f)
            )
            drawCircle(accent, radius = 3.dp.toPx(), center = Offset(nowX, mid))
            return
        }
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
