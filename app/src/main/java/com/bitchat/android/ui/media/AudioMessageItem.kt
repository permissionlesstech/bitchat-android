package com.bitchat.android.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette

/** A voice note in its card. */
@Composable
internal fun AudioMessageContent(
    message: BitchatMessage,
    onCancelSend: (() -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    val context = LocalContext.current
    val liveMessageIDs by LiveVoiceManager.getInstance(context).liveMessageIDs.collectAsState()
    // One width for the whole row, so the live label takes its room from the waveform rather than
    // widening the card.
    Row(
        modifier = Modifier
            .padding(
                horizontal = ChatVisualTokens.BubblePaddingHorizontal - 3.dp,
                vertical = ChatVisualTokens.BubblePaddingVertical,
            )
            .width(232.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AnimatedVisibility(
            visible = message.id in liveMessageIDs,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                expandHorizontally(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                shrinkHorizontally(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
        ) {
            val liveColor = LocalPaperPalette.current.accentRed
            Row(verticalAlignment = Alignment.CenterVertically) {
                PaperDot(color = liveColor, size = 7.dp)
                Spacer(Modifier.width(5.dp))
                MonoLabel(
                    text = stringResource(R.string.voice_live_label),
                    color = liveColor,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
        }
        VoiceNotePlayer(
            path = message.content.trim(),
            sendProgress = message.sendProgress,
            onCancelSend = onCancelSend,
            onLongPress = onLongPress,
            modifier = Modifier.weight(1f)
        )
    }
}
