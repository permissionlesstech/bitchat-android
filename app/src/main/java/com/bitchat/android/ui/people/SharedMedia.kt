package com.bitchat.android.ui.people

import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedVisibility
import android.content.Context
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.TitledColumn
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperCardSlice
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperCard
import com.bitchat.android.core.ui.rememberTopBarAlpha
import com.bitchat.android.features.file.FileUtils
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.FullScreenVideoPlayer
import com.bitchat.android.ui.media.PhotoCaption
import com.bitchat.android.ui.media.PicturePill
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.fileTypeLabel
import com.bitchat.android.ui.media.formatVideoDuration
import com.bitchat.android.ui.media.rememberVideoPreview
import com.bitchat.android.ui.media.openStoredFile
import com.bitchat.android.ui.media.photoCaption
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A photo, video or file of a private chat that is on this phone. */
@Immutable
internal data class SharedMediaItem(
    val messageID: String,
    val path: String,
    val isPhoto: Boolean,
    /** Who sent it and when. */
    val caption: PhotoCaption,
    /** Null until read from the disk. */
    val size: Long? = null,
    val isVideo: Boolean = false
) {
    /** Shown as a tile among the pictures rather than by name among the files. */
    val isPicture: Boolean get() = isPhoto || isVideo
    val name: String get() = File(path).name
}

/**
 * The photos, videos and files among [messages], the latest first. Leaves out those that were not
 * downloaded yet, whose message holds only a reference, and videos still being streamed to us.
 */
internal fun sharedMediaIn(
    messages: List<BitchatMessage>,
    isOwn: (BitchatMessage) -> Boolean
): List<SharedMediaItem> =
    messages.asReversed().mapNotNull { message ->
        val isPhoto = message.type == BitchatMessageType.Image
        val isVideo = message.type == BitchatMessageType.Video
        val path = message.content.trim()
        if ((!isPhoto && !isVideo && message.type != BitchatMessageType.File) ||
            message.remoteMedia != null || path.isEmpty() ||
            (isVideo && LiveVideoManager.isPartialRecording(File(path).name))
        ) {
            return@mapNotNull null
        }
        SharedMediaItem(message.id, path, isPhoto, message.photoCaption(isOwn), isVideo = isVideo)
    }

/**
 * The photos, videos and files of a private chat, the latest first, or null until they are read. Those of
 * an open chat are there from the first frame, so that the page does not move while it slides in.
 */
@Composable
internal fun rememberSharedMedia(conversationID: String, viewModel: ChatViewModel): List<SharedMediaItem>? {
    val chats by viewModel.privateChats.collectAsStateWithLifecycle()
    val inMemory = remember(chats, conversationID) { sharedMediaIn(chats[conversationID].orEmpty(), viewModel::isOwnMessage) }
    var media by remember(conversationID) {
        val isLoaded = viewModel.loadedConversationID.value
            ?.let { viewModel.isSameConversation(it, conversationID) } == true
        mutableStateOf(inMemory.takeIf { isLoaded })
    }
    LaunchedEffect(conversationID, inMemory) { media = viewModel.sharedMedia(conversationID) }
    return media
}

/** Opens a photo or video in its viewer and a file in another app. */
@Stable
internal class SharedMediaOpener(private val context: Context) {
    var openedPicture by mutableStateOf<SharedMediaItem?>(null)

    fun open(item: SharedMediaItem) {
        if (item.isPicture) openedPicture = item else openStoredFile(context, item.path)
    }
}

/** Place once beside what opens [media]; the photos can be swiped through in its order. */
@Composable
internal fun rememberSharedMediaOpener(media: List<SharedMediaItem>): SharedMediaOpener {
    val context = LocalContext.current
    val opener = remember(context) { SharedMediaOpener(context) }
    val item = opener.openedPicture ?: return opener
    if (item.isVideo) {
        FullScreenVideoPlayer(path = item.path, caption = item.caption, onClose = { opener.openedPicture = null })
        return opener
    }
    // As they were when it was opened: one that arrives or is deleted must not turn the page.
    val photos = remember(item) { media.filter { it.isPhoto } }
    FullScreenPhotoViewer(
        photos = remember(photos) { photos.map { ViewerPhoto(it.path, it.caption) } },
        initialIndex = photos.indexOfFirst { it.messageID == item.messageID },
        onClose = { opener.openedPicture = null }
    )
    return opener
}

