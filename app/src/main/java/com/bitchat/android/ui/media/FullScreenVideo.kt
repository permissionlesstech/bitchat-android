package com.bitchat.android.ui.media

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.ui.media.capture.Darkroom
import com.bitchat.android.ui.media.capture.PicturePill
import com.bitchat.android.ui.media.capture.PictureScrim
import com.bitchat.android.ui.media.capture.ViewerButton
import com.bitchat.android.ui.media.capture.ViewerContent
import com.bitchat.android.ui.media.capture.pullToClose
import com.bitchat.android.ui.media.capture.rememberPullToClose
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/**
 * Distraction-free live viewer: just the stream, with controls that fade away. Tap toggles the
 * controls, double-tap switches between fit and fill, and pulling the picture away closes it.
 */
@Composable
fun FullScreenLiveVideoViewer(
    messageID: String,
    senderNickname: String,
    ended: Boolean,
    onReplay: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val manager = remember(context) { LiveVideoManager.getInstance(context) }
    LaunchedEffect(Unit) { VoiceNotePlayback.getInstance(context).pause() }
    val live by manager.live.collectAsState()
    val muted by manager.mutedStreams.collectAsState()
    val info = live[messageID]
    var controlsVisible by remember { mutableStateOf(true) }
    var fill by remember { mutableStateOf(false) }
    var interaction by remember { mutableIntStateOf(0) }
    LaunchedEffect(controlsVisible, interaction, ended) {
        if (controlsVisible && !ended) {
            delay(3_500)
            controlsVisible = false
        }
    }

    ViewerDialog(
        onClose = onClose,
        onTap = { controlsVisible = !controlsVisible },
        onDoubleTap = { fill = !fill; interaction++ },
        picture = {
            LiveVideoFrameView(
                messageID = messageID,
                contentScale = if (fill) ContentScale.Crop else ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
            )
        }
    ) {
        if ((info?.frozen == true || info?.reconnecting == true) && !ended) {
            PicturePill(
                modifier = Modifier.align(Alignment.Center),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 9.dp)
            ) {
                CircularProgressIndicator(color = ViewerContent, strokeWidth = 2.dp, modifier = Modifier.size(14.dp))
                Spacer(Modifier.width(8.dp))
                Text(
                    text = stringResource(
                        if (info.reconnecting) R.string.video_reconnecting else R.string.video_weak_signal_reconnecting
                    ),
                    style = MaterialTheme.typography.labelMedium,
                    color = ViewerContent
                )
            }
        }

        if (ended) {
            LiveEndedCard(senderNickname, onReplay, Modifier.align(Alignment.Center))
        }

        ViewerBar(
            visible = controlsVisible || ended,
            title = senderNickname,
            subtitle = info?.let { stringResource(R.string.video_live_rate, it.receivedKbps) },
            onClose = onClose
        ) {
            if (!ended) {
                PicturePill(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)) {
                    SignalBars(info)
                }
                LiveBadge(startedAtMs = info?.startedAtMs)
            }
        }

        FadingControls(
            visible = controlsVisible && info?.hasAudio == true && !ended,
            modifier = Modifier.align(Alignment.BottomEnd)
        ) {
            val isMuted = messageID in muted
            ViewerButton(
                icon = if (isMuted) PaperIcons.VolumeOff else PaperIcons.Volume,
                contentDescription = stringResource(if (isMuted) R.string.cd_unmute else R.string.cd_mute),
                onClick = {
                    manager.setMuted(messageID, !isMuted)
                    interaction++
                },
                modifier = Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
                    .padding(PaperSpacing.Screen)
            )
        }
    }
}

/** What a viewer sees once the stream they were watching is over. */
@Composable
private fun LiveEndedCard(senderNickname: String, onReplay: () -> Unit, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    PaperCard(
        modifier = modifier.padding(horizontal = 32.dp),
        contentPadding = PaddingValues(24.dp)
    ) {
        Text(
            text = stringResource(R.string.video_live_ended),
            style = PaperType.title,
            color = palette.ink,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = stringResource(R.string.video_live_ended_by, senderNickname),
            style = MaterialTheme.typography.bodyMedium,
            color = palette.inkMuted,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
        Spacer(Modifier.height(20.dp))
        PaperButton(
            text = stringResource(R.string.video_watch_replay),
            onClick = onReplay,
            leadingIcon = PaperIcons.RotateCcw,
            modifier = Modifier.align(Alignment.CenterHorizontally)
        )
    }
}

/** The full-screen darkroom both viewers share: the picture on black, put away by pulling it. */
@Composable
internal fun ViewerDialog(
    onClose: () -> Unit,
    onTap: () -> Unit,
    onDoubleTap: (() -> Unit)? = null,
    picture: @Composable () -> Unit,
    controls: @Composable BoxScope.() -> Unit
) {
    val latestTap by rememberUpdatedState(onTap)
    val latestDoubleTap by rememberUpdatedState(onDoubleTap)
    Dialog(
        onDismissRequest = onClose,
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnClickOutside = false
        )
    ) {
        ImmersiveDialogEffect()
        val pull = rememberPullToClose()
        Darkroom {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind { drawRect(pull.backdrop) }
                    .pointerInput(onDoubleTap != null) {
                        detectTapGestures(
                            onTap = { latestTap() },
                            onDoubleTap = if (latestDoubleTap != null) ({ latestDoubleTap?.invoke() }) else null
                        )
                    }
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .pullToClose(pull, onClose = onClose),
                    contentAlignment = Alignment.Center
                ) { picture() }
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = 1f - pull.leaving },
                    content = controls
                )
            }
        }
    }
}

/** Who sent the video, with its actions and the way out at the end, as in the photo viewer. */
@Composable
internal fun BoxScope.ViewerBar(
    visible: Boolean,
    title: String,
    subtitle: String?,
    onClose: () -> Unit,
    actions: @Composable RowScope.() -> Unit
) {
    FadingControls(visible = visible, modifier = Modifier.align(Alignment.TopCenter)) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(Brush.verticalGradient(listOf(PictureScrim, Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                .padding(horizontal = PaperSpacing.Screen, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = ViewerContent,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = PaperType.monoLabel,
                        color = ViewerContent.copy(alpha = 0.7f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            actions()
            ViewerButton(
                icon = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_close),
                onClick = onClose
            )
        }
    }
}

@Composable
internal fun FadingControls(visible: Boolean, modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    AnimatedVisibility(
        visible = visible,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
        modifier = modifier
    ) { content() }
}
