package com.bitchat.android.ui.media.capture

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.drag
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.systemGestureExclusion
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.media.OnTrimYellow
import com.bitchat.android.ui.media.TrimYellow
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.media.ViewerControl
import com.bitchat.android.ui.media.formatVideoDuration
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.PaperType
import kotlin.math.max
import kotlin.math.roundToInt

private val GripWidth = 14.dp
private val GripReach = 22.dp

/**
 * A recorded clip as a strip of its pictures. The yellow frame holds what is kept: either end can be
 * dragged, with its time above it. Anywhere else moves the white playhead. [onLimit] is told when
 * something can be dragged no further.
 */
@Composable
internal fun ClipTimeline(
    trim: ClipTrim,
    frames: List<ImageBitmap>,
    enabled: Boolean,
    onLimit: () -> Unit,
    modifier: Modifier = Modifier
) {
    val latestOnLimit by rememberUpdatedState(onLimit)
    // Time runs from left to right on a timeline in every language, as in the players.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier) {
            val width = constraints.maxWidth.toFloat()
            val density = LocalDensity.current
            val gripWidth = with(density) { GripWidth.toPx() }
            val reach = with(density) { GripReach.toPx() }
            val scale = remember(width, gripWidth, trim) { ClipTimelineScale(width, gripWidth, trim.durationMs) }
            Canvas(
                Modifier
                    .fillMaxSize()
                    // The grips rest at the screen's edges, where a swipe would otherwise go back.
                    .systemGestureExclusion()
                    .pointerInput(trim, scale, enabled) {
                        if (!enabled) return@pointerInput
                        awaitEachGesture {
                            val down = awaitFirstDown()
                            down.consume()
                            val grip = scale.gripAt(down.position.x, trim.startMs, trim.endMs, reach)
                            // An end stays under the same spot of the finger; the playhead jumps to it.
                            val slack = when (grip) {
                                ClipGrip.START -> down.position.x - scale.x(trim.startMs)
                                ClipGrip.END -> down.position.x - scale.x(trim.endMs)
                                ClipGrip.PLAYHEAD -> 0f
                            }
                            var atLimit = true
                            fun moveTo(x: Float) {
                                val stopped = trim.move(grip, scale.ms(x - slack))
                                if (stopped && !atLimit) latestOnLimit()
                                atLimit = stopped
                            }
                            trim.hold(grip)
                            try {
                                moveTo(down.position.x)
                                drag(down.id) { change ->
                                    change.consume()
                                    moveTo(change.position.x)
                                }
                            } finally {
                                trim.release()
                            }
                        }
                    }
            ) {
                drawFrames(frames, gripWidth)
                drawTrim(scale.x(trim.startMs), scale.x(trim.endMs), gripWidth)
                drawPlayhead(scale.x(trim.positionMs))
            }
            HeldTime(trim, scale)
            GripSemantics(ClipGrip.START, R.string.cd_clip_start, trim, scale, enabled)
            GripSemantics(ClipGrip.PLAYHEAD, R.string.cd_clip_position, trim, scale, enabled)
            GripSemantics(ClipGrip.END, R.string.cd_clip_end, trim, scale, enabled)
        }
    }
}

private fun DrawScope.drawFrames(frames: List<ImageBitmap>, gripWidth: Float) {
    val edge = 3.dp.toPx()
    val area = Rect(gripWidth, edge, size.width - gripWidth, size.height - edge)
    val shape = Path().apply { addRoundRect(RoundRect(area, CornerRadius(3.dp.toPx()))) }
    drawPath(shape, ViewerControl)
    val cell = Size(area.width / CLIP_FRAME_COUNT, area.height)
    clipPath(shape) {
        frames.forEachIndexed { index, frame ->
            // Fills its cell, cut to its middle.
            val zoom = max(cell.width / frame.width, cell.height / frame.height)
            val seen = IntSize(
                (cell.width / zoom).roundToInt().coerceIn(1, frame.width),
                (cell.height / zoom).roundToInt().coerceIn(1, frame.height)
            )
            val left = (area.left + index * cell.width).roundToInt()
            val right = (area.left + (index + 1) * cell.width).roundToInt()
            drawImage(
                image = frame,
                srcOffset = IntOffset((frame.width - seen.width) / 2, (frame.height - seen.height) / 2),
                srcSize = seen,
                dstOffset = IntOffset(left, area.top.roundToInt()),
                dstSize = IntSize(right - left, area.height.roundToInt()),
                filterQuality = FilterQuality.Medium
            )
        }
    }
}

