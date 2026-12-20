package com.bitchat.android.ui.media

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.isFromSelf
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.remoteMedia
import androidx.compose.material3.ColorScheme
import java.text.SimpleDateFormat

@Composable
fun ImageMessageItem(
    message: BitchatMessage,
    messages: List<BitchatMessage>,
    currentUserNickname: String,
    meshService: MeshService,
    colorScheme: ColorScheme,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onMessageLongPress: ((BitchatMessage) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
    bubbles: Boolean = false
) {
    val path = message.content.trim()
    val isSelf = message.isFromSelf(currentUserNickname, meshService.myPeerID)
    val run = com.bitchat.android.ui.LocalBubbleRun.current
    val imageShape = if (bubbles) {
        com.bitchat.android.ui.mediaShape(isSelf, run)
    } else {
        androidx.compose.foundation.shape.RoundedCornerShape(ChatVisualTokens.MediaCornerRadius)
    }
    val bmp = remember(path) { try { android.graphics.BitmapFactory.decodeFile(path) } catch (_: Exception) { null } }

    // Collect all image paths from messages for swipe navigation, except images not loaded yet
    val imagePaths = remember(messages) {
        messages.filter { it.type == BitchatMessageType.Image && it.remoteMedia == null }
            .map { it.content.trim() }
    }
    val haptic = LocalHapticFeedback.current

    MediaMessageLayout(
        message = message,
        currentUserNickname = currentUserNickname,
        myPeerID = meshService.myPeerID,
        colorScheme = colorScheme,
        timeFormatter = timeFormatter,
        showSender = showSender,
        bubbles = bubbles,
        onNicknameClick = onNicknameClick,
        onMessageLongPress = onMessageLongPress,
        modifier = modifier,
        frameless = true,
    ) {
        ImageMessageCard(
            message = message,
            currentUserNickname = currentUserNickname,
            path = path,
            bmp = bmp,
            imagePaths = imagePaths,
            imageShape = imageShape,
            bubbles = bubbles,
            onImageClick = onImageClick,
            onCancelTransfer = onCancelTransfer,
            onLongPress = {
                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                onMessageLongPress?.invoke(message)
            },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageMessageCard(
    message: BitchatMessage,
    currentUserNickname: String,
    path: String,
    bmp: android.graphics.Bitmap?,
    imagePaths: List<String>,
    imageShape: androidx.compose.foundation.shape.RoundedCornerShape,
    bubbles: Boolean,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    if (bmp == null) {
        Box(
            modifier = Modifier
                .clip(imageShape)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh)
                .padding(horizontal = 14.dp, vertical = 12.dp)
                .padding(end = if (bubbles) 48.dp else 0.dp),
        ) {
            Text(
                text = stringResource(com.bitchat.android.R.string.image_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    val img = bmp.asImageBitmap()
    val natural = (bmp.width.toFloat() / bmp.height.toFloat()).takeIf { it.isFinite() && it > 0 } ?: 1f
    // Bubbles keep very tall or very wide photos to a sane frame and crop the rest; the full
    // picture is one tap away in the viewer.
    val aspect = if (bubbles) natural.coerceIn(0.66f, 1.8f) else natural
    val progressFraction: Float? = when (val st = message.deliveryStatus) {
        is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered -> if (st.total > 0) st.reached.toFloat() / st.total.toFloat() else 0f
        else -> null
    }
    Box {
        val imageModifier = Modifier
            .then(if (bubbles) Modifier.width(ChatVisualTokens.MediaWidth) else Modifier.widthIn(max = 300.dp))
            .aspectRatio(aspect)
            .clip(imageShape)
            .combinedClickable(
                onClick = {
                    val currentIndex = imagePaths.indexOf(path)
                    onImageClick?.invoke(path, imagePaths, currentIndex)
                },
                onLongClick = { onLongPress?.invoke() },
            )
        if (progressFraction != null && progressFraction < 1f && message.sender == currentUserNickname) {
            // Cyberpunk block-reveal while sending
            BlockRevealImage(
                bitmap = img,
                progress = progressFraction,
                blocksX = 24,
                blocksY = 16,
                modifier = imageModifier
            )
        } else {
            // Fully revealed image
            Image(
                bitmap = img,
                contentDescription = stringResource(com.bitchat.android.R.string.cd_image),
                modifier = imageModifier,
                contentScale = if (bubbles) ContentScale.Crop else ContentScale.Fit
            )
        }
        // Cancel button overlay during sending
        val showCancel = message.sender == currentUserNickname && (message.deliveryStatus is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered)
        if (showCancel) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(6.dp)
                    .size(28.dp)
                    .background(com.bitchat.android.ui.theme.LocalBitchatPalette.current.mediaScrim, CircleShape)
                    .clickable { onCancelTransfer?.invoke(message) },
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = Icons.Filled.Close, contentDescription = stringResource(com.bitchat.android.R.string.cd_cancel), tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
    }
}
