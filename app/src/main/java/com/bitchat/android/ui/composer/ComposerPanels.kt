package com.bitchat.android.ui.composer

import com.bitchat.android.ui.ComposerProblem
import androidx.compose.foundation.layout.height
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSwap
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Settings
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.chat.AttachmentKind
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.ui.media.PicturePill
import com.bitchat.android.ui.media.ViewerBackdrop
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.media.formatVideoDuration
import com.bitchat.android.ui.media.rememberVideoPreview
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.util.AppConstants
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Big enough to recognize the photo, small enough to leave room for the chat above a keyboard. */
private val AttachmentPhotoSize = 112.dp

/** A card above the composer's field that opens and closes with its [content]. */
@Composable
internal fun <T : Any> ComposerPanel(content: T?, body: @Composable (T) -> Unit) {
    // Kept through the exit animation, which would otherwise have nothing left to show.
    var shown by remember { mutableStateOf(content) }
    if (content != null && content != shown) shown = content
    AnimatedVisibility(
        visible = content != null,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(
            tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Bottom
        ),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(
            tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
            shrinkTowards = Alignment.Bottom
        )
    ) {
        shown?.let { body(it) }
    }
}

/**
 * What [ComposerAttachmentCard] shows: the attachment, or null while it is still being prepared.
 * [preparing] then says what it will be, once that is known.
 */
internal data class ShownAttachment(val attachment: ComposerAttachment?, val preparing: AttachmentKind? = null)

/** The photo, video or file about to be sent, and who gets it. */
@Composable
internal fun ComposerAttachmentCard(
    shown: ShownAttachment,
    recipient: String,
    onRemove: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val attachment = shown.attachment
    ComposerCard(modifier) {
        PaperSwap(attachment, alignment = Alignment.Center) { shownAttachment ->
            if (shownAttachment?.kind == AttachmentKind.Photo) {
                AttachmentPhoto(shownAttachment.path)
            } else if (shownAttachment?.kind == AttachmentKind.Video) {
                AttachmentVideo(shownAttachment.path)
            } else {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .background(palette.sunken, PaperShapes.Well),
                    contentAlignment = Alignment.Center
                ) {
                    if (shownAttachment == null) ComposerSpinner()
                    else Icon(PaperIcons.File, contentDescription = null, tint = palette.ink, modifier = Modifier.size(22.dp))
                }
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = when (attachment?.kind) {
                    AttachmentKind.Photo -> stringResource(R.string.remote_media_photo)
                    AttachmentKind.Video -> stringResource(R.string.media_type_video)
                    AttachmentKind.File -> remember(attachment.path) {
                        val file = File(attachment.path)
                        "${file.name} · ${FileUtils.formatFileSize(file.length())}"
                    }
                    null -> stringResource(
                        if (shown.preparing == AttachmentKind.Video) R.string.video_preparing
                        else R.string.remote_media_loading
                    )
                },
                style = MaterialTheme.typography.titleSmall,
                color = palette.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = recipient,
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        PaperReveal(
            visible = attachment != null,
            // Its height from the start, or it would come down into the corner.
            modifier = Modifier.align(Alignment.Top).height(34.dp),
            style = PaperRevealStyle.Inline
        ) {
            PaperIconButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.group_remove),
                onClick = onRemove,
                size = 34.dp,
                iconSize = 16.dp,
                elevated = false,
                container = palette.sunken
            )
        }
    }
}

