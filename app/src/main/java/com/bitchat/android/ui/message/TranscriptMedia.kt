package com.bitchat.android.ui.message

import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import com.bitchat.android.features.media.ImageBoundsCache
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.ui.media.VoiceNotePlayback
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Fewer than [ImageBoundsCache] holds, so that measuring them never pushes out one another. */
private const val PremeasuredPhotos = 256

/** Collects locally-available image paths for swipe navigation, excluding undownloaded remote media. */
internal fun buildImageGalleryPaths(messages: List<BitchatMessage>): List<String> =
    messages.mapNotNull { message ->
        if (message.type == BitchatMessageType.Image && message.remoteMedia == null) {
            message.content.trim().takeIf { it.isNotEmpty() }
        } else {
            null
        }
    }

/** The photos to swipe through once one is opened. */
@Composable
internal fun rememberImageGallery(messages: List<BitchatMessage>): List<String> {
    val imageGallery = remember(messages) {
        buildImageGalleryPaths(messages)
    }
    // Photos further up take their final shape before they are scrolled to, newest first.
    LaunchedEffect(imageGallery) {
        withContext(Dispatchers.IO) {
            imageGallery.asReversed().take(PremeasuredPhotos).forEach { path ->
                ensureActive()
                ImageBoundsCache.read(path)
            }
        }
    }
    return imageGallery
}

/** Silences a voice note once its conversation is left, or the message itself is gone. */
@Composable
internal fun VoiceNotesStayInConversation(conversationKey: Any?, messages: List<BitchatMessage>) {
    val context = LocalContext.current
    val playback = remember(context) { VoiceNotePlayback.getInstance(context) }
    val activity = LocalActivity.current
    // Two conversations can be on screen, one below a sheet, so only the note's own may stop it.
    val playing = playback.playing
    var ownNote by remember(conversationKey) { mutableStateOf<String?>(null) }
    DisposableEffect(playback, conversationKey) {
        playback.retryUnplayable()
        onDispose {
            if (activity?.isChangingConfigurations != true && playback.playing == ownNote) playback.pause()
        }
    }
    LaunchedEffect(conversationKey, messages, playing) {
        val isHere = playing != null &&
            messages.any { it.type == BitchatMessageType.Audio && it.content.trim() == playing }
        if (isHere) ownNote = playing
        else if (playing != null && playing == ownNote) playback.forget(playing)
    }
}
