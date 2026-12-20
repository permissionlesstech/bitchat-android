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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.bitchat.android.features.media.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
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
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.LocalPaperBubbleStyle
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.remoteMedia
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.platform.LocalDensity
import java.text.SimpleDateFormat

private val CHAT_IMAGE_CARD_WIDTH = 300.dp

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
    galleryPaths: List<String>? = null,
    modifier: Modifier = Modifier,
    showSender: Boolean = true,
    bubbles: Boolean = false
) {
    val path = message.content.trim()
    // On paper the photo sits on a thin mat inside its card, its corners following the card's.
    val imageShape = androidx.compose.foundation.shape.RoundedCornerShape(if (bubbles) 17.dp else 10.dp)
    val cardWidthPx = with(LocalDensity.current) { CHAT_IMAGE_CARD_WIDTH.roundToPx() }
    val cachedBmp = remember(path, cardWidthPx) {
        ImageUtils.getCachedChatThumbnail(path, cardWidthPx)
    }
    var bmp by remember(path, cardWidthPx) { mutableStateOf(cachedBmp) }
    var decodeSettled by remember(path, cardWidthPx) { mutableStateOf(cachedBmp != null) }
    LaunchedEffect(path, cardWidthPx) {
        if (bmp != null) {
            decodeSettled = true
            return@LaunchedEffect
        }
        decodeSettled = false
        val decoded = withContext(Dispatchers.IO) {
            ImageUtils.decodeChatThumbnail(path, cardWidthPx)
        }
        bmp = decoded
        decodeSettled = true
    }

    val imagePaths = galleryPaths ?: remember(messages) {
        messages.mapNotNull { candidate ->
            if (candidate.type == BitchatMessageType.Image && candidate.remoteMedia == null) {
                candidate.content.trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
        }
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
        bubblePadding = PaddingValues(5.dp),
    ) {
        ImageMessageCard(
            message = message,
            currentUserNickname = currentUserNickname,
            path = path,
            bmp = bmp,
            decodeSettled = decodeSettled,
            imagePaths = imagePaths,
            imageShape = imageShape,
            paper = bubbles,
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
    decodeSettled: Boolean,
    imagePaths: List<String>,
    imageShape: androidx.compose.foundation.shape.RoundedCornerShape,
    paper: Boolean,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    if (bmp == null) {
        if (!decodeSettled) {
            // Hold the row's height while the photo decodes, as a sunken well in the card's shape.
            Box(
                modifier = Modifier
                    .width(220.dp)
                    .height(160.dp)
                    .clip(imageShape)
                    .background(LocalBitchatPalette.current.sunken)
            )
        } else {
            val palette = LocalBitchatPalette.current
            Text(
                text = stringResource(com.bitchat.android.R.string.image_unavailable),
                style = if (paper) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyMedium.copy(fontFamily = BitchatFontFamily),
                color = LocalPaperBubbleStyle.current?.muted ?: palette.inkMuted,
                modifier = if (paper) Modifier.padding(horizontal = 10.dp, vertical = 6.dp) else Modifier,
            )
        }
        return
    }
    val img = bmp.asImageBitmap()
    val aspect = (bmp.width.toFloat() / bmp.height.toFloat()).takeIf { it.isFinite() && it > 0 } ?: 1f
    val progressFraction: Float? = when (val st = message.deliveryStatus) {
        is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered -> if (st.total > 0) st.reached.toFloat() / st.total.toFloat() else 0f
        else -> null
    }
    val sending = progressFraction != null && progressFraction < 1f && message.sender == currentUserNickname
    Column {
    Box {
        val imageModifier = Modifier
            .widthIn(max = if (paper) 264.dp else 300.dp)
            .heightIn(max = 360.dp)
            .aspectRatio(aspect)
            .clip(imageShape)
            .combinedClickable(
                onClick = {
                    val currentIndex = imagePaths.indexOf(path)
                    onImageClick?.invoke(path, imagePaths, currentIndex)
                },
                onLongClick = { onLongPress?.invoke() },
            )
        if (sending) {
            // Tiles develop into the photo as fragments reach the mesh.
            BlockRevealImage(
                bitmap = img,
                progress = progressFraction ?: 0f,
                blocksX = if (paper) 12 else 24,
                blocksY = if (paper) 8 else 16,
                modifier = imageModifier
            )
        } else {
            Image(
                bitmap = img,
                contentDescription = stringResource(com.bitchat.android.R.string.cd_image),
                modifier = imageModifier,
                contentScale = ContentScale.Fit
            )
        }
        val showCancel = message.sender == currentUserNickname && (message.deliveryStatus is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered)
        if (showCancel) {
            val palette = LocalBitchatPalette.current
            com.bitchat.android.core.ui.component.paper.PaperIconButton(
                icon = Icons.Filled.Close,
                contentDescription = stringResource(com.bitchat.android.R.string.cd_cancel),
                onClick = { onCancelTransfer?.invoke(message) },
                modifier = Modifier.align(Alignment.TopEnd).padding(8.dp),
                size = 30.dp,
                iconSize = 15.dp,
                filled = true,
                container = palette.ink.copy(alpha = 0.82f),
                tint = palette.onInk,
            )
        }
        if (paper && sending) {
            com.bitchat.android.core.ui.component.paper.PaperProgressBar(
                fraction = progressFraction ?: 0f,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(10.dp),
                color = LocalBitchatPalette.current.accentGreen,
            )
        }
    }
    if (paper) {
        val style = LocalPaperBubbleStyle.current
        val caption = remember(bmp, path) {
            val kb = runCatching { java.io.File(path).length() / 1024 }.getOrDefault(0L)
            val size = if (kb >= 1024) String.format(java.util.Locale.ROOT, "%.1f MB", kb / 1024f) else "$kb KB"
            "IMG · ${bmp.width}×${bmp.height} · $size"
        }
        com.bitchat.android.core.ui.component.paper.MonoLabel(
            text = caption,
            color = style?.faint ?: LocalBitchatPalette.current.inkFaint,
            modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 3.dp),
        )
    }
    }
}
