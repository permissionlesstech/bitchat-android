package com.bitchat.android.ui.reactions.emoji

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.roundToInt

@Composable
internal fun SkinTonePopup(state: SkinTonePopupState, onPick: (String) -> Unit) {
    val transition = updateTransition(state.choice, label = "tones")
    val choice = transition.targetState ?: transition.currentState ?: return
    val layout = state.layout ?: return
    val isOpen = transition.targetState != null
    val appear = transition.animateFloat(
        transitionSpec = {
            if (targetState == null) tween(BitchatMotion.QUICK_MS)
            else spring(dampingRatio = 0.72f, stiffness = 900f)
        },
        label = "tonesAppear",
    ) { if (it == null) 0f else 1f }
    val palette = LocalPaperPalette.current
    val density = LocalDensity.current
    BackHandler(enabled = isOpen) { state.close() }

    // A tap anywhere else closes it.
    if (isOpen) Box(
        Modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { state.close() } }
    )
    val bounds = layout.bounds
    // A floating paper card, like the reaction bar it extends.
    Box(
        modifier = Modifier
            .offset { IntOffset(bounds.left.roundToInt(), bounds.top.roundToInt()) }
            .size(with(density) { bounds.width.toDp() }, with(density) { bounds.height.toDp() })
            .graphicsLayer {
                val progress = appear.value
                alpha = progress.coerceIn(0f, 1f)
                scaleX = 0.8f + 0.2f * progress
                scaleY = 0.8f + 0.2f * progress
                transformOrigin = TransformOrigin(layout.anchorFraction, if (layout.below) 0f else 1f)
            }
            .paperSurface(palette, PaperShapes.CardSmall, palette.card, PaperElevation.Floating),
    ) {
        Box {
            choice.variants.forEachIndexed { index, variant ->
                val slot = layout.slots[index]
                val isHovered = index == state.hovered
                val isCurrent = variant == state.current
                val lift by animateFloatAsState(
                    if (isHovered) 1.18f else 1f,
                    spring(dampingRatio = 0.6f, stiffness = 900f),
                    label = "toneLift",
                )
                val slotShape = RoundedCornerShape(12.dp)
                Box(
                    Modifier
                        .offset { IntOffset((slot.left - bounds.left).roundToInt(), (slot.top - bounds.top).roundToInt()) }
                        .size(with(density) { slot.width.toDp() })
                        .clip(slotShape)
                        .then(
                            when {
                                isHovered -> Modifier.background(palette.sunken, slotShape)
                                isCurrent -> Modifier.border(1.dp, palette.ink.copy(alpha = 0.35f), slotShape)
                                else -> Modifier
                            }
                        )
                        .clickable(enabled = isOpen) { onPick(variant) },
                    contentAlignment = Alignment.Center,
                ) {
                    EmojiGlyph(
                        variant,
                        Modifier.graphicsLayer {
                            scaleX = lift
                            scaleY = lift
                        },
                        size = 30.dp,
                    )
                }
            }
        }
    }
}
