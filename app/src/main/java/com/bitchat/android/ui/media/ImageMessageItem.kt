package com.bitchat.android.ui.media

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSwap
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import com.bitchat.android.features.media.ImageBounds
import com.bitchat.android.features.media.ImageBoundsCache
import com.bitchat.android.features.media.ImageUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.Alignment
import com.bitchat.android.ui.theme.BitchatMotion
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.message.LocalPaperBubbleStyle
import com.bitchat.android.model.BitchatMessage
import androidx.compose.ui.platform.LocalDensity

internal val CHAT_IMAGE_CARD_WIDTH = 300.dp

/** The mat around a photo inside its card. */
private val PhotoMat = 5.dp

/** A photo in its card. */
@Composable
internal fun ImageMessageContent(
    message: BitchatMessage,
    galleryPaths: List<String>,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    onCancelSend: (() -> Unit)?,
    onLongPress: (() -> Unit)?,
) {
    val path = message.content.trim()
    // The photo sits on a thin mat inside its card, its corners following the card's.
    val imageShape = androidx.compose.foundation.shape.RoundedCornerShape(17.dp)
    val cardWidthPx = with(LocalDensity.current) { CHAT_IMAGE_CARD_WIDTH.roundToPx() }
    val cachedBmp = remember(path, cardWidthPx) {
        ImageUtils.getCachedChatThumbnail(path, cardWidthPx)
    }
    var bmp by remember(path, cardWidthPx) { mutableStateOf(cachedBmp) }
    var decodeSettled by remember(path, cardWidthPx) { mutableStateOf(cachedBmp != null) }
    // The photo's real dimensions, known before its pixels are: one just sent or received has them
    // cached at save time, so its bubble takes its final shape on the first frame.
    var bounds by remember(path) { mutableStateOf(ImageBoundsCache.get(path)) }
    LaunchedEffect(path, cardWidthPx) {
        if (bounds == null) {
            bounds = withContext(Dispatchers.IO) { ImageBoundsCache.read(path) }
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

    PaperSwap(bmp == null && decodeSettled && onCancelSend == null && message.sendProgress == null) { isUnavailable ->
        if (isUnavailable) {
            Text(
                text = stringResource(com.bitchat.android.R.string.image_unavailable),
                style = MaterialTheme.typography.bodyMedium,
                color = LocalPaperBubbleStyle.current?.muted ?: LocalPaperPalette.current.inkMuted,
                modifier = Modifier.padding(PhotoMat).padding(horizontal = 10.dp, vertical = 6.dp),
            )
        } else {
            ImageMessageCard(
                path = path,
                bmp = bmp,
                bounds = bounds,
                imagePaths = galleryPaths,
                imageShape = imageShape,
                sendProgress = message.sendProgress,
                onImageClick = onImageClick,
                onCancelSend = onCancelSend,
                onLongPress = onLongPress,
                modifier = Modifier.padding(PhotoMat),
            )
        }
    }
}

/** Proportions assumed for a photo whose dimensions are not known yet (a photo-like 4:3). */
private const val PLACEHOLDER_ASPECT = 4f / 3f
private const val MIN_CARD_ASPECT = 1f / 3f
private const val MAX_CARD_ASPECT = 3f

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ImageMessageCard(
    path: String,
    bmp: android.graphics.Bitmap?,
    bounds: ImageBounds?,
    imagePaths: List<String>,
    imageShape: androidx.compose.foundation.shape.RoundedCornerShape,
    sendProgress: Float?,
    onImageClick: ((String, List<String>, Int) -> Unit)?,
    onCancelSend: (() -> Unit)?,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    // Eased, for a photo whose proportions had to be read from its file first.
    val aspect by animateFloatAsState(
        (bounds?.aspectRatio ?: bmp?.let { it.width.toFloat() / it.height.toFloat() })
            ?.takeIf { it.isFinite() && it > 0f }
            ?.coerceIn(MIN_CARD_ASPECT, MAX_CARD_ASPECT)
            ?: PLACEHOLDER_ASPECT,
        tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "photoAspect",
    )
    val sending = rememberSendProgress(sendProgress)
    // A photo decoded after the bubble appeared fades up out of its well instead of popping in.
    val reveal = remember(path) { Animatable(if (bmp != null) 1f else 0f) }
    LaunchedEffect(bmp != null) {
        if (bmp != null) reveal.animateTo(1f, tween(BitchatMotion.STANDARD_MS))
    }

    // One frame for every state. Its size comes from the photo's proportions alone, so the
    // placeholder, the block-by-block reveal while sending and the finished photo all
    // occupy exactly the same box. Overlays (cancel, progress) live inside it and can
    // never widen the bubble.
    Box(
        modifier = modifier
            .widthIn(max = 264.dp)
            .heightIn(max = 360.dp)
            .aspectRatio(aspect)
            .clip(imageShape)
            .background(palette.sunken)
    ) {
        if (bmp != null) {
            val img = remember(bmp) { bmp.asImageBitmap() }
            // Tiles develop into the photo as fragments reach the mesh. Once sent, the whole photo
            // comes up under them, so the tiles still missing fade in together.
            if (sending.isShown) {
                BlockRevealImage(
                    bitmap = img,
                    progress = { sending.fraction },
                    blocksX = 12,
                    blocksY = 8,
                    modifier = Modifier.matchParentSize().graphicsLayer { alpha = reveal.value },
                )
            }
            Image(
                bitmap = img,
                contentDescription = stringResource(com.bitchat.android.R.string.cd_image),
                modifier = Modifier
                    .matchParentSize()
                    .graphicsLayer { alpha = reveal.value * (1f - sending.presence) }
                    .combinedClickable(
                        onClick = {
                            val currentIndex = imagePaths.indexOf(path)
                            onImageClick?.invoke(path, imagePaths, currentIndex)
                        },
                        onLongClick = { onLongPress?.invoke() },
                    ),
                contentScale = ContentScale.Fit
            )
        }
        AnimatedVisibility(
            visible = onCancelSend != null,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.STANDARD_MS)),
            modifier = Modifier.align(Alignment.TopEnd),
        ) {
            com.bitchat.android.core.ui.component.paper.PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(com.bitchat.android.R.string.cd_cancel),
                onClick = { onCancelSend?.invoke() },
                modifier = Modifier.padding(8.dp),
                size = 30.dp,
                iconSize = 15.dp,
                filled = true,
                container = palette.ink.copy(alpha = 0.82f),
                tint = palette.onInk,
            )
        }
        if (sending.isShown) {
            com.bitchat.android.core.ui.component.paper.PaperProgressBar(
                fraction = sending.fraction,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(10.dp)
                    .graphicsLayer { alpha = sending.presence },
                color = palette.action,
            )
        }
    }
}
