package com.bitchat.android.ui.composer

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.ComposerTextStyle
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.features.cashu.CashuTokenDecoder
import com.bitchat.android.model.PeerIdentity

/**
 * Where the message is typed, or the recording shown that takes its place. A bare Cashu token
 * shows as a chip.
 */
@Composable
internal fun ComposerField(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    /** Called by the keyboard's send key. */
    onSend: () -> Unit,
    recording: ComposerRecordingState,
    isOverCancel: Boolean,
    showsHoldHint: Boolean,
    /** Who is talking to everyone nearby, where that is the conversation. */
    publicTalker: String?,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    focusRequester: FocusRequester,
    onFocusChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    val cashuToken = remember(value.text) {
        CashuTokenDecoder.bareToken(value.text)
    }
    Box(modifier = modifier) {
        // Always keep the text field mounted to retain focus and avoid IME collapse
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            // Near-white, not terminal green: this is the one place in the app where the
            // user is composing rather than reading, and green-on-black is tiring to
            // type into.
            textStyle = ComposerTextStyle.copy(
                color = if (cashuToken == null) palette.ink else Color.Transparent,
                textDirection = TextDirection.Content,
            ),
            cursorBrush = SolidColor(
                if (recording.isRecording || cashuToken != null) Color.Transparent else palette.action
            ),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { onSend() }),
            singleLine = cashuToken != null,
            // Cap the growth so a pasted wall of text cannot swallow the message list.
            maxLines = 6,
            visualTransformation = remember(
                palette,
                mentionPeerIdentities,
            ) {
                CombinedVisualTransformation(
                    listOf(
                        SlashCommandVisualTransformation(
                            commandColor = palette.link,
                            commandBackground = palette.sunken,
                        ),
                        MentionVisualTransformation(
                            mentionPeerIdentities = mentionPeerIdentities,
                            palette = palette,
                        ),
                    )
                )
            },
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
                .onFocusChanged { focusState ->
                    onFocusChange(focusState.isFocused)
                }
        )

        PaperReveal(cashuToken, style = PaperRevealStyle.Overlay) { token ->
            CashuPaymentChip(
                token = token,
                onClick = { focusRequester.requestFocus() },
                showActions = false,
                onClear = { onValueChange(TextFieldValue("")) },
            )
        }

        ComposerPlaceholder(
            isEmpty = value.text.isEmpty(),
            isRecording = recording.isRecording,
            showsHoldHint = showsHoldHint,
            publicTalker = publicTalker,
        )
        RecordingOverField(recording, isOverCancel)
    }
}

/**
 * Fades in when returning to empty (e.g. after sending), but hides immediately as soon as text is
 * present so it never overlaps typed characters.
 */
@Composable
private fun ComposerPlaceholder(
    isEmpty: Boolean,
    isRecording: Boolean,
    showsHoldHint: Boolean,
    publicTalker: String?,
) {
    val palette = LocalPaperPalette.current
    val placeholderAlpha by animateFloatAsState(
        targetValue = if (isEmpty && !isRecording) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "placeholderAlpha"
    )
    if (isEmpty && placeholderAlpha > 0f) {
        val hint = FieldHint(
            text = when {
                showsHoldHint -> stringResource(R.string.voice_hold_to_record)
                publicTalker != null -> stringResource(R.string.composer_talking_now, publicTalker)
                else -> stringResource(R.string.type_a_message_placeholder)
            },
            isAnswer = showsHoldHint
        )
        PaperSwap(hint, Modifier.fillMaxWidth().alpha(placeholderAlpha)) { shown ->
            Text(
                text = shown.text,
                style = ComposerTextStyle,
                color = if (shown.isAnswer) palette.ink else palette.inkFaint,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .then(
                        if (shown.isAnswer) {
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                        } else Modifier
                    )
                    .fillMaxWidth()
                    // Clear of the cursor, which otherwise covers the first letter.
                    .padding(start = 2.dp)
            )
        }
    }
}

/** What stands in the empty field. */
private data class FieldHint(
    val text: String,
    /** Answers a tap, rather than inviting one. */
    val isAnswer: Boolean
)

/** Recording visualiser, layered over the (empty) field. */
@Composable
private fun BoxScope.RecordingOverField(recording: ComposerRecordingState, isOverCancel: Boolean) {
    val waveformAlpha by animateFloatAsState(
        targetValue = if (recording.isRecording) 1f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "waveformAlpha"
    )
    // Over the cancel button, letting go does the opposite. Held while it fades out, when the finger
    // is nowhere any more.
    val showsFull = remember { booleanArrayOf(false) }
    if (recording.isRecording) showsFull[0] = recording.isFull && !isOverCancel
    if (waveformAlpha > 0f) {
        RecordingStatus(
            elapsedMs = recording.elapsedMs,
            amplitude = recording.amplitude,
            isLive = recording.isLive,
            isFull = showsFull[0],
            modifier = Modifier
                // Level with the buttons, also where large text makes the field taller.
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                // Same content height as the single-line text field, so the pill
                // (and the separator above it) does not change size when the
                // recording visualizer replaces the field.
                .height(22.dp)
                .alpha(waveformAlpha)
        )
    }
}
