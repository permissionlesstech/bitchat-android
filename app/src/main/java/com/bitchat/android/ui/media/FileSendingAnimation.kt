package com.bitchat.android.ui.media

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette

/**
 * An outgoing file while it is still in flight: a card in your own bubble colour with the file's
 * type tile, its name, and a rounded progress bar with the percentage beside it.
 */
@Composable
fun FileSendingAnimation(
    modifier: Modifier = Modifier,
    fileName: String,
    progress: Float = 0f
) {
    val palette = LocalBitchatPalette.current
    val clamped = progress.coerceIn(0f, 1f)
    val animatedProgress by animateFloatAsState(
        targetValue = clamped,
        animationSpec = tween(240, easing = FastOutSlowInEasing),
        label = "fileSendProgress"
    )

    // Sending is always yours, so the card sits on the trailing side like your bubbles do.
    Box(modifier = modifier, contentAlignment = Alignment.CenterEnd) {
        Row(
            modifier = Modifier
                .widthIn(max = 300.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(palette.bubbleOwn)
                .padding(start = 10.dp, end = 14.dp, top = 10.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(11.dp))
                    .background(palette.onBubbleOwn.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.InsertDriveFile,
                    contentDescription = stringResource(R.string.cd_file),
                    tint = palette.onBubbleOwn,
                    modifier = Modifier.size(22.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = fileName,
                    style = MaterialTheme.typography.titleSmall,
                    color = palette.onBubbleOwn,
                    maxLines = 1,
                    overflow = TextOverflow.MiddleEllipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ProgressTrack(
                        progress = { animatedProgress },
                        modifier = Modifier
                            .weight(1f)
                            .semantics { progressBarRangeInfo = ProgressBarRangeInfo(clamped, 0f..1f) }
                    )
                    Text(
                        text = "${(clamped * 100).toInt()}%",
                        style = ChatVisualTokens.MetaStyle,
                        color = palette.onBubbleOwnMuted,
                        maxLines = 1
                    )
                }
            }
        }
    }
}

/** A thin rounded track that fills with [progress]. */
@Composable
private fun ProgressTrack(progress: () -> Float, modifier: Modifier = Modifier) {
    val palette = LocalBitchatPalette.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(4.dp)
            .clip(CircleShape)
            .background(palette.onBubbleOwn.copy(alpha = 0.18f))
    ) {
        Box(
            Modifier
                .fillMaxWidth(progress().coerceIn(0f, 1f))
                .height(4.dp)
                .clip(CircleShape)
                .background(palette.onBubbleOwn)
        )
    }
}
