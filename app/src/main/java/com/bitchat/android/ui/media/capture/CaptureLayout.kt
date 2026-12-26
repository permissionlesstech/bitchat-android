package com.bitchat.android.ui.media.capture

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import kotlin.math.min

/** Precomputed geometry shared by the tray, the camera stage and the tile-to-frame morph. */
internal class CaptureLayout(
    /** The broadcast/photo frame on the camera stage. */
    val frame: Rect,
    /** The frame while a clip is looked at: smaller where its timeline would not fit below otherwise. */
    val clipFrame: Rect,
    /** Between the clip and the check, which stays where the shutter was. */
    val timeline: Rect,
    /** The camera tile inside the tray sheet, in sheet coordinates. */
    val tileInSheet: Rect,
    val sheetHeight: Float,
    val lockDistance: Float,
    val tileCorner: Float,
    val frameCorner: Float
) {
    companion object {
        fun compute(width: Float, height: Float, topInset: Float, bottomInset: Float, density: Density, withFileRow: Boolean): CaptureLayout =
            with(density) {
                val sideMargin = 10.dp.toPx()
                val topBar = 60.dp.toPx()
                val minBand = 180.dp.toPx()
                val available = (height - topInset - bottomInset - topBar - minBand).coerceAtLeast(200.dp.toPx())
                val frameWidth = min(width - 2 * sideMargin, available * 3f / 4f)
                val frameHeight = frameWidth * 4f / 3f
                val frameLeft = (width - frameWidth) / 2f
                val frameTop = topInset + topBar
                val band = height - bottomInset - (frameTop + frameHeight)
                val shutterTop = frameTop + frameHeight +
                    (band - (ShutterRowHeight + ModeRowGap + ModeRowHeight).toPx()) / 2f
                val timelineBottom = shutterTop - TimelineShutterGap.toPx()
                val timelineTop = min(
                    frameTop + frameHeight + TimelineFrameGap.toPx(),
                    timelineBottom - TimelineHeight.toPx()
                )
                val clipHeight = timelineTop - TimelineFrameGap.toPx() - frameTop
                val clipWidth = clipHeight * 3f / 4f
                val clipLeft = (width - clipWidth) / 2f
                val pad = PaperSpacing.Screen.toPx()
                val gap = 8.dp.toPx()
                val header = TRAY_HEADER.toPx()
                val row = TRAY_ROW.toPx()
                val fileRow = if (withFileRow) gap + TRAY_FILE_ROW.toPx() else 0f
                val tileWidth = (width - 2 * pad - gap) * TILE_WEIGHT / (TILE_WEIGHT + 1f)
                CaptureLayout(
                    frame = Rect(frameLeft, frameTop, frameLeft + frameWidth, frameTop + frameHeight),
                    clipFrame = Rect(clipLeft, frameTop, clipLeft + clipWidth, frameTop + clipHeight),
                    timeline = Rect(sideMargin, timelineTop, width - sideMargin, timelineTop + TimelineHeight.toPx()),
                    tileInSheet = Rect(pad, header, pad + tileWidth, header + row),
                    sheetHeight = header + row + fileRow + TRAY_BOTTOM.toPx() + bottomInset,
                    lockDistance = width / 2f - 28.dp.toPx() - 26.dp.toPx(),
                    tileCorner = 16.dp.toPx(),
                    frameCorner = 22.dp.toPx()
                )
            }
    }
}

internal val TRAY_HEADER = 26.dp
internal val TRAY_ROW = 184.dp
internal val TRAY_FILE_ROW = 56.dp
internal val TRAY_BOTTOM = 16.dp
internal const val TILE_WEIGHT = 1.4f

/** What is under the frame, the same before and after a picture is taken so that nothing jumps. */
internal val ShutterRowHeight = 84.dp
internal val ModeRowGap = 16.dp
internal val ModeRowHeight = 48.dp

private val TimelineHeight = 44.dp
private val TimelineFrameGap = 10.dp

/** Clear of the shutter's row, whose ring begins 2dp into it. */
private val TimelineShutterGap = 8.dp
