package com.bitchat.android.ui.message

import android.widget.Toast
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.R
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.ui.replies.QuotedReplies
import com.bitchat.android.ui.replies.ReplyPreviewLabels
import com.bitchat.android.ui.replies.ShownQuote
import com.bitchat.android.ui.theme.BitchatMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How long a message shown from a quote stays fully lit before fading, together ~1.8 s as on iOS. */
private const val QuoteHighlightHoldMs = 900L
private const val QuoteHighlightFadeMs = 900
private const val QuoteHighlightAlpha = 0.16f

/** The message a tapped quote led to, lit up briefly. One jump at a time: another replaces it. */
@Stable
internal class QuoteHighlight {
    var messageID by mutableStateOf<String?>(null)
        private set

    private val glow = Animatable(0f)
    private var jump: Job? = null

    /** Changes on every frame of the fade, so it is for drawing only. */
    val alpha: Float get() = QuoteHighlightAlpha * glow.value

    fun showAfter(targetID: String, scope: CoroutineScope, scrollThere: suspend () -> Unit) {
        jump?.cancel()
        jump = scope.launch {
            // One that is still lit goes out on the way.
            val goesOut = launch {
                if (glow.value > 0f) glow.animateTo(0f, tween(BitchatMotion.QUICK_MS))
            }
            scrollThere()
            goesOut.join()
            messageID = targetID
            glow.animateTo(1f, tween(BitchatMotion.QUICK_MS))
            delay(QuoteHighlightHoldMs)
            glow.animateTo(0f, tween(QuoteHighlightFadeMs))
            messageID = null
        }
    }
}

/** Tapping a quote scrolls to the message it quotes and lights it up briefly, as on iOS. */
@Composable
internal fun rememberQuoteJump(
    messages: List<BitchatMessage>,
    listState: LazyListState,
    following: MutableState<Boolean>,
    highlight: QuoteHighlight,
    replyLabels: ReplyPreviewLabels,
): (BitchatMessage, ShownQuote) -> Unit {
    val coroutineScope = rememberCoroutineScope()
    val context = LocalContext.current
    return { reply, shown ->
        val target = QuotedReplies.findQuoted(messages, reply, shown.quote, replyLabels)
        val index = target?.let { found -> messages.indexOfFirst { it.id == found.id } } ?: -1
        if (target == null || index < 0) {
            Toast.makeText(context, R.string.reply_original_not_loaded, Toast.LENGTH_SHORT).show()
        } else {
            highlight.showAfter(target.id, coroutineScope) {
                following.value = false
                // A third of the way up rather than at the bottom edge, where the composer sits.
                val lift = listState.layoutInfo.viewportSize.height / 3
                listState.animateScrollToItem(messages.lastIndex - index, scrollOffset = -lift)
            }
        }
    }
}