private fun DrawScope.drawTrim(start: Float, end: Float, gripWidth: Float) {
    val edge = 3.dp.toPx()
    val shade = Color.Black.copy(alpha = 0.62f)
    drawRect(shade, Offset(gripWidth, edge), Size((start - gripWidth).coerceAtLeast(0f), size.height - 2 * edge))
    drawRect(shade, Offset(end, edge), Size((size.width - gripWidth - end).coerceAtLeast(0f), size.height - 2 * edge))
    val frame = Path().apply {
        fillType = PathFillType.EvenOdd
        addRoundRect(RoundRect(Rect(start - gripWidth, 0f, end + gripWidth, size.height), CornerRadius(9.dp.toPx())))
        addRect(Rect(start, edge, end, size.height - edge))
    }
    drawPath(frame, TrimYellow)
    val notch = Size(2.5.dp.toPx(), 14.dp.toPx())
    for (x in floatArrayOf(start - gripWidth / 2, end + gripWidth / 2)) {
        drawRoundRect(
            color = OnTrimYellow,
            topLeft = Offset(x - notch.width / 2, (size.height - notch.height) / 2),
            size = notch,
            cornerRadius = CornerRadius(notch.width / 2)
        )
    }
}

/** Stands out over the frame above and below, with a dark rim against bright pictures. */
private fun DrawScope.drawPlayhead(x: Float) {
    val overhang = 4.dp.toPx()
    for ((width, color) in listOf(5.dp.toPx() to Color.Black.copy(alpha = 0.35f), 3.dp.toPx() to ViewerContent)) {
        drawRoundRect(
            color = color,
            topLeft = Offset(x - width / 2, -overhang),
            size = Size(width, size.height + 2 * overhang),
            cornerRadius = CornerRadius(width / 2)
        )
    }
}

/** The exact time of the end being dragged, above it. */
@Composable
private fun HeldTime(trim: ClipTrim, scale: ClipTimelineScale) {
    val held = trim.held
    var last by remember { mutableStateOf(ClipGrip.START) }
    if (held != null && held != ClipGrip.PLAYHEAD) last = held
    val alpha by animateFloatAsState(
        targetValue = if (held != null && held != ClipGrip.PLAYHEAD) 1f else 0f,
        animationSpec = tween(BitchatMotion.QUICK_MS),
        label = "heldTime"
    )
    val text by remember(trim) {
        derivedStateOf { formatClipTime(if (last == ClipGrip.END) trim.endMs else trim.startMs) }
    }
    if (alpha == 0f) return
    Text(
        text = text,
        style = PaperType.monoValue,
        color = OnTrimYellow,
        modifier = Modifier
            .layout { measurable, constraints ->
                val placeable = measurable.measure(constraints.copy(minWidth = 0, minHeight = 0))
                val x = scale.x(if (last == ClipGrip.END) trim.endMs else trim.startMs)
                val left = (x - placeable.width / 2f)
                    .coerceIn(0f, (constraints.maxWidth - placeable.width).coerceAtLeast(0).toFloat())
                layout(placeable.width, placeable.height) {
                    placeable.place(left.roundToInt(), -placeable.height - 14.dp.roundToPx())
                }
            }
            .graphicsLayer { this.alpha = alpha }
            .background(TrimYellow, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp, vertical = 4.dp)
    )
}

/** Lets a screen reader find and move what is otherwise only drawn. */
@Composable
private fun GripSemantics(
    grip: ClipGrip,
    label: Int,
    trim: ClipTrim,
    scale: ClipTimelineScale,
    enabled: Boolean
) {
    val description = stringResource(label)
    fun value() = when (grip) {
        ClipGrip.START -> trim.startMs
        ClipGrip.END -> trim.endMs
        ClipGrip.PLAYHEAD -> trim.positionMs
    }
    Box(
        Modifier
            .offset {
                val width = GripWidth.toPx()
                val left = when (grip) {
                    ClipGrip.START -> scale.x(value()) - width
                    ClipGrip.END -> scale.x(value())
                    ClipGrip.PLAYHEAD -> scale.x(value()) - width / 2
                }
                IntOffset(left.roundToInt(), 0)
            }
            .width(GripWidth)
            .fillMaxHeight()
            .semantics {
                contentDescription = description
                stateDescription = formatClipTime(value())
                progressBarRangeInfo = ProgressBarRangeInfo(value().toFloat(), 0f..trim.durationMs.toFloat())
                if (enabled) {
                    setProgress { target ->
                        trim.hold(grip)
                        trim.move(grip, target.toLong())
                        trim.release()
                        true
                    }
                } else {
                    disabled()
                }
            }
    )
}

/** With tenths, as a cut is placed more finely than by the second. */
internal fun formatClipTime(ms: Long): String =
    "%s.%d".format(formatVideoDuration(ms), ms % 1_000L / 100L)
