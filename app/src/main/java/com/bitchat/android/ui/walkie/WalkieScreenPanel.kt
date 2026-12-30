package com.bitchat.android.ui.walkie

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.BitchatFontFamily

/** What the empty state is waiting for, and how to end it; the radar says the rest. */
@Composable
internal fun AloneCopy() {
    val colorScheme = MaterialTheme.colorScheme
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = stringResource(R.string.walkie_alone_title),
            fontFamily = walkieDeckColors().nameFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 14.sp,
            color = colorScheme.onSurface,
            textAlign = TextAlign.Center
        )
        Text(
            text = stringResource(R.string.walkie_alone_hint),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 4.dp).widthIn(max = 280.dp)
        )
    }
}

/**
 * The instrument screen: a panel recessed into the sheet, shaded at its top lip, with faint
 * scanlines and a thin lit rim, like the display on a radio.
 */
@Composable
internal fun WalkieScreen(
    colors: WalkieDeckColors,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val shape = RoundedCornerShape(20.dp)
    Box(
        modifier = modifier
            .clip(shape)
            .drawBehind {
                val radius = CornerRadius(20.dp.toPx())
                drawRoundRect(
                    brush = Brush.verticalGradient(listOf(colors.screenTop, colors.screenBottom)),
                    cornerRadius = radius
                )
                if (colors.isFlat) {
                    drawRoundRect(color = colors.screenRim, cornerRadius = radius, style = Stroke(width = 1.dp.toPx()))
                    return@drawBehind
                }
                // A soft pool of light off-centre, as if the panel were lit from behind.
                drawRect(
                    brush = Brush.radialGradient(
                        listOf(colors.screenRim.copy(alpha = colors.screenRim.alpha * 0.6f), Color.Transparent),
                        center = Offset(size.width * 0.7f, size.height * 0.5f),
                        radius = size.maxDimension * 0.7f
                    )
                )
                var y = 0f
                val gap = 3.dp.toPx()
                while (y < size.height) {
                    drawRect(colors.scanline, topLeft = Offset(0f, y), size = Size(size.width, 1f))
                    y += gap
                }
                drawRect(
                    brush = Brush.verticalGradient(
                        0f to colors.screenShadow,
                        1f to Color.Transparent,
                        startY = 0f,
                        endY = 18.dp.toPx()
                    ),
                    size = Size(size.width, 18.dp.toPx())
                )
                drawRoundRect(color = colors.screenRim, cornerRadius = radius, style = Stroke(width = 1.dp.toPx()))
            },
        content = content
    )
}

/** The screen's top line: what is happening now, with a small hint or state on the right. */
@Composable
internal fun ScreenStatus(headline: Pair<String, Color>?, lamp: Color?, end: String) {
    val colorScheme = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 40.dp)
            .padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 2.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        verticalAlignment = Alignment.CenterVertically
    ) {
        AnimatedContent(
            targetState = headline to lamp,
            contentAlignment = Alignment.CenterStart,
            transitionSpec = {
                (fadeIn(tween(180)) + slideInVertically(tween(180, easing = FastOutSlowInEasing)) { it / 3 }) togetherWith
                    (fadeOut(tween(120)) + slideOutVertically(tween(120)) { -it / 3 }) using
                    SizeTransform(clip = false)
            },
            modifier = Modifier.weight(1f),
            label = "walkieHeadline"
        ) { (line, light) ->
            if (line != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (light != null) {
                        BlinkingDot(light)
                        Spacer(Modifier.width(8.dp))
                    }
                    Text(
                        text = line.first,
                        fontFamily = walkieDeckColors().nameFont,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                        color = line.second,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        // A plain crossfade: AnimatedContent's size animation could leave the hint clipped
        // at a narrower width than the text needs.
        Crossfade(targetState = end, animationSpec = tween(180), label = "walkieStatusEnd") { text ->
            Text(
                text = text,
                fontFamily = BitchatFontFamily,
                fontSize = 10.sp,
                color = colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/** A small lamp that blinks, like the tally light on a studio door. */
@Composable
private fun BlinkingDot(color: Color) {
    val blink = rememberInfiniteTransition(label = "walkieBlink")
    val alpha by blink.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(600, easing = LinearEasing), RepeatMode.Reverse),
        label = "walkieBlinkAlpha"
    )
    Box(
        Modifier
            .size(7.dp)
            .graphicsLayer { this.alpha = alpha }
            .clip(CircleShape)
            .background(color)
    )
}
