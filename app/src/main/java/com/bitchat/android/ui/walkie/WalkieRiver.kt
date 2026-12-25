package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.ui.theme.BitchatMotion
import kotlin.math.pow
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
 * Lets the name tags glide: they fade in and out, and move aside for a newer one instead of jumping
 * there. Kept by stretch of a voice, whose ends move as it is spoken and scrolls away.
 */
internal class RiverTags {
    /** A tag as last drawn. */
    class Tag(val voice: Int, var oldestColumn: Long, var newestColumn: Long) {
        var x = 0f
            internal set
        var alpha = 0f
            internal set
        internal var hasPlace = false
        internal var isAside = false
        internal var detour = 0f
        internal var movedAtMs = 0L
        internal var isSeen = true
    }

    private val tags = ArrayList<Tag>()
    private var lastMs = 0L
    private var isFirst = true

    /** The system's animation speed; with 0 everything is at its place at once. */
    var durationScale = 1f

    /** Since the last frame. */
    private var stepMs = 0L

    /** To be called before the tags of a frame at [nowMs]. */
    fun begin(nowMs: Long) {
        stepMs = (nowMs - lastMs).coerceAtLeast(0L)
        lastMs = nowMs
        tags.forEach { it.isSeen = false }
    }

    /**
     * The tag of [run], which belongs at [place], or nowhere for want of room when that is null.
     * [isAside] says that it made way for a newer tag there.
     */
    fun tagOf(run: WalkieRiverBuffer.Run, place: Float?, isAside: Boolean): Tag {
        val known = tags.firstOrNull {
            !it.isSeen && it.voice == run.voice &&
                it.oldestColumn <= run.newestColumn && it.newestColumn >= run.oldestColumn
        }
        val tag = known ?: Tag(run.voice, run.oldestColumn, run.newestColumn).also { tags += it }
        tag.isSeen = true
        tag.oldestColumn = run.oldestColumn
        tag.newestColumn = run.newestColumn
        val isInstant = isFirst || durationScale <= 0f
        if (place != null) {
            if (tag.hasPlace && tag.alpha > 0f && tag.isAside != isAside) {
                tag.detour = tag.x - place
                tag.movedAtMs = lastMs
            } else if (!tag.hasPlace) {
                tag.detour = 0f
            }
            val passed = (lastMs - tag.movedAtMs) / (BitchatMotion.STANDARD_MS * durationScale)
            val left = if (isInstant || passed >= 1f) 0f else 1f - FastOutSlowInEasing.transform(passed)
            tag.x = place + tag.detour * left
            tag.isAside = isAside
        }
        tag.hasPlace = place != null
        tag.alpha = when {
            isInstant -> if (place != null) 1f else 0f
            // Not by the time since the last frame, which is long after a pause.
            known == null -> 0f
            place != null -> tag.alpha + stepMs / (BitchatMotion.STANDARD_MS * durationScale)
            else -> tag.alpha - stepMs / (BitchatMotion.QUICK_MS * durationScale)
        }.coerceIn(0f, 1f)
        return tag
    }

    /** To be called after the tags of a frame: forgets those that scrolled away. */
    fun end() {
        tags.removeAll { !it.isSeen }
        isFirst = false
    }
}

/** Width of one column (bar plus gap) on screen. */
private val ColumnStep = 3.5.dp
private val BarWidth = 2.2.dp
private val LabelBand = 30.dp
private val NowInset = 14.dp

/** Every visible voice is at least this loud, so someone talking softly still shows up. */
private const val PRESENCE_LEVEL = 0.05f

