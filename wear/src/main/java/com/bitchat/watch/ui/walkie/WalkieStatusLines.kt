package com.bitchat.watch.ui.walkie

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.features.walkie.WalkieOutcome
import com.bitchat.android.features.walkie.WalkieReadiness
import com.bitchat.android.features.walkie.WalkieTalkieRules
import com.bitchat.android.features.walkie.WalkieTarget
import com.bitchat.android.model.PeerIdentity
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.ui.WearSwap
import com.bitchat.watch.ui.easedCountWidth
import com.bitchat.watch.ui.theme.ChatVisualTokens
import kotlin.math.PI
import kotlin.math.sin

/** "Mesh 3" or "alice", with a light that breathes while a live route is up. */
@Composable
internal fun WalkieChannelLine(
    target: WalkieTarget,
    /** How many would hear us, where that is not just one person. */
    count: Int?,
    live: Boolean,
    active: Boolean,
    showCancelHint: Boolean,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    AnimatedContent(
        targetState = showCancelHint,
        transitionSpec = {
            fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith fadeOut(tween(BitchatMotion.QUICK_MS))
        },
        contentAlignment = Alignment.Center,
        label = "walkieChannelLine",
        modifier = modifier,
    ) { hint ->
        if (hint) {
            Text(
                text = "Slide off to cancel",
                style = ChatVisualTokens.HintStyle,
                color = palette.inkFaint,
                maxLines = 1,
                modifier = Modifier.clearAndSetSemantics { },
            )
        } else {
            val dotColor by animateColorAsState(
                targetValue = if (live) palette.accentGreen else palette.inkFaint,
                animationSpec = tween(BitchatMotion.STANDARD_MS),
                label = "walkieLinkDot",
            )
            val dotAlphaState = if (live && active) {
                rememberInfiniteTransition(label = "walkieLinkPulse").animateFloat(
                    initialValue = 1f,
                    targetValue = 0.35f,
                    animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
                    label = "walkieLinkDotAlpha",
                )
            } else {
                null
            }
            val (name, nameColor) = when (target) {
                WalkieTarget.PublicMesh -> "Mesh" to palette.ink
                is WalkieTarget.Direct ->
                    target.displayName to colorForPeer(PeerIdentity.mesh(target.peerID), palette)
                is WalkieTarget.Group -> target.name to palette.ink
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(5.dp)
                        .graphicsLayer { alpha = dotAlphaState?.value ?: 1f }
                        .clip(CircleShape)
                        .background(dotColor)
                )
                Text(
                    text = name,
                    style = ChatVisualTokens.SenderStyle,
                    color = nameColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 5.dp).weight(1f, fill = false),
                )
                if (count != null) {
                    Text(
                        text = "$count",
                        style = ChatVisualTokens.MonoValueStyle,
                        color = palette.inkFaint,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp).easedCountWidth(),
                    )
                }
            }
        }
    }
}

private data class WalkieDetail(val text: String, val isClock: Boolean)

/** Headline and detail under the pad: what the radio is doing, and the clock while on air. */
@Composable
internal fun WalkieStatus(
    mode: WalkieMode,
    isLive: Boolean,
    readiness: WalkieReadiness,
    /** A group is only ever heard live. */
    isGroup: Boolean,
    talkerLabel: String?,
    talkerColor: Color?,
    outcome: WalkieOutcome?,
    elapsedMs: Long,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val headline: Pair<String, Color> = when {
        mode == WalkieMode.CANCEL_ARMED -> "Lift to cancel" to colors.onSurface
        mode == WalkieMode.SENDING -> "Sending…" to colors.onSurface
        mode == WalkieMode.ON_AIR -> (if (isLive) "On air" else "Recording") to accent
        outcome != null -> when (outcome) {
            WalkieOutcome.SENT -> "Sent" to colors.onSurface
            WalkieOutcome.SENT_AT_LIMIT -> "Sent · 1 min limit" to colors.onSurface
            WalkieOutcome.CANCELED -> "Canceled" to colors.onSurfaceVariant
            WalkieOutcome.TOO_SHORT -> "Hold longer" to palette.accentOrange
            WalkieOutcome.FAILED -> "Mic unavailable" to colors.error
        }
        mode == WalkieMode.RECEIVING && talkerLabel != null -> talkerLabel to (talkerColor ?: colors.primary)
        else -> "Hold to talk" to colors.onSurface
    }
    val transmitting = mode == WalkieMode.ON_AIR || mode == WalkieMode.CANCEL_ARMED || mode == WalkieMode.SENDING
    val detail = when {
        transmitting -> WalkieTalkieRules.clockLabel(elapsedMs) + " / " +
            WalkieTalkieRules.clockLabel(WalkieTalkieRules.MAX_TRANSMISSION_MS)
        mode == WalkieMode.RECEIVING -> "Talking · live"
        else -> when (readiness) {
            WalkieReadiness.LIVE -> "Live"
            WalkieReadiness.INTERNET -> "Online"
            WalkieReadiness.VOICE_NOTE -> if (isGroup) "No one in range" else "No live link · note"
            WalkieReadiness.LIVE_OFF -> if (isGroup) "Turn on Live talk" else "Live off · note"
        }
    }

    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            OnAirDot(visible = mode == WalkieMode.ON_AIR && isLive, color = accent)
            AnimatedContent(
                targetState = headline,
                contentAlignment = Alignment.Center,
                transitionSpec = {
                    fadeIn(tween(BitchatMotion.STANDARD_MS)) togetherWith
                        fadeOut(tween(BitchatMotion.QUICK_MS)) using SizeTransform(clip = false)
                },
                label = "walkieHeadline",
            ) { (text, color) ->
                Text(
                    text = text,
                    style = ChatVisualTokens.SenderStyle.copy(fontSize = 15.sp, lineHeight = 19.sp),
                    color = color,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        WearSwap(
            state = WalkieDetail(detail, isClock = transmitting),
            modifier = Modifier.fillMaxWidth().padding(top = 1.dp),
            // The clock ticks in place.
            contentKey = { if (it.isClock) null else it.text },
        ) { shown ->
            Text(
                text = shown.text,
                style = ChatVisualTokens.TimestampStyle,
                color = if (shown.isClock) palette.inkMuted else palette.inkFaint,
                textAlign = TextAlign.Center,
                maxLines = 1,
            )
        }
    }
}

/** The blinking lamp beside "on air". */
@Composable
private fun OnAirDot(visible: Boolean, color: Color) {
    val width by animateFloatAsState(if (visible) 1f else 0f, tween(BitchatMotion.STANDARD_MS), label = "walkieOnAirWidth")
    if (width <= 0f) return
    val blink = rememberInfiniteTransition(label = "walkieOnAirBlink")
    val phase by blink.animateFloat(0f, 1f, infiniteRepeatable(tween(1_200, easing = LinearEasing)), label = "walkieOnAirPhase")
    val alpha = 0.55f + 0.45f * ((sin(phase * 2f * PI.toFloat()) + 1f) / 2f)
    Box(
        Modifier
            .padding(end = 6.dp * width)
            .size(7.dp * width)
            .clip(CircleShape)
            .background(color.copy(alpha = alpha * width))
    )
}
