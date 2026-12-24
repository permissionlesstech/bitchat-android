package com.bitchat.android.ui.placefeed

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.nostr.placefeed.PlaceFeedMediaService
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** What the well of a photo shows. */
private enum class PhotoStage { OFFER, LOADING, LOADED, FAILED }

/**
 * A Blossom photo. Nothing is fetched until the user taps (or opts into auto-load in settings);
 * the download goes over Tor and is rejected unless its SHA-256 matches the post's `imeta` tag.
 * The card shows a crop; once loaded, a tap shows the whole photo.
 */
@Composable
internal fun PlaceFeedAttachment(
    attachment: NostrProtocol.MediaAttachment,
    autoLoad: Boolean,
    onOpen: (PlaceFeedPhoto) -> Unit
) {
    val palette = LocalPaperPalette.current
    val aspect = remember(attachment.dimensions) { aspectRatioOf(attachment.dimensions) }
    var requested by remember(attachment.id) {
        mutableStateOf(autoLoad || PlaceFeedMediaService.getCachedBytes(attachment.sha256Hex) != null)
    }
    var bitmap by remember(attachment.id) { mutableStateOf<Bitmap?>(null) }
    var photo by remember(attachment.id) { mutableStateOf<PlaceFeedPhoto?>(null) }
    var failed by remember(attachment.id) { mutableStateOf(false) }
    var attempt by remember(attachment.id) { mutableIntStateOf(0) }

    LaunchedEffect(attachment.id, requested, attempt, autoLoad) {
        if (!requested && autoLoad) requested = true
        if (!requested || bitmap != null) return@LaunchedEffect
        failed = false
        bitmap = runCatching {
            val bytes = PlaceFeedMediaService.downloadAttachment(attachment)
            photo = PlaceFeedPhoto(attachment, bytes)
            withContext(Dispatchers.Default) { decodeSampled(bytes, maxDimension = 1280) }
        }.getOrNull()
        failed = bitmap == null
    }

    val shape = PaperShapes.Well
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(aspect)
            .clip(shape)
            .background(palette.sunken, shape)
            .then(
                when {
                    bitmap != null -> Modifier.clickable(
                        onClickLabel = stringResource(R.string.place_feed_photo_open),
                        onClick = { photo?.let(onOpen) }
                    )
                    !requested || failed -> Modifier.clickable(
                        onClickLabel = stringResource(R.string.place_feed_photo_load)
                    ) {
                        if (failed) attempt++ else requested = true
                    }
                    else -> Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        val stage = when {
            bitmap != null -> PhotoStage.LOADED
            failed -> PhotoStage.FAILED
            requested -> PhotoStage.LOADING
            else -> PhotoStage.OFFER
        }
        PaperSwap(stage, modifier = Modifier.matchParentSize()) { shown ->
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                when (shown) {
                    PhotoStage.LOADED -> bitmap?.let { loaded ->
                        Image(
                            bitmap = loaded.asImageBitmap(),
                            contentDescription = stringResource(R.string.place_feed_photo),
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.matchParentSize()
                        )
                    }
                    PhotoStage.FAILED -> PhotoPlaceholderLabel(
                        title = stringResource(R.string.place_feed_photo_failed),
                        subtitle = stringResource(R.string.place_feed_photo_retry),
                        tint = palette.accentRed,
                        monoSubtitle = false
                    )
                    PhotoStage.LOADING -> CircularProgressIndicator(
                        modifier = Modifier.size(22.dp),
                        strokeWidth = 2.dp,
                        color = palette.ink,
                        trackColor = Color.Transparent
                    )
                    PhotoStage.OFFER -> PhotoPlaceholderLabel(
                        title = stringResource(R.string.place_feed_photo_tap_to_load),
                        subtitle = attachment.sizeBytes?.let { bytes ->
                            stringResource(R.string.place_feed_photo_size_kb, (bytes + 1023) / 1024)
                        },
                        tint = palette.inkMuted,
                        monoSubtitle = true
                    )
                }
            }
        }
    }
}

/** Placeholder inside an unloaded photo well: glyph, sans title, and its size as a mono label. */
@Composable
private fun PhotoPlaceholderLabel(title: String, subtitle: String?, tint: Color, monoSubtitle: Boolean) {
    val palette = LocalPaperPalette.current
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        PaperHeroIcon(icon = PaperIcons.EyeOff, tint = tint, size = 28.dp)
        Spacer(Modifier.height(10.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = if (tint == palette.accentRed) palette.accentRed else palette.ink
        )
        if (subtitle != null) {
            Spacer(Modifier.height(3.dp))
            if (monoSubtitle) {
                MonoLabel(text = subtitle)
            } else {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }
        }
    }
}

private const val DEFAULT_IMAGE_ASPECT = 4f / 3f
private const val MAX_IMAGE_DIMENSION = 100_000

/**
 * Aspect ratio from an untrusted remote `dim` value ("WxH"). Only plain
 * positive integers in 1..[MAX_IMAGE_DIMENSION] are accepted; anything else
 * (exponents, signs, decimals, NaN/Infinity, extra parts) falls back to the
 * default so `Modifier.aspectRatio` never receives a non-finite value.
 */
private fun aspectRatioOf(dimensions: String?): Float {
    val parts = dimensions?.trim()?.lowercase()?.split('x') ?: return DEFAULT_IMAGE_ASPECT
    if (parts.size != 2) return DEFAULT_IMAGE_ASPECT
    val w = parseImageDimension(parts[0]) ?: return DEFAULT_IMAGE_ASPECT
    val h = parseImageDimension(parts[1]) ?: return DEFAULT_IMAGE_ASPECT
    val ratio = w.toFloat() / h.toFloat()
    if (!ratio.isFinite() || ratio <= 0f) return DEFAULT_IMAGE_ASPECT
    return ratio.coerceIn(0.75f, 1.9f)
}

private fun parseImageDimension(raw: String): Int? {
    if (raw.isEmpty() || raw.length > 6 || !raw.all { it in '0'..'9' }) return null
    return raw.toIntOrNull()?.takeIf { it in 1..MAX_IMAGE_DIMENSION }
}
