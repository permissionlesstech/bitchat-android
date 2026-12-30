package com.bitchat.android.ui.placefeed

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.ComposerButtonInset
import com.bitchat.android.core.ui.ComposerTextStyle
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.core.ui.composerOutline
import com.bitchat.android.ui.composer.ComposerReach
import com.bitchat.android.ui.composer.ComposerReachButton
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette

/** Same geometry as the chat composer pill. */
private val ComposerFieldMinHeight = 52.dp
private val ComposerFieldShape = RoundedCornerShape(ComposerFieldMinHeight / 2)

/** What is left of [maxBytes], once that gets close. */
@Composable
internal fun PostByteCounter(text: String, maxBytes: Int) {
    val palette = LocalPaperPalette.current
    val remaining = maxBytes - text.toByteArray(Charsets.UTF_8).size
    PaperReveal(remaining.takeIf { it < 80 }, style = PaperRevealStyle.Overlay) { left ->
        MonoLabel(
            text = left.toString(),
            color = if (left < 20) palette.accentRed else palette.inkFaint
        )
    }
}

/** The message field for posts: a white capsule with its [reach] at the start and its [actions] at the end. */
@Composable
internal fun PostField(
    text: String,
    onTextChange: (String) -> Unit,
    maxBytes: Int,
    placeholder: String,
    reach: ComposerReach,
    enabled: Boolean = true,
    actions: @Composable RowScope.() -> Unit
) {
    val palette = LocalPaperPalette.current
    var fieldFocused by remember { mutableStateOf(false) }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)
            .heightIn(min = ComposerFieldMinHeight)
            // The surface and its shadow sit outside the size animation, which clips to its
            // bounds and would cut the shadow off.
            .paperCard(
                shape = ComposerFieldShape,
                color = palette.composerSurface,
                elevation = PaperElevation.Floating
            )
            .composerOutline(isFocused = fieldFocused, shape = ComposerFieldShape)
            .animateContentSize(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
        verticalAlignment = Alignment.Bottom
    ) {
        ComposerReachButton(
            reach = reach,
            modifier = Modifier.padding(start = ComposerButtonInset, bottom = ComposerButtonInset)
        )
        BasicTextField(
            value = text,
            onValueChange = { next ->
                // Hard byte cap matching the protocol limit; refuse rather than truncate so a
                // paste never silently loses its tail.
                if (next.toByteArray(Charsets.UTF_8).size <= maxBytes) {
                    onTextChange(next)
                }
            },
            enabled = enabled,
            textStyle = ComposerTextStyle.copy(color = palette.ink),
            cursorBrush = SolidColor(palette.action),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
            maxLines = 6,
            modifier = Modifier
                .weight(1f)
                .onFocusChanged { fieldFocused = it.isFocused }
                .padding(start = 6.dp, end = 4.dp, top = 15.dp, bottom = 15.dp),
            decorationBox = { inner ->
                Box(contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) {
                        Text(
                            text = placeholder,
                            style = ComposerTextStyle,
                            color = palette.inkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            // Clear of the cursor, which sits on the first letter's edge.
                            modifier = Modifier.padding(start = 2.dp)
                        )
                    }
                    inner()
                }
            }
        )
        Row(
            modifier = Modifier.padding(end = 2.dp, bottom = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            actions()
        }
    }
}
