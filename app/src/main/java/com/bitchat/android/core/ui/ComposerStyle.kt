package com.bitchat.android.core.ui

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import com.bitchat.android.ui.theme.animatePaperColorAsState

/**
 * Minimum height of the composer pill.
 *
 * Roomy on purpose. The composer is a primary target that gets hit constantly, and the previous
 * 44.dp felt cramped once the action buttons moved inside it.
 */
internal val ComposerMinHeight = 52.dp

/**
 * Composer corner radius.
 *
 * Half of [ComposerMinHeight], so a single-line composer is a true capsule. Fixed rather than
 * percentage-based so that when the field grows to several lines it stays a generously rounded
 * rectangle instead of degenerating into a stadium.
 */
internal val ComposerShape = RoundedCornerShape(ComposerMinHeight / 2)

/** Tap target for every button inside the pill. */
internal val ComposerButtonSize = 48.dp

/** Between a button's tap target and the pill's edge. */
internal val ComposerButtonInset = 2.dp

/** Diameter of the visible disc inside that tap target. */
internal val ComposerButtonDisc = 36.dp

/** Icon size shared by the composer's glyphs. */
internal val ComposerIconSize = 20.dp

/**
 * The message field's outline, shared by every composer: a hairline at rest (where the palette
 * draws card hairlines), a soft action-coloured ring while focused, and a firmer red one while
 * recording, which is the one state worth shouting about and so overrides focus.
 */
@Composable
internal fun Modifier.composerOutline(
    isFocused: Boolean,
    isRecording: Boolean = false,
    shape: Shape = ComposerShape,
): Modifier {
    val palette = LocalPaperPalette.current
    val color by animatePaperColorAsState(
        targetValue = when {
            isRecording -> palette.accentRed.copy(alpha = 0.55f)
            isFocused -> palette.action.copy(alpha = if (palette.isDark) 0.50f else 0.35f)
            else -> if (palette.useCardHairline) palette.composerBorder else Color.Transparent
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerBorder"
    )
    val width by animateDpAsState(
        targetValue = if (isRecording) 1.5.dp else 1.dp,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerBorderWidth"
    )
    return this.border(width, color, shape)
}

/**
 * The message body, centred in its line: the default puts the extra line height above the
 * letters, so text sat lower than the buttons beside it.
 */
internal val ComposerTextStyle = MessageBodyTextStyle.copy(
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    )
)
