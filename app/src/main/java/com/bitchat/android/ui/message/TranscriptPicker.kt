package com.bitchat.android.ui.message

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.offset
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import com.bitchat.android.ui.reactions.ReactionPickerState
import com.bitchat.android.ui.reactions.trackReactionHold
import com.bitchat.android.ui.theme.BitchatMotion
import kotlin.math.roundToInt

/** Reports the list to the reaction picker, and makes room for the picker's menu while it is open. */
@Composable
internal fun Modifier.hostsReactionPicker(
    reactionPicker: ReactionPickerState?,
    contentPadding: PaddingValues,
): Modifier {
    if (reactionPicker == null) return this
    // The list rises while a message near the composer is held, so its menu fits below it.
    val lift by animateFloatAsState(
        targetValue = if (reactionPicker.target != null) reactionPicker.lift else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "reactionPickerLift"
    )
    val density = LocalDensity.current
    return this
        .onGloballyPositioned { list ->
            val origin = list.positionInRoot()
            with(density) {
                reactionPicker.viewport = Rect(
                    left = origin.x,
                    top = origin.y + contentPadding.calculateTopPadding().toPx(),
                    right = origin.x + list.size.width,
                    bottom = origin.y + list.size.height - contentPadding.calculateBottomPadding().toPx()
                )
            }
        }
        .trackReactionHold(reactionPicker)
        // The dimmed area ends where the list does, so lifted messages must not leave it.
        .clipToBounds()
        .offset {
            reactionPicker.appliedLift = lift.roundToInt().toFloat()
            IntOffset(0, -lift.roundToInt())
        }
}

/** Reports where the message is while the reaction picker is open for it. */
@Composable
internal fun Modifier.reportsPickedRow(
    reactionPicker: ReactionPickerState?,
    messageID: String,
    topSpacing: Dp,
): Modifier {
    // Derived, so opening the picker recomposes the one row it belongs to.
    val isPicking by remember(reactionPicker, messageID) {
        derivedStateOf { reactionPicker?.target?.id == messageID }
    }
    if (!isPicking) return this
    val density = LocalDensity.current
    return onGloballyPositioned { row ->
        val top = row.positionInRoot() + Offset(0f, with(density) { topSpacing.toPx() })
        val end = row.positionInRoot() + Offset(row.size.width.toFloat(), row.size.height.toFloat())
        reactionPicker?.rowBounds = Rect(top, end)
    }
}