@Composable
private fun AttachmentPhoto(path: String) {
    val palette = LocalPaperPalette.current
    val widthPx = with(LocalDensity.current) { AttachmentPhotoSize.roundToPx() }
    val bitmap = key(path) {
        produceState<Bitmap?>(null) {
            value = withContext(Dispatchers.IO) { ImageUtils.decodeChatThumbnail(path, widthPx) }
        }.value
    }
    Box(
        Modifier
            .size(AttachmentPhotoSize)
            .clip(PaperShapes.Well)
            .background(palette.sunken)
    ) {
        AnimatedVisibility(visible = bitmap != null, enter = fadeIn(tween(BitchatMotion.STANDARD_MS))) {
            bitmap?.let {
                Image(
                    bitmap = it.asImageBitmap(),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

@Composable
private fun AttachmentVideo(path: String) {
    val preview = rememberVideoPreview(path)
    Box(
        Modifier
            .size(AttachmentPhotoSize)
            .clip(PaperShapes.Well)
            .background(ViewerBackdrop)
    ) {
        AnimatedVisibility(visible = preview?.thumbnail != null, enter = fadeIn(tween(BitchatMotion.STANDARD_MS))) {
            preview?.thumbnail?.let { frame ->
                Image(
                    bitmap = remember(frame) { frame.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        PicturePill(Modifier.align(Alignment.BottomStart).padding(6.dp)) {
            Icon(PaperIcons.Video, contentDescription = null, tint = ViewerContent, modifier = Modifier.size(12.dp))
            PaperReveal(preview?.durationMs, style = PaperRevealStyle.Inline) { durationMs ->
                Text(
                    text = formatVideoDuration(durationMs),
                    style = PaperType.monoLabel,
                    color = ViewerContent,
                    modifier = Modifier.padding(start = 5.dp)
                )
            }
        }
    }
}

/** Says why a tap came to nothing and, where only the system settings help, opens them. */
@Composable
internal fun ComposerProblemCard(problem: ComposerProblem, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    val context = LocalContext.current
    ComposerCard(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        PaperSwap(problem, Modifier.weight(1f), Alignment.Center) { shown ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Icon(
                    imageVector = PaperIcons.CircleAlert,
                    contentDescription = null,
                    tint = palette.accentOrange,
                    modifier = Modifier.padding(start = 6.dp).size(18.dp)
                )
                Text(
                    text = if (shown == ComposerProblem.FileTooLarge) {
                        stringResource(shown.text, AppConstants.Media.MAX_FILE_SIZE_BYTES / (1024 * 1024))
                    } else {
                        stringResource(shown.text)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.ink,
                    modifier = Modifier.weight(1f)
                )
                if (shown.isFixedInSettings) {
                    PaperButton(
                        text = stringResource(R.string.crew_open_settings),
                        onClick = {
                            val settings = Intent(
                                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                Uri.fromParts("package", context.packageName, null)
                            )
                            runCatching { context.startActivity(settings) }
                                .onFailure { Log.w("ComposerProblem", "No settings screen", it) }
                        },
                        style = PaperButtonStyle.Tonal,
                        compact = true
                    )
                }
            }
        }
    }
}

/** A photo, video, voice note or file is held back until [name]'s phone answers. */
@Composable
internal fun ComposerWaitingCard(name: String, modifier: Modifier = Modifier) {
    ComposerCard(modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        ComposerSpinner(Modifier.padding(start = 6.dp))
        Text(
            text = stringResource(R.string.media_waiting_for, name),
            style = MaterialTheme.typography.bodyMedium,
            color = LocalPaperPalette.current.inkMuted,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
    }
}

/** Nothing can be sent to this chat, and [reason] says why. Commands still work in the field below. */
@Composable
internal fun ComposerUnavailableCard(reason: String, modifier: Modifier = Modifier) {
    ComposerCard(modifier) {
        Text(
            text = reason,
            style = MaterialTheme.typography.bodyMedium,
            color = LocalPaperPalette.current.inkMuted,
            modifier = Modifier.weight(1f).padding(horizontal = 6.dp)
        )
    }
}

@Composable
private fun ComposerCard(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 8.dp)
            .paperSurface(LocalPaperPalette.current, PaperShapes.Card, elevation = PaperElevation.Raised)
            .heightIn(min = 52.dp)
            .padding(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        content = content
    )
}

@Composable
private fun ComposerSpinner(modifier: Modifier = Modifier) {
    CircularProgressIndicator(
        modifier = modifier.size(18.dp),
        color = LocalPaperPalette.current.inkMuted,
        strokeWidth = 2.dp
    )
}
