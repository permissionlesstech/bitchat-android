package com.bitchat.android.core.ui.icon

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.toPath
import androidx.compose.ui.unit.dp

/**
 * The bitchat mark: the bubble of the chat glyph (`ic_spec_chat_bubbles`), filled, with the BIT of
 * the launcher icon cut out of it. The letters are holes, so one tint is enough on any surface.
 */
val BitChatIcon: ImageVector
    get() {
        _BitChatIcon?.let { return it }

        return ImageVector.Builder(
            name = "BitChatIcon",
            defaultWidth = 28.dp,
            defaultHeight = 26.dp,
            viewportWidth = BitChatMarkSize.width,
            viewportHeight = BitChatMarkSize.height,
        ).addPath(
            pathData = markNodes(),
            pathFillType = PathFillType.EvenOdd,
            fill = SolidColor(Color.Black),
        ).build().also { _BitChatIcon = it }
    }

/** The size of [bitChatMarkPath], which is also the grid of [BitChatIcon]. */
internal val BitChatMarkSize = Size(14f, 13f)

/** The mark to draw in a canvas that scales and turns: an icon would be drawn small first and blur. */
internal fun bitChatMarkPath(): Path = markNodes().toPath().apply { fillType = PathFillType.EvenOdd }

private fun markNodes() = addPathNodes(BITCHAT_MARK_PATH_DATA)

private const val BUBBLE = "M14 8a2 2 0 0 1-2 2H4.828a2 2 0 0 0-1.414.586l-2.202 2.202" +
    "A.71.71 0 0 1 0 12.286V2a2 2 0 0 1 2-2h10a2 2 0 0 1 2 2z"
private const val LETTER_B = "M3.949 4.814q.386 .09 .604 .35 .219 .26 .219 .618 0 .525 -.383 .837 -.38 .312 -.916 .312" +
    "h-1.096V3.072h1.069q.558 0 .872 .246 .314 .243 .314 .689 0 .273 -.183 .487 -.18 .213 -.5 .309z" +
    "M2.825 4.606h.525q.823 0 .823 -.588 0 -.268 -.202 -.41 -.202 -.145 -.593 -.145h-.552z" +
    "M2.825 6.539h.509q.446 0 .705 -.202 .262 -.202 .262 -.555 0 -.375 -.257 -.58 -.257 -.205 -.744 -.205h-.476z"
private const val LETTER_I = "M7.703 6.93h-1.753v-.391h.664V3.463h-.664v-.391h1.753v.391h-.64v3.076h.64z"
private const val LETTER_T = "M11.624 3.436H10.435V6.931H9.989V3.436h-1.195v-.364h2.83z"

/** The mark as SVG path data on the grid of [BitChatMarkSize]. Fill it even-odd, or the letters are lost. */
internal const val BITCHAT_MARK_PATH_DATA = BUBBLE + LETTER_B + LETTER_I + LETTER_T

private var _BitChatIcon: ImageVector? = null
