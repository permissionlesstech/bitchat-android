package com.bitchat.android.ui.media.capture

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperHeroIcon
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.ui.media.PicturePill
import com.bitchat.android.ui.media.PictureScrim
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.media.formatVideoDuration
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.PaperType
import kotlinx.coroutines.delay

/** Why there is no picture, and what the button under it says if one can help. */
internal enum class CameraProblem(@StringRes val text: Int, @StringRes val remedy: Int?) {
    NOT_ALLOWED(R.string.video_camera_permission, R.string.video_grant_camera),
    BLOCKED(R.string.composer_camera_blocked, R.string.crew_open_settings),
    UNAVAILABLE(R.string.composer_camera_unavailable, null)
}

@Composable
internal fun FrameOverlays(
    phase: CapturePhase,
    cameraProblem: CameraProblem?,
    recordingLive: Boolean,
    startedAt: Long,
    weakLink: Boolean,
    frameCorner: Dp,
    showLiveSwitch: Boolean,
    wantsLive: Boolean,
    showQuality: Boolean,
    quality: LiveVideoQuality,
    showClipReason: Boolean,
    /** Why a video will be a clip rather than a stream. */
    clipReason: String,
    processingLabel: Int,
    onWantsLive: (Boolean) -> Unit,
    onQuality: (LiveVideoQuality) -> Unit,
    onGrantCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier) {
        val recording = phase == CapturePhase.RUNNING
        if (recording && recordingLive) {
            LiveBorder(weak = weakLink, corner = frameCorner)
        }
        AnimatedVisibility(
            visible = recording,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 0.9f),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(12.dp)
        ) {
            RecordingTimer(startedAt = startedAt, live = recordingLive, weak = weakLink)
        }

        if (cameraProblem != null) {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                PaperHeroIcon(icon = PaperIcons.Camera, tint = ViewerContent.copy(alpha = 0.7f))
                Spacer(Modifier.height(16.dp))
                Text(
                    text = stringResource(cameraProblem.text),
                    color = ViewerContent.copy(alpha = 0.85f),
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodyMedium
                )
                if (cameraProblem.remedy != null) {
                    Spacer(Modifier.height(16.dp))
                    PaperButton(text = stringResource(cameraProblem.remedy), onClick = onGrantCamera)
                }
            }
        }

        AnimatedVisibility(
            visible = showLiveSwitch,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 14.dp)
        ) {
            LiveSwitch(checked = wantsLive, onCheckedChange = onWantsLive)
        }

        AnimatedVisibility(
            visible = showQuality,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = AboveLiveSwitch)
        ) {
            PaperSegmented(
                options = LiveVideoQuality.entries.filter { it.isLivePreset },
                selected = quality,
                onSelect = onQuality,
                label = { stringResource(it.labelRes()) },
                modifier = Modifier.width(264.dp)
            )
        }

        // In the place of the quality, which only a stream has.
        AnimatedVisibility(
            visible = showClipReason,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(start = 14.dp, end = 14.dp, bottom = AboveLiveSwitch)
        ) {
            PicturePill(contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp)) {
                Text(
                    text = clipReason,
                    color = ViewerContent,
                    style = MaterialTheme.typography.labelMedium,
                    textAlign = TextAlign.Center
                )
            }
        }

        AnimatedVisibility(
            visible = phase == CapturePhase.FINISHING || phase == CapturePhase.PROCESSING,
            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 0.92f),
            exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + scaleOut(targetScale = 0.92f),
            modifier = Modifier.align(Alignment.Center)
        ) {
            PicturePill(contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp)) {
                CircularProgressIndicator(color = ViewerContent, strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(10.dp))
                Text(text = stringResource(processingLabel), color = ViewerContent, style = MaterialTheme.typography.labelLarge)
            }
        }
    }
}

private val AboveLiveSwitch = 14.dp + 48.dp + 10.dp

/** Off until the user asks for it: nothing goes out while a video is recorded unless this is on. */
@Composable
private fun LiveSwitch(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    val palette = LocalPaperPalette.current
    Row(
        modifier = Modifier
            .height(48.dp)
            .clip(PaperShapes.Pill)
            .background(PictureScrim)
            .toggleable(value = checked, role = Role.Switch, onValueChange = onCheckedChange)
            .padding(start = 18.dp, end = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = stringResource(R.string.video_live_broadcast),
            style = MaterialTheme.typography.labelLarge,
            color = ViewerContent
        )
        PaperSwitch(
            checked = checked,
            onCheckedChange = null,
            checkedColor = palette.accentRed,
            onCheckedColor = palette.onAccentRed
        )
    }
}

@Composable
private fun RecordingTimer(startedAt: Long, live: Boolean, weak: Boolean) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(startedAt) {
        while (true) {
            now = System.currentTimeMillis()
            delay(250)
        }
    }
    val breathing = rememberInfiniteTransition(label = "timerDot")
    val dotAlpha by breathing.animateFloat(
        initialValue = 1f,
        targetValue = 0.3f,
        animationSpec = infiniteRepeatable(tween(700, easing = LinearEasing), RepeatMode.Reverse),
        label = "timerDotAlpha"
    )
    val elapsed = (now - startedAt).coerceAtLeast(0L)
    val palette = LocalPaperPalette.current
    PicturePill(contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)) {
        PaperDot(color = palette.accentRed, size = 7.dp, modifier = Modifier.graphicsLayer { alpha = dotAlpha })
        Spacer(Modifier.width(7.dp))
        if (live) {
            Text(text = stringResource(R.string.video_live_badge), style = PaperType.monoSection, color = ViewerContent)
            Spacer(Modifier.width(6.dp))
        }
        val text = if (live) {
            formatVideoDuration(elapsed)
        } else {
            val remaining = (LiveVideoLimits.MAX_CLIP_DURATION_MS - elapsed).coerceAtLeast(0L)
            "${formatVideoDuration(elapsed)} · -${formatVideoDuration(remaining + 999)}"
        }
        Text(text = text, style = PaperType.monoValue, color = ViewerContent)
        AnimatedVisibility(visible = weak) {
            Text(
                text = " · " + stringResource(R.string.video_weak_signal),
                style = PaperType.monoValue,
                color = palette.accentOrange
            )
        }
    }
}

private fun LiveVideoQuality.labelRes(): Int = when (this) {
    LiveVideoQuality.LOW -> R.string.video_quality_low
    LiveVideoQuality.MEDIUM -> R.string.video_quality_medium
    LiveVideoQuality.HIGH -> R.string.video_quality_high
    LiveVideoQuality.CLIP -> R.string.video_mode_clip
}
