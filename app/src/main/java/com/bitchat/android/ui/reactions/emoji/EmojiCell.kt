package com.bitchat.android.ui.reactions.emoji

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.LocalPaperPalette

private val EmojiSize = 28.dp

/** Your own reactions sit in a sunken well with a faint ink rim, like a key held down. */
private val CellShape = RoundedCornerShape(14.dp)

/**
 * One emoji. A tap picks it. Holding opens its variants, if it has any; sliding onto one and
 * letting go picks it, and letting go without sliding leaves them open for a tap.
 */
@Composable
internal fun EmojiCell(
    item: PickerItem.Cell,
    isMine: Boolean,
    tones: SkinTonePopupState,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    val haptic = LocalHapticFeedback.current
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(
        if (pressed) 0.8f else 1f,
        spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessHigh),
        label = "emojiPress",
    )
    val placement = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val hasVariants = item.choice.variants.isNotEmpty()
    val variantsLabel = stringResource(R.string.cd_emoji_variants)
    fun openVariants(): Boolean {
        val cell = placement[0]?.takeIf { it.isAttached } ?: return false
        val host = tones.host?.takeIf { it.isAttached } ?: return false
        tones.open(item.choice, item.shown, host.localBoundingBoxOf(cell))
        return tones.isOpen
    }

    Box(
        modifier
            .aspectRatio(1f)
            .padding(1.dp)
            .onPlaced { placement[0] = it }
            .then(
                if (isMine) Modifier
                    .background(palette.sunken, CellShape)
                    .border(1.dp, palette.ink.copy(alpha = 0.22f), CellShape)
                else Modifier
            )
            .semantics(mergeDescendants = true) {
                role = Role.Button
                onClick { onPick(item.shown); true }
                if (hasVariants) onLongClick(variantsLabel) { openVariants() }
            }
            .pointerInput(item.shown, hasVariants) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    pressed = true
                    var cancelled = false
                    val up = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                        waitForUpOrCancellation().also { if (it == null) cancelled = true }
                    }
                    when {
                        up != null -> {
                            pressed = false
                            up.consume()
                            onPick(item.shown)
                        }
                        // The grid took the touch to scroll.
                        cancelled -> pressed = false
                        !hasVariants || !openVariants() -> {
                            val release = waitForUpOrCancellation()
                            pressed = false
                            if (release != null) {
                                release.consume()
                                onPick(item.shown)
                            }
                        }
                        else -> {
                            pressed = false
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            while (true) {
                                val event = awaitPointerEvent()
                                val change = event.changes.firstOrNull { it.id == down.id } ?: break
                                val cell = placement[0]
                                val host = tones.host
                                if (cell != null && host != null && cell.isAttached && host.isAttached &&
                                    tones.hover(host.localPositionOf(cell, change.position))
                                ) {
                                    haptic.performHapticFeedback(HapticFeedbackType.SegmentTick)
                                }
                                change.consume()
                                if (!change.pressed) break
                            }
                            tones.release()?.let(onPick)
                        }
                    }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        EmojiGlyph(
            item.shown,
            Modifier.graphicsLayer {
                scaleX = scale
                scaleY = scale
            },
        )
    }
}

@Composable
internal fun EmojiGlyph(emoji: String, modifier: Modifier = Modifier, size: Dp = EmojiSize) {
    // Sized in dp, not sp: large system text would otherwise overflow every cell.
    val fontSize = with(LocalDensity.current) { size.toSp() }
    Text(
        emoji,
        style = TextStyle(
            fontSize = fontSize,
            lineHeight = fontSize,
            textAlign = TextAlign.Center,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(LineHeightStyle.Alignment.Center, LineHeightStyle.Trim.Both),
        ),
        maxLines = 1,
        softWrap = false,
        modifier = modifier,
    )
}