/** Pauses up to this many columns keep one tag over a sentence. */
private const val LABEL_MERGE_GAP = 9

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
    val labelCache = remember(labelStyle) { HashMap<String, TextLayoutResult>() }
    val named = remember { HashSet<String>() }
    val tags = remember(buffer) { RiverTags() }
    LaunchedEffect(tags) { tags.durationScale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f }
    val additive = colors.isDark && !colors.isFlat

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
        val idle = idleAlpha().coerceIn(0f, 1f)
        val dotRadius = 0.8.dp.toPx()
        var dotX = right
        while (dotX > left && idle > 0.01f) {
            drawCircle(colors.silence.copy(alpha = colors.silence.alpha * idle), radius = dotRadius, center = Offset(dotX, mid))
            dotX -= step * 2f
        }

        // Column c's left edge: the newest column slides in from the right as time passes.
        fun xOf(column: Long): Float = right - ((now - column * buffer.columnMs) / columnMs) * step

        tags.begin(now)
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

            // One flag per stretch, newest first. A flag that would collide with a newer one waits,
            // unless it is the only name its speaker has on screen: then it moves aside.
            var occupiedLeft = Float.MAX_VALUE
            named.clear()
            for (run in buffer.runs(oldestVisible, LABEL_MERGE_GAP)) {
                val style = buffer.voiceKey(run.voice)?.let(styleOf) ?: continue
                if (style.alpha <= 0f) continue
                val runRight = (xOf(run.newestColumn) + barWidth).coerceAtMost(right)
                val runLeft = xOf(run.oldestColumn)
                if (runRight < left) continue
                val ink = if (style.ghost) colors.ghost else style.color

                // A ghost is struck through: a dashed line along the take that was thrown away.
                if (style.ghost) {
                    var dashX = runLeft.coerceAtLeast(left)
                    val dash = 3.dp.toPx()
                    while (dashX < runRight) {
                        drawRect(
                            color = ink.copy(alpha = 0.9f * style.alpha),
                            topLeft = Offset(dashX, mid - 0.5.dp.toPx()),
                            size = Size(minOf(dash, runRight - dashX), 1.dp.toPx())
                        )
                        dashX += dash * 2f
                    }
                }

                val layout = labelCache.getOrPut(style.label) { textMeasurer.measure(style.label, labelStyle) }
                val padH = 6.dp.toPx()
                val pillWidth = layout.size.width + padH * 2f
                val pillHeight = layout.size.height + 3.dp.toPx()
                val ownX = runLeft.coerceAtLeast(left).coerceAtMost((runRight - pillWidth).coerceAtLeast(left))
                val freeX = occupiedLeft - 4.dp.toPx() - pillWidth
                val place = minOf(ownX, freeX)
                val fits = place >= ownX || (style.label !in named && place >= left)
                if (fits) {
                    named += style.label
                    occupiedLeft = place
                }
                val tag = tags.tagOf(run, place.takeIf { fits }, isAside = place < ownX)
                if (tag.alpha <= 0f) continue
                val pillX = tag.x
                val fade = style.alpha * tag.alpha
                val pillY = 4.dp.toPx()

                // The stem: from the flag down to the top of the wave where the stretch begins.
                val stemX = (pillX + 1.dp.toPx()).coerceAtLeast(runLeft)
                val stemColumn = buffer.columnAt((now - ((right - stemX) / step) * columnMs).toLong())
                var stemLevel = PRESENCE_LEVEL
                for (place in 0..1) {
                    if (buffer.voiceAt(stemColumn, place) == run.voice) {
                        stemLevel = buffer.levelAt(stemColumn, place).coerceAtLeast(PRESENCE_LEVEL)
                    }
                }
                val stemBottom = mid - (stemLevel.pow(0.8f) * maxHeight * if (style.ghost) 0.3f else 0.5f) - 3.dp.toPx()
                val stemTop = pillY + pillHeight
                val isAtStretch = stemX <= pillX + pillWidth
                if (stemBottom > stemTop + 2.dp.toPx() && !style.ghost && isAtStretch) {
                    drawLine(
                        color = ink.copy(alpha = 0.6f * fade),
                        start = Offset(stemX, stemTop),
                        end = Offset(stemX, stemBottom),
                        strokeWidth = 1.dp.toPx()
                    )
                    drawCircle(ink.copy(alpha = fade), radius = 1.6.dp.toPx(), center = Offset(stemX, stemBottom))
                }

                val pillRadius = CornerRadius(pillHeight / 2f)
                drawRoundRect(
                    color = ink.copy(alpha = (if (additive) 0.22f else 0.16f) * fade),
                    topLeft = Offset(pillX, pillY),
                    size = Size(pillWidth, pillHeight),
                    cornerRadius = pillRadius
                )
                drawRoundRect(
                    color = ink.copy(alpha = 0.6f * fade),
                    topLeft = Offset(pillX, pillY),
                    size = Size(pillWidth, pillHeight),
                    cornerRadius = pillRadius,
                    style = Stroke(width = 1.dp.toPx())
                )
                drawText(
                    textLayoutResult = layout,
                    color = ink.copy(alpha = fade),
                    topLeft = Offset(pillX + padH, pillY + 1.5.dp.toPx())
                )
            }
        }

        tags.end()

        // "Now": a soft vertical light at the right edge, in the colour of whoever is on air.
        val accent = nowColor().let { it.copy(alpha = it.alpha * idle) }
        val nowX = right + 4.dp.toPx()
        val lineHalf = maxHeight / 2f + 6.dp.toPx()
        if (colors.isFlat) {
            drawRect(
                color = accent.copy(alpha = accent.alpha * 0.35f),
                topLeft = Offset(nowX - 0.75.dp.toPx(), mid - lineHalf),
                size = Size(1.5.dp.toPx(), lineHalf * 2f)
            )
            drawCircle(accent, radius = 3.dp.toPx(), center = Offset(nowX, mid))
            return@Canvas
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
