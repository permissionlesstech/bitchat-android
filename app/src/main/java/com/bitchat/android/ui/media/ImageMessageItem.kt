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
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import androidx.compose.material3.ColorScheme
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.ui.theme.LocalBitchatPalette
import androidx.compose.ui.platform.LocalDensity
import android.graphics.BitmapFactory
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
    val palette = LocalBitchatPalette.current
    val path = message.content.trim()
    // Bubble mode wraps the image in the same tinted shell as text bubbles; Matrix mode keeps
    // the flat header-plus-card layout.
    val bubblesMode = bubbles
    val imageShape = androidx.compose.foundation.shape.RoundedCornerShape(10.dp)

    val cardWidthPx = with(LocalDensity.current) { CHAT_IMAGE_CARD_WIDTH.roundToPx() }
    var bmp by remember(path, cardWidthPx) { mutableStateOf<android.graphics.Bitmap?>(null) }
    var decodeSettled by remember(path, cardWidthPx) { mutableStateOf(false) }
    LaunchedEffect(path, cardWidthPx) {
        bmp = null
        decodeSettled = false
        val decoded = withContext(Dispatchers.Default) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            val (reqWidth, reqHeight) = ImageUtils.chatThumbnailRequest(
                bounds.outWidth,
                bounds.outHeight,
                cardWidthPx
            )
            ImageUtils.decodeSampledFile(path, reqWidth, reqHeight)
        }
        bmp = decoded
        decodeSettled = true
    }

    // Prefer the list computed once for the transcript. Fall back to a scan when a caller
    // has only this row.
    val imagePaths = galleryPaths ?: remember(messages) {
        messages.filter { it.type == BitchatMessageType.Image }
            .map { it.content.trim() }
    }
    val haptic = LocalHapticFeedback.current

    if (bubblesMode) {
        MediaBubbleShell(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = meshService.myPeerID,
            showSender = showSender,
            timeFormatter = timeFormatter,
            onNicknameClick = onNicknameClick,
            onLongPress = { onMessageLongPress?.invoke(message) },
            modifier = modifier,
        ) {
            ImageMessageCard(
                message = message,
                currentUserNickname = currentUserNickname,
                path = path,
                bmp = bmp,
                decodeSettled = decodeSettled,
                imagePaths = imagePaths,
                imageShape = imageShape,
                onImageClick = onImageClick,
                onCancelTransfer = onCancelTransfer,
                onLongPress = {
                    haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                    onMessageLongPress?.invoke(message)
                },
            )
        }
        return
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.Start,
    ) {
        val headerText = com.bitchat.android.ui.formatMessageHeaderAnnotatedString(
            message = message,
            currentUserNickname = currentUserNickname,
            myPeerID = meshService.myPeerID,
            palette = palette,
            contentColor = colorScheme.onSurface,
            timeFormatter = timeFormatter,
            includeSender = showSender
        )
        AnnotatedClickableText(
            text = headerText,
            annotationTags = listOf("nickname_click"),
            onAnnotationClick = { tag, item ->
                if (tag == "nickname_click" && onNicknameClick != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNicknameClick.invoke(item)
                    true
                } else {
                    false
                }
            },
            onLongPress = { onMessageLongPress?.invoke(message) },
            fontFamily = BitchatFontFamily,
            color = colorScheme.onSurface,
        )

        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
            ImageMessageCard(
                    message = message,
                    currentUserNickname = currentUserNickname,
                    path = path,
                    bmp = bmp,
                decodeSettled = decodeSettled,
                    imagePaths = imagePaths,
                    imageShape = imageShape,
                    onImageClick = onImageClick,
                    onCancelTransfer = onCancelTransfer,
                    onLongPress = null,
                )
        }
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
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    if (bmp == null) {
        if (!decodeSettled) {
            Box(
                modifier = Modifier
                    .width(220.dp)
                    .height(160.dp)
                    .clip(imageShape)
                    .background(MaterialTheme.colorScheme.surfaceVariant)
            )
        } else {
            Text(text = stringResource(com.bitchat.android.R.string.image_unavailable), fontFamily = BitchatFontFamily, color = Color.Gray)
        }
        return
    }
    val img = bmp.asImageBitmap()
    val aspect = (bmp.width.toFloat() / bmp.height.toFloat()).takeIf { it.isFinite() && it > 0 } ?: 1f
    val progressFraction: Float? = when (val st = message.deliveryStatus) {
        is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered -> if (st.total > 0) st.reached.toFloat() / st.total.toFloat() else 0f
        else -> null
    }
    Box {
        val imageModifier = Modifier
            .widthIn(max = 300.dp)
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
                contentScale = ContentScale.Fit
            )
        }
        // Cancel button overlay during sending
        val showCancel = message.sender == currentUserNickname && (message.deliveryStatus is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered)
        if (showCancel) {
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(4.dp)
                    .size(22.dp)
                    .background(Color.Gray.copy(alpha = 0.6f), CircleShape)
                    .clickable { onCancelTransfer?.invoke(message) },
                contentAlignment = Alignment.Center
            ) {
                Icon(imageVector = Icons.Filled.Close, contentDescription = stringResource(com.bitchat.android.R.string.cd_cancel), tint = Color.White, modifier = Modifier.size(14.dp))
            }
        }
    }
}
