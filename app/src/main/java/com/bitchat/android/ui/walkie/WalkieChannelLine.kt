package com.bitchat.android.ui.walkie

import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.LocalPaperPalette

/** The light beside the channel name: a live link, a voice-note-only link, or still looking. */
internal enum class LinkLamp { LIVE, NOTE, SEARCHING }

/**
 * "● detail" under the rail: a link lamp and, for #mesh, how many people are nearby. While the rail
 * is dragged the name of the chip under the centre appears, so you can read where you will land
 * before letting go. A lamp with no words beside it would say nothing, so while no one is around
 * the line stays empty and the screen above does the telling.
 */
@Composable
internal fun ChannelLine(
    name: String,
    color: Color,
    isPrivate: Boolean,
    detail: String,
    lamp: LinkLamp,
    showName: Boolean
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val tertiary = palette.inkFaint
    val dotColor by animatePaperColorAsState(
        targetValue = when (lamp) {
            LinkLamp.LIVE -> palette.accentGreen
            LinkLamp.SEARCHING -> palette.accentOrange
            LinkLamp.NOTE -> tertiary
        },
        animationSpec = tween(180),
        label = "walkieLinkDot"
    )
    val pulse = rememberInfiniteTransition(label = "walkieLinkPulse")
    val dotAlpha by pulse.animateFloat(
        initialValue = 1f,
        targetValue = if (lamp == LinkLamp.NOTE) 1f else 0.35f,
        animationSpec = infiniteRepeatable(tween(1_100, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "walkieLinkDotAlpha"
    )
    val style = MaterialTheme.typography.labelSmall
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp)
            .heightIn(min = 18.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperReveal(visible = showName || detail.isNotEmpty(), style = PaperRevealStyle.Inline) {
            Box(
                Modifier
                    .padding(end = 8.dp)
                    .size(6.dp)
                    .graphicsLayer { alpha = dotAlpha }
                    .clip(CircleShape)
                    .background(dotColor)
            )
        }
        PaperReveal(Triple(name, color, isPrivate).takeIf { showName }, style = PaperRevealStyle.Inline) { shown ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedContent(
                    targetState = shown,
                    transitionSpec = {
                        (fadeIn(tween(160)) + slideInVertically(tween(160)) { it / 2 }) togetherWith
                            (fadeOut(tween(100)) + slideOutVertically(tween(100)) { -it / 2 }) using
                            SizeTransform(clip = false)
                    },
                    label = "walkieChannelName"
                ) { (label, tint, locked) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = label,
                            style = style,
                            fontFamily = walkieDeckColors().nameFont,
                            fontWeight = FontWeight.SemiBold,
                            color = tint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (locked) {
                            Spacer(Modifier.width(4.dp))
                            Canvas(Modifier.size(8.dp, 10.dp)) {
                                drawLock(
                                    tertiary,
                                    left = (size.width - 7.dp.toPx()) / 2f,
                                    centerY = size.height / 2f + 1.dp.toPx()
                                )
                            }
                        }
                    }
                }
                PaperReveal(visible = detail.isNotEmpty(), style = PaperRevealStyle.Inline) {
                    Text(" · ", style = style, fontFamily = BitchatFontFamily, color = tertiary)
                }
            }
        }
        AnimatedContent(
            targetState = detail,
            transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(100)) },
            label = "walkieChannelDetail"
        ) { text ->
            Text(
                text = text,
                style = style,
                fontFamily = BitchatFontFamily,
                color = tertiary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