/** One line of the latest photos, videos and files under its label, which leads to the rest if there is more. */
@Composable
internal fun SharedMediaStrip(
    media: List<SharedMediaItem>,
    onShowAll: () -> Unit,
    modifier: Modifier = Modifier
) {
    val opener = rememberSharedMediaOpener(media)
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val columns = mediaColumns(maxWidth, minimum = 4)
        val tileSize = (maxWidth - StripSpacing * (columns - 1)) / columns
        val tiles = rememberLazyListState()
        // A list stays with the item it was at, which would leave a new first tile outside it.
        SideEffect { tiles.requestScrollToItem(0) }
        Column {
            PaperSectionHeader(
                text = stringResource(R.string.shared_media_title),
                modifier = if (media.size > columns) {
                    Modifier.clickable(role = Role.Button, onClick = onShowAll)
                } else {
                    Modifier
                },
                trailing = if (media.size <= columns) null else {
                    {
                        MonoLabel(
                            text = stringResource(R.string.shared_media_all, media.size),
                            style = PaperType.monoSection
                        )
                    }
                }
            )
            // Only for its tiles to come, go and trade places; it always fits.
            LazyRow(
                state = tiles,
                modifier = Modifier.outdent(PaperSpacing.Screen),
                contentPadding = PaddingValues(horizontal = PaperSpacing.Screen),
                horizontalArrangement = Arrangement.spacedBy(StripSpacing),
                userScrollEnabled = false
            ) {
                items(media.take(columns), key = { it.messageID }) { item ->
                    MediaTile(item, onOpen = opener::open, modifier = Modifier.animateItem().size(tileSize))
                }
            }
        }
    }
}

private val StripSpacing = 8.dp

/** Reaches over a [margin] around it, for what brings its own or has a shadow to show there. */
private fun Modifier.outdent(margin: Dp): Modifier = layout { measurable, constraints ->
    val reach = margin.roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = reach * 2))
    layout(placeable.width - reach * 2, placeable.height) { placeable.place(-reach, 0) }
}

