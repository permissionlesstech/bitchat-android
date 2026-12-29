package com.bitchat.android.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.key
import androidx.compose.ui.graphics.Color

/**
 * [animateColorAsState] for colours taken from the current palette.
 *
 * A change of state eases as usual. A change of theme does not: surfaces take their new colour at
 * once, and text still easing over from the old theme would be unreadable on them meanwhile.
 */
@Composable
internal fun animatePaperColorAsState(
    targetValue: Color,
    animationSpec: AnimationSpec<Color>,
    label: String,
): State<Color> = key(LocalPaperPalette.current) {
    animateColorAsState(targetValue, animationSpec, label = label)
}
