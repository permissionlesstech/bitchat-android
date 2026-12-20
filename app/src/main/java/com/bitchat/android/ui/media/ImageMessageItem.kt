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
import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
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
import com.bitchat.android.ui.theme.LocalPaperPalette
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
    // The photo's real dimensions, known before its pixels are: a photo we just sent has them
    // cached at save time, so its bubble takes its final shape on the first frame.
    var bounds by remember(path) { mutableStateOf(ImageUtils.cachedImageBounds(path)) }
    LaunchedEffect(path, cardWidthPx) {
        if (bounds == null) {
            bounds = withContext(Dispatchers.IO) { ImageUtils.readImageBounds(path) }
        }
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
            bounds = bounds,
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

/** Proportions assumed for a photo whose dimensions are not known yet (a photo-like 4:3). */
private const val PLACEHOLDER_ASPECT = 4f / 3f

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageMessageCard(
    message: BitchatMessage,
    currentUserNickname: String,
    path: String,
    bmp: android.graphics.Bitmap?,
    bounds: ImageUtils.ImageBounds?,
    decodeSettled: Boolean,
    imagePaths: List<String>,
    imageShape: androidx.compose.foundation.shape.RoundedCornerShape,
    paper: Boolean,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    onCancelTransfer: ((BitchatMessage) -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    val palette = LocalPaperPalette.current
    if (bmp == null && decodeSettled) {
        Text(
            text = stringResource(com.bitchat.android.R.string.image_unavailable),
            style = if (paper) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyMedium.copy(fontFamily = BitchatFontFamily),
            color = LocalPaperBubbleStyle.current?.muted ?: palette.inkMuted,
            modifier = if (paper) Modifier.padding(horizontal = 10.dp, vertical = 6.dp) else Modifier,
        )
        return
    }
    val aspect = (bounds?.aspectRatio ?: bmp?.let { it.width.toFloat() / it.height.toFloat() })
        ?.takeIf { it.isFinite() && it > 0f }
        ?: PLACEHOLDER_ASPECT
    val progressFraction: Float? = when (val st = message.deliveryStatus) {
        is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered -> if (st.total > 0) st.reached.toFloat() / st.total.toFloat() else 0f
        else -> null
    }
    val sending = progressFraction != null && progressFraction < 1f && message.sender == currentUserNickname
    val showCancel = message.sender == currentUserNickname &&
        message.deliveryStatus is com.bitchat.android.model.DeliveryStatus.PartiallyDelivered
    // A photo decoded after the bubble appeared fades up out of its well instead of popping in.
    val reveal = remember(path) { Animatable(if (bmp != null) 1f else 0f) }
    LaunchedEffect(bmp != null) {
        if (bmp != null) reveal.animateTo(1f, tween(BitchatMotion.STANDARD_MS))
    }

    ImageWithCaption(
        image = {
            // One frame for every state. Its size comes from the photo's proportions alone, so the
            // placeholder, the block-by-block reveal while sending and the finished photo all
            // occupy exactly the same box. Overlays (cancel, progress) live inside it and can
            // never widen the bubble.
            Box(
                modifier = Modifier
                    .widthIn(max = if (paper) 264.dp else 300.dp)
                    .heightIn(max = 360.dp)
                    .aspectRatio(aspect)
                    .clip(imageShape)
                    .background(palette.sunken)
            ) {
                if (bmp != null) {
                    val img = remember(bmp) { bmp.asImageBitmap() }
                    val imageModifier = Modifier
                        .matchParentSize()
                        .graphicsLayer { alpha = reveal.value }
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
                }
                if (showCancel) {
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
                        color = palette.accentGreen,
                    )
                }
            }
        },
        caption = if (paper) {
            {
                val style = LocalPaperBubbleStyle.current
                val prefix = stringResource(com.bitchat.android.R.string.image_caption_prefix)
                // Read file size off the main thread to avoid stat() calls during scroll.
                val fileSizeBytes by produceState<Long?>(initialValue = null, key1 = path) {
                    value = withContext(Dispatchers.IO) {
                        runCatching { java.io.File(path).length().takeIf { it > 0L } }.getOrNull()
                    }
                }
                val sizeLabel = fileSizeBytes?.let {
                    com.bitchat.android.features.file.FileUtils.formatFileSize(it)
                }
                val dims = bounds ?: bmp?.let { ImageUtils.ImageBounds(it.width, it.height) }
                val caption = listOfNotNull(
                    prefix,
                    dims?.let { "${it.width}×${it.height}" },
                    sizeLabel,
                ).joinToString(" · ")
                com.bitchat.android.core.ui.component.paper.MonoLabel(
                    text = caption,
                    color = style?.faint ?: palette.inkFaint,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = 3.dp),
                )
            }
        } else {
            null
        },
    )
}

/**
 * Lays a caption under an image, never wider than the image: a long caption under a narrow
 * portrait photo is cut short instead of stretching the bubble past the photo's edge.
 */
@Composable
private fun ImageWithCaption(
    image: @Composable () -> Unit,
    caption: (@Composable () -> Unit)?,
) {
    Layout(
        content = {
            image()
            caption?.invoke()
        }
    ) { measurables, constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val imagePlaceable = measurables[0].measure(loose)
        val captionPlaceable = measurables.getOrNull(1)?.measure(
            loose.copy(maxWidth = imagePlaceable.width)
        )
        val height = imagePlaceable.height + (captionPlaceable?.height ?: 0)
        layout(imagePlaceable.width, height) {
            imagePlaceable.place(0, 0)
            captionPlaceable?.place(0, imagePlaceable.height)
        }
    }
}
