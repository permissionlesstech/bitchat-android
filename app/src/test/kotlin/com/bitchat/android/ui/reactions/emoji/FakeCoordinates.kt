package com.bitchat.android.ui.reactions.emoji

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.AlignmentLine
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.unit.IntSize

/** Only a size: enough for the popup to know the area it is placed in. */
internal class FakeCoordinates(size: Size) : LayoutCoordinates {
    override val size = IntSize(size.width.toInt(), size.height.toInt())
    override val providedAlignmentLines: Set<AlignmentLine> = emptySet()
    override val parentLayoutCoordinates: LayoutCoordinates? = null
    override val parentCoordinates: LayoutCoordinates? = null
    override val isAttached = true
    override fun windowToLocal(relativeToWindow: Offset) = relativeToWindow
    override fun localToWindow(relativeToLocal: Offset) = relativeToLocal
    override fun localToRoot(relativeToLocal: Offset) = relativeToLocal
    override fun localPositionOf(sourceCoordinates: LayoutCoordinates, relativeToSource: Offset) = relativeToSource
    override fun localBoundingBoxOf(sourceCoordinates: LayoutCoordinates, clipBounds: Boolean) =
        Rect(Offset.Zero, sourceCoordinates.size.let { Size(it.width.toFloat(), it.height.toFloat()) })
    override fun get(alignmentLine: AlignmentLine) = AlignmentLine.Unspecified
}
