package com.bitchat.android.ui.reactions

import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.foundation.layout.heightIn
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.toggleable
import androidx.compose.runtime.getValue
import androidx.compose.ui.semantics.Role
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.model.MessageReaction

/**
 * The reactions on a message. Tapping one adds this user to it, or takes their own back.
 *
 * [overlapBubble] tucks the chips onto the bottom edge of the bubble above, within its padding.
 */
@Composable
fun ReactionChips(
    reactions: List<MessageReaction>,
    onToggle: (String) -> Unit,
    modifier: Modifier = Modifier,
    overlapBubble: Boolean = false,
    alignEnd: Boolean = false,
) {
    val haptic = LocalHapticFeedback.current
    // Material would pad each chip to 48dp and push the messages apart. Compose still extends the
    // touch area past the visible chip.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(
                6.dp,
                if (alignEnd) Alignment.End else Alignment.Start,
            ),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            modifier = modifier
                .then(
                    if (overlapBubble) {
                        Modifier.tuckUnder().padding(start = 12.dp, end = 12.dp, bottom = 4.dp)
                    } else {
                        Modifier.padding(top = 4.dp)
                    }
                ),
        ) {
            reactions.forEach { reaction ->
                // Keyed, so when an earlier chip goes away its colour animation does not pass to
                // the chip that slides into its place.
                key(reaction.emoji) {
                    ReactionChip(
                        emoji = reaction.emoji,
                        count = reaction.count,
                        isMine = reaction.isMine,
                        onToggle = {
                            haptic.performHapticFeedback(HapticFeedbackType.ContextClick)
                            onToggle(reaction.emoji)
                        },
                        outlined = overlapBubble,
                    )
                }
            }
        }
    }
}

/**
 * One reaction: a white pill lifted off the page, or the user's own bubble colour once it
 * includes them. Chat and Place Feed both draw their reactions with it.
 *
 * [outlined] rings the chip in the page colour, for chips tucked onto a bubble's edge. [onCard]
 * sets the chips of other people into a white card as sunken pills: a white pill lifted off a
 * white card would be no more than a faint shadow.
 */
@Composable
fun ReactionChip(
    emoji: String,
    count: Int,
    isMine: Boolean,
    onToggle: () -> Unit,
    modifier: Modifier = Modifier,
    outlined: Boolean = false,
    onCard: Boolean = false,
) {
    val palette = LocalPaperPalette.current
    val bg by animatePaperColorAsState(
        when {
            isMine -> palette.selfBubble
            onCard -> palette.sunken
            else -> palette.card
        },
        tween(BitchatMotion.QUICK_MS),
        label = "reactionBg",
    )
    val fg = if (isMine) palette.onSelfBubble else palette.inkMuted
    // Material would pad each chip to 48dp and push the rows apart. Compose still extends the
    // touch area past the visible chip.
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
            modifier = modifier
                .paperSurface(
                    palette = palette,
                    shape = PaperShapes.Pill,
                    // The ring is the paper itself with the chip inside it. Drawn as a border over
                    // the chip, its soft edge would let a dark chip through as a thin outer line.
                    color = if (outlined) palette.paper else bg,
                    elevation = if (isMine || onCard) PaperElevation.Flat else PaperElevation.Raised,
                )
                .then(
                    if (outlined) Modifier.padding(ChipRing).background(bg, PaperShapes.Pill) else Modifier
                )
                .toggleable(value = isMine, role = Role.Checkbox, onValueChange = { onToggle() })
                // Grows with the font size, which would otherwise clip the emoji.
                .heightIn(min = if (outlined) 26.dp - ChipRing * 2 else 26.dp)
                .widthIn(min = 36.dp, max = 120.dp)
                .padding(horizontal = 9.dp, vertical = if (outlined) 3.dp - ChipRing else 3.dp),
        ) {
            Text(
                text = emoji,
                fontSize = 13.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            if (count > 1) {
                Text(
                    text = count.toString(),
                    style = PaperType.monoValue,
                    fontWeight = FontWeight.Medium,
                    color = fg,
                    maxLines = 1,
                )
            }
        }
    }
}

private fun Modifier.tuckUnder(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    val overlap = 7.dp.roundToPx()
    layout(placeable.width, (placeable.height - overlap).coerceAtLeast(0)) {
        placeable.place(0, -overlap)
    }
}

/** Paper between a chip and the bubble it sits on. */
private val ChipRing = 1.5.dp
