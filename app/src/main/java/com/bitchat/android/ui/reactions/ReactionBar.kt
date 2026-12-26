package com.bitchat.android.ui.reactions

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.ui.theme.LocalPaperPalette

private val BarHeight = 52.dp
internal val ReactionBarPadding = 6.dp
/** Far enough that the chosen emoji clears the fingertip covering its slot. */
private val HoverLift = 38.dp
private val MaxLean = 8.dp

@Composable
internal fun ReactionBar(
    state: ReactionPickerState,
    slotWidth: Dp,
    mine: Set<String>,
    enabled: Boolean,
    onChoose: (Int) -> Unit,
) {
    val palette = LocalPaperPalette.current
    // A white paper pill floating over the conversation (a lifted charcoal one at night). It only
    // reserves the bar's size: the emoji are drawn outside it, which would otherwise clip the one
    // that rises out of it.
    Box(
        Modifier
            .height(BarHeight)
            .width(slotWidth * (MessageReactionCodec.QUICK_REACTIONS.size + 1) + ReactionBarPadding * 2)
            .paperSurface(palette, PaperShapes.Pill, palette.card, PaperElevation.Floating)
    )
    Row(
        modifier = Modifier
            .height(BarHeight)
            .padding(horizontal = ReactionBarPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MessageReactionCodec.QUICK_REACTIONS.forEachIndexed { index, emoji ->
            val description = stringResource(R.string.cd_react_with, emoji)
            ReactionSlot(state, index, slotWidth, emoji in mine, description, enabled, onChoose) {
                Text(
                    text = emoji,
                    // Sized in dp: the slots do not grow with the font scale, so neither may these.
                    fontSize = with(LocalDensity.current) { 25.dp.toSp() },
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        ReactionSlot(
            state = state,
            index = MessageReactionCodec.QUICK_REACTIONS.size,
            width = slotWidth,
            isMine = false,
            description = stringResource(R.string.cd_more_emoji),
            enabled = enabled,
            onChoose = onChoose,
        ) {
            Icon(
                imageVector = PaperIcons.Plus,
                contentDescription = null,
                tint = palette.inkMuted,
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun ReactionSlot(
    state: ReactionPickerState,
    index: Int,
    width: Dp,
    isMine: Boolean,
    description: String,
    enabled: Boolean,
    onChoose: (Int) -> Unit,
    content: @Composable () -> Unit,
) {
    val isHovered = state.hovered == index
    val snap = spring<Float>(dampingRatio = 0.55f, stiffness = Spring.StiffnessMedium)
    val scale by animateFloatAsState(
        targetValue = when {
            isHovered -> 1.6f
            state.hovered >= 0 -> 0.86f
            else -> 1f
        },
        animationSpec = snap,
        label = "reactionScale",
    )
    val lift by animateDpAsState(
        targetValue = if (isHovered) HoverLift else 0.dp,
        animationSpec = spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessMedium),
        label = "reactionLift",
    )
    val pull by animateFloatAsState(if (isHovered) 1f else 0f, snap, label = "reactionPull")
    val palette = LocalPaperPalette.current
    val highlight = palette.sunken

    Box(
        contentAlignment = Alignment.Center,
        modifier = Modifier
            .zIndex(if (isHovered) 1f else 0f)
            .size(width = width, height = BarHeight)
            .drawBehind {
                // Stays in the bar to mark the slot while its emoji rises above the finger.
                if (pull > 0f) {
                    drawCircle(highlight.copy(alpha = pull.coerceIn(0f, 1f)), radius = 18.dp.toPx() * pull)
                }
            }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = { onChoose(index) },
            )
            .semantics {
                contentDescription = description
                selected = isMine
            },
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                    translationY = -lift.toPx()
                    // Lean toward the finger, as if held by it, until a neighbour takes over.
                    val center = state.slots?.centersX?.getOrNull(index)
                    if (pull > 0f && center != null) {
                        val lean = MaxLean.toPx()
                        translationX = ((state.finger.x - center) * 0.35f).coerceIn(-lean, lean) * pull
                    }
                }
                .then(
                    // Your own reaction sits in a sunken well with a hairline of ink, like a pressed key.
                    if (isMine) {
                        Modifier
                            .background(palette.sunken, CircleShape)
                            .border(1.dp, palette.ink.copy(alpha = 0.22f), CircleShape)
                    } else {
                        Modifier
                    }
                )
                .size(minOf(width, 40.dp)),
        ) {
            content()
        }
    }
}
