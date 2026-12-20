package com.bitchat.android.ui.media

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.features.media.remote.RemoteMediaLoad
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.ui.theme.BitchatFontFamily
import java.text.SimpleDateFormat

/**
 * A received photo or voice note that is still on a server. Loads by itself for trusted contacts
 * and on tap for everyone else; afterwards the ordinary image or audio item takes its place.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun RemoteMediaMessageItem(
    message: BitchatMessage,
    currentUserNickname: String,
    myPeerID: String,
    colorScheme: ColorScheme,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
    bubbles: Boolean = false,
) {
    val context = LocalContext.current
    val haptic = LocalHapticFeedback.current
    val service = RemoteMediaService.getInstance(context)
    val loads by service.loads.collectAsState()
    val load = loads[message.id]

    LaunchedEffect(message.id) { service.loadIfTrusted(message) }

    MediaMessageLayout(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = myPeerID,
        colorScheme = colorScheme,
        timeFormatter = timeFormatter,
        showSender = showSender,
        bubbles = bubbles,
        onNicknameClick = onNicknameClick,
        onMessageLongPress = onMessageLongPress,
        modifier = modifier,
    ) {
        val palette = com.bitchat.android.ui.theme.LocalBitchatPalette.current
        val bubble = com.bitchat.android.ui.LocalPaperBubbleStyle.current
        val ink = bubble?.content ?: palette.ink
        val muted = bubble?.muted ?: palette.inkMuted
        val dash = bubble?.faint ?: palette.inkFaint
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier
                .widthIn(min = 220.dp, max = 280.dp)
                .heightIn(min = 56.dp)
                .clip(RoundedCornerShape(14.dp))
                // A dashed outline: the media is not here yet, only its promise.
                .drawBehind {
                    val stroke = 1.dp.toPx()
                    drawRoundRect(
                        color = dash.copy(alpha = 0.7f),
                        topLeft = androidx.compose.ui.geometry.Offset(stroke / 2, stroke / 2),
                        size = androidx.compose.ui.geometry.Size(size.width - stroke, size.height - stroke),
                        cornerRadius = androidx.compose.ui.geometry.CornerRadius(14.dp.toPx()),
                        style = androidx.compose.ui.graphics.drawscope.Stroke(
                            width = stroke,
                            pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                                floatArrayOf(4.dp.toPx(), 3.dp.toPx())
                            ),
                        ),
                    )
                }
                .combinedClickable(
                    role = Role.Button,
                    enabled = load != RemoteMediaLoad.Loading,
                    onClick = { service.load(message) },
                    onLongClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onMessageLongPress?.invoke(message)
                    },
                )
                .padding(horizontal = 12.dp, vertical = 10.dp)
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(
                        when (message.type) {
                            BitchatMessageType.Image -> R.string.remote_media_photo
                            BitchatMessageType.Audio -> R.string.remote_media_voice_note
                            else -> R.string.remote_media_file
                        }
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                    color = ink,
                )
                Text(
                    text = when (load) {
                        null -> stringResource(R.string.remote_media_tap_to_load)
                        RemoteMediaLoad.Loading -> stringResource(R.string.remote_media_loading)
                        is RemoteMediaLoad.Failed -> stringResource(
                            R.string.remote_media_tap_to_retry,
                            stringResource(load.messageRes)
                        )
                    },
                    style = com.bitchat.android.ui.theme.PaperType.monoValue,
                    color = if (load is RemoteMediaLoad.Failed) palette.accentRed else muted,
                )
            }
            // The action: an ink pill (onInk inside the user's own card).
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .clip(CircleShape)
                    .background(ink),
                contentAlignment = Alignment.Center,
            ) {
                if (load == RemoteMediaLoad.Loading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = bubble?.container ?: palette.paper,
                    )
                } else {
                    Icon(
                        imageVector = if (load == null) Icons.Filled.Download else Icons.Filled.Refresh,
                        contentDescription = null,
                        tint = bubble?.container ?: palette.paper,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
        }
    }
}
