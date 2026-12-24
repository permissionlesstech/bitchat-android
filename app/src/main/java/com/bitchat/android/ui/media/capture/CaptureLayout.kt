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
                val pad = PaperSpacing.Screen.toPx()
                val gap = 8.dp.toPx()
                val header = TRAY_HEADER.toPx()
                val row = TRAY_ROW.toPx()
                val fileRow = if (withFileRow) gap + TRAY_FILE_ROW.toPx() else 0f
                val tileWidth = (width - 2 * pad - gap) * TILE_WEIGHT / (TILE_WEIGHT + 1f)
                CaptureLayout(
                    frame = Rect(frameLeft, frameTop, frameLeft + frameWidth, frameTop + frameHeight),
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