/** Everything shared in a private chat: photos and videos as a grid, files as a list. */
@Composable
internal fun SharedMediaScreen(
    conversationID: String,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    /** Called once this page has gone, whichever way. */
    onLeft: () -> Unit
) {
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(conversationID) { onDispose { currentOnLeft() } }

    val media = rememberSharedMedia(conversationID, viewModel).orEmpty()
    val opener = rememberSharedMediaOpener(media)
    val pictures = remember(media) { media.filter { it.isPicture } }
    val files = remember(media) { media.filterNot { it.isPicture } }

    BitchatScreenContainer(extendsBehindNavigationBar = true) {
        BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
            val columns = mediaColumns(maxWidth - PaperSpacing.Screen * 2, minimum = 3)
            val gridState = rememberLazyGridState()
            val navigationBar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
            TitledColumn(
                title = R.string.shared_media_title,
                onDismiss = onDismiss,
                barAlpha = rememberTopBarAlpha { gridState.canScrollBackward }
            ) {
                LazyVerticalGrid(
                    columns = GridCells.Fixed(columns),
                    state = gridState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = PaddingValues(
                        start = PaperSpacing.Screen,
                        end = PaperSpacing.Screen,
                        top = 8.dp,
                        bottom = 32.dp + navigationBar
                    ),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    if (pictures.isNotEmpty()) {
                        val title = if (pictures.any { it.isVideo }) {
                            R.string.media_tray_gallery_hint
                        } else {
                            R.string.shared_media_photos
                        }
                        fullWidthItem("photos") {
                            MediaSectionHeader(title, pictures.size, Modifier.animateItem())
                        }
                    }
                    items(
                        pictures,
                        key = { it.messageID },
                        contentType = { if (it.isVideo) "video" else "photo" }
                    ) { picture ->
                        MediaTile(
                            picture,
                            onOpen = opener::open,
                            modifier = Modifier.animateItem().padding(bottom = 6.dp).aspectRatio(1f)
                        )
                    }
                    if (files.isNotEmpty()) {
                        if (pictures.isNotEmpty()) {
                            fullWidthItem("gap") { Spacer(Modifier.animateItem().height(14.dp)) }
                        }
                        fullWidthItem("files") {
                            MediaSectionHeader(R.string.shared_media_files, files.size, Modifier.animateItem())
                        }
                    }
                    itemsIndexed(
                        files,
                        key = { _, file -> file.messageID },
                        span = { _, _ -> GridItemSpan(maxLineSpan) },
                        contentType = { _, _ -> "file" }
                    ) { index, file ->
                        PaperCardSlice(
                            isFirst = index == 0,
                            isLast = index == files.lastIndex,
                            // The slices bring their own margin.
                            modifier = Modifier.animateItem().outdent(PaperSpacing.Screen)
                        ) {
                            Column {
                                PaperReveal(index > 0) { PaperDivider(startInset = PaperRowIconInset) }
                                FileRow(file, onClick = { opener.open(file) })
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun LazyGridScope.fullWidthItem(key: String, content: @Composable LazyGridItemScope.() -> Unit) =
    item(key = key, span = { GridItemSpan(maxLineSpan) }, contentType = key, content = content)

@Composable
private fun MediaSectionHeader(title: Int, count: Int, modifier: Modifier = Modifier) {
    PaperSectionHeader(
        text = stringResource(title),
        modifier = modifier,
        trailing = { MonoLabel(text = count.toString(), style = PaperType.monoSection) }
    )
}

@Composable
private fun FileRow(file: SharedMediaItem, onClick: () -> Unit) {
    val name = file.name
    PaperRow(
        title = name,
        subtitle = listOfNotNull(
            fileTypeLabel(name, FileUtils.getMimeTypeFromExtension(name)),
            file.size?.let(FileUtils::formatFileSize),
            conversationTimeLabel(file.caption.sentAtMs)
        ).joinToString(" · "),
        leading = { PaperRowIcon(icon = PaperIcons.File) },
        onClick = onClick
    )
}

/** As many tiles as fit at a comfortable size, but never fewer than [minimum]. */
private fun mediaColumns(width: Dp, minimum: Int): Int = (width / MaxTileSize).toInt().coerceAtLeast(minimum)

private val MaxTileSize = 128.dp

@Composable
private fun MediaTile(item: SharedMediaItem, onOpen: (SharedMediaItem) -> Unit, modifier: Modifier) {
    when {
        item.isPhoto -> PhotoTile(item, onClick = { onOpen(item) }, modifier = modifier)
        // Keyed, so that a tile never keeps the picture of the video that was here before.
        item.isVideo -> key(item.path) { VideoTile(item, onClick = { onOpen(item) }, modifier = modifier) }
        else -> FileTile(item, onClick = { onOpen(item) }, modifier = modifier)
    }
}

@Composable
private fun PhotoTile(photo: SharedMediaItem, onClick: () -> Unit, modifier: Modifier) {
    val palette = LocalPaperPalette.current
    val description = stringResource(R.string.cd_image)
    BoxWithConstraints(
        modifier = modifier
            .clip(PaperShapes.CardSmall)
            .background(palette.sunken)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        val widthPx = with(LocalDensity.current) { maxWidth.roundToPx() }
        val cached = remember(photo.path, widthPx) { ImageUtils.getCachedChatThumbnail(photo.path, widthPx) }
        // Null while decoding, false once that has failed.
        // Keyed as a whole: new keys alone would restart the load but keep the last photo's value.
        val picture by key(photo.path, widthPx) {
            produceState<Any?>(cached) {
                if (value == null) {
                    value = withContext(Dispatchers.IO) {
                        ImageUtils.decodeChatThumbnail(photo.path, widthPx)
                    } ?: false
                }
            }
        }
        // One that was already decoded is there at once.
        val reveal = remember(photo.path, widthPx) { Animatable(if (cached == null) 0f else 1f) }
        LaunchedEffect(reveal, picture != null) {
            if (picture != null) reveal.animateTo(1f, tween(BitchatMotion.STANDARD_MS))
        }
        when (val current = picture) {
            is android.graphics.Bitmap -> Image(
                bitmap = remember(current) { current.asImageBitmap() },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().graphicsLayer { alpha = reveal.value }
            )
            false -> Icon(
                imageVector = PaperIcons.ImageOff,
                contentDescription = null,
                tint = palette.inkMuted,
                modifier = Modifier.size(20.dp).graphicsLayer { alpha = reveal.value }
            )
        }
    }
}

/** The video's picture with its length, which is what tells it from a photo. */
@Composable
private fun VideoTile(video: SharedMediaItem, onClick: () -> Unit, modifier: Modifier) {
    val preview = rememberVideoPreview(video.path)
    val description = stringResource(R.string.cd_video)
    Box(
        modifier = modifier
            .clip(PaperShapes.CardSmall)
            .background(LocalPaperPalette.current.sunken)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = description }
    ) {
        AnimatedVisibility(visible = preview?.thumbnail != null, enter = fadeIn(tween(BitchatMotion.STANDARD_MS))) {
            preview?.thumbnail?.let { thumbnail ->
                Image(
                    bitmap = remember(thumbnail) { thumbnail.asImageBitmap() },
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        PicturePill(modifier = Modifier.align(Alignment.BottomEnd).padding(4.dp)) {
            Icon(
                imageVector = Icons.Filled.PlayArrow,
                contentDescription = null,
                tint = ViewerContent,
                modifier = Modifier.size(12.dp)
            )
            PaperReveal(preview?.durationMs?.takeIf { it > 0 }, style = PaperRevealStyle.Inline) {
                Text(text = formatVideoDuration(it), style = PaperType.monoLabel, color = ViewerContent)
            }
        }
    }
}

@Composable
private fun FileTile(file: SharedMediaItem, onClick: () -> Unit, modifier: Modifier) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = modifier
            .paperCard(PaperShapes.CardSmall)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = PaperIcons.File,
                contentDescription = stringResource(R.string.cd_file),
                tint = palette.ink,
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = file.name,
                style = PaperType.monoValue.copy(fontSize = PaperType.monoLabel.fontSize),
                color = palette.inkFaint,
                maxLines = 1,
                // The end tells what kind of file it is.
                overflow = TextOverflow.MiddleEllipsis
            )
        }
    }
}
