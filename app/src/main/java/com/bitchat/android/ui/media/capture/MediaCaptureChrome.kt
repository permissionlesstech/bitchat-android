package com.bitchat.android.ui.media.capture

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.ui.media.ViewerBackdrop
import com.bitchat.android.ui.media.ViewerButton
import com.bitchat.android.ui.media.ViewerButtonSize
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.roundToInt

/** The gallery and the lens switch either side of the shutter. */
private val SideButtonSize = 52.dp

/** What is under the frame, the same before and after a picture is taken so that nothing jumps. */
private val ShutterRowHeight = 84.dp
private val ModeRowGap = 16.dp
private val ModeRowHeight = 48.dp

/** As wide as the shutter's ring. */
private val KeepButtonSize = 80.dp

@Composable
internal fun StageChrome(
    geometry: CaptureLayout,
    heightPx: Float,
    recipient: String,
    topInset: Float,
    bottomInset: Float,
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    holdProgress: Float,
    videoEnabled: Boolean,
    liveAvailable: Boolean,
    micOn: Boolean,
    captureHasAudio: Boolean,
    clipProgress: Float,
    flipTurns: Float,
    keepingDraft: Boolean,
    hasCamera: Boolean,
    onBack: () -> Unit,
    onMic: () -> Unit,
    onFlip: () -> Unit,
    onGallery: () -> Unit,
    onMode: (CameraMode) -> Unit,
    onShutter: (ShutterGesture) -> Unit,
    onHoldDrag: (Float) -> Unit,
    onRetake: () -> Unit,
    onKeep: () -> Unit,
    modifier: Modifier = Modifier
) {
    val density = LocalDensity.current
    val idle = phase == CapturePhase.IDLE
    val recording = phase == CapturePhase.RUNNING || phase == CapturePhase.STARTING
    val reviewing = phase == CapturePhase.REVIEW
    Box(modifier = modifier) {
        // Top bar: close on the left, who gets the picture in the middle, microphone on the right
        // for video. A live stream is seen at once, so its recipient stays in view.
        Box(
            modifier = Modifier
                .offset { IntOffset(0, topInset.roundToInt()) }
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp + ViewerButtonSize + 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = recipient,
                style = MaterialTheme.typography.titleSmall,
                color = ViewerContent,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier
                .offset { IntOffset(0, topInset.roundToInt()) }
                .fillMaxWidth()
                .height(60.dp)
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedVisibility(visible = idle || reviewing, enter = fadeIn(), exit = fadeOut()) {
                ViewerButton(icon = PaperIcons.Close, contentDescription = stringResource(R.string.cd_close), onClick = onBack)
            }
            Spacer(Modifier.weight(1f))
            val showMic = (idle && mode == CameraMode.VIDEO) || (recording && captureHasAudio)
            AnimatedVisibility(visible = showMic, enter = fadeIn(), exit = fadeOut()) {
                ViewerButton(
                    icon = if (micOn) PaperIcons.Mic else PaperIcons.MicOff,
                    contentDescription = stringResource(if (micOn) R.string.cd_mute else R.string.cd_unmute),
                    onClick = onMic,
                    tint = if (micOn) ViewerContent else LocalPaperPalette.current.accentRed
                )
            }
        }

        // Bottom band, between the frame and the bottom edge.
        val bandTop = geometry.frame.bottom
        val bandHeight = (heightPx - bottomInset - bandTop).coerceAtLeast(1f)
        Box(
            modifier = Modifier
                .offset { IntOffset(0, bandTop.roundToInt()) }
                .fillMaxWidth()
                .height(with(density) { bandHeight.toDp() }),
            contentAlignment = Alignment.Center
        ) {
            Crossfade(targetState = reviewing, animationSpec = tween(BitchatMotion.STANDARD_MS), label = "band") { review ->
                if (review) {
                    ReviewControls(keeping = keepingDraft, onRetake = onRetake, onKeep = onKeep)
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        ShutterRow(
                            mode = mode,
                            phase = phase,
                            hold = hold,
                            holdProgress = holdProgress,
                            liveLabel = if (videoEnabled && liveAvailable) stringResource(R.string.video_live_badge) else null,
                            clipProgress = clipProgress,
                            lockDistance = geometry.lockDistance,
                            flipTurns = flipTurns,
                            hasCamera = hasCamera,
                            onGallery = onGallery,
                            onFlip = onFlip,
                            onShutter = onShutter,
                            onHoldDrag = onHoldDrag
                        )
                        Spacer(Modifier.height(ModeRowGap))
                        Box(Modifier.height(ModeRowHeight), contentAlignment = Alignment.Center) {
                            androidx.compose.animation.AnimatedVisibility(
                                visible = idle && videoEnabled,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                            ) {
                                ModeSwitch(mode = mode, onMode = onMode)
                            }
                            // Modes cannot be switched while recording, which leaves room for this.
                            androidx.compose.animation.AnimatedVisibility(
                                visible = recording && hold == HoldState.HOLDING,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                            ) {
                                Text(
                                    text = stringResource(R.string.camera_hint_lock),
                                    color = ViewerContent.copy(alpha = 0.7f),
                                    style = MaterialTheme.typography.labelMedium,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    modifier = Modifier.padding(horizontal = 32.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShutterRow(
    mode: CameraMode,
    phase: CapturePhase,
    hold: HoldState,
    holdProgress: Float,
    liveLabel: String?,
    clipProgress: Float,
    lockDistance: Float,
    flipTurns: Float,
    hasCamera: Boolean,
    onGallery: () -> Unit,
    onFlip: () -> Unit,
    onShutter: (ShutterGesture) -> Unit,
    onHoldDrag: (Float) -> Unit
) {
    val idle = phase == CapturePhase.IDLE
    val recording = phase == CapturePhase.RUNNING || phase == CapturePhase.STARTING
    val holding = recording && hold == HoldState.HOLDING
    val clipArc by animateFloatAsState(clipProgress, tween(100, easing = LinearEasing), label = "clipArc")
    val flipRotation by animateFloatAsState(
        targetValue = flipTurns * 180f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS * 2, easing = FastOutSlowInEasing),
        label = "flipIcon"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(ShutterRowHeight)
            .padding(horizontal = 28.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Box(Modifier.size(SideButtonSize), contentAlignment = Alignment.Center) {
            androidx.compose.animation.AnimatedVisibility(
                visible = idle,
                enter = fadeIn() + scaleIn(initialScale = 0.8f),
                exit = fadeOut() + scaleOut(targetScale = 0.8f)
            ) {
                ViewerButton(
                    icon = PaperIcons.Image,
                    contentDescription = stringResource(R.string.media_tray_gallery),
                    onClick = onGallery,
                    size = SideButtonSize
                )
            }
        }
        CaptureShutter(
            mode = mode,
            phase = phase,
            hold = hold,
            liveLabel = liveLabel,
            clipProgress = if (recording) clipArc else 0f,
            lockDistancePx = lockDistance,
            contentDescription = stringResource(if (recording) R.string.cd_stop_recording else R.string.cd_shutter),
            onGesture = onShutter,
            onHoldDrag = onHoldDrag,
            hasCamera = hasCamera
        )
        Box(Modifier.size(SideButtonSize), contentAlignment = Alignment.Center) {
            Crossfade(targetState = holding, animationSpec = tween(BitchatMotion.STANDARD_MS), label = "rightSlot") { showLock ->
                if (showLock) {
                    HoldLockTarget(progress = holdProgress, locked = false) {
                        Icon(
                            PaperIcons.Lock,
                            contentDescription = stringResource(R.string.camera_hint_lock),
                            tint = if (holdProgress > 0.5f) ViewerBackdrop else ViewerContent,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                } else {
                    val canFlip = hasCamera && (phase == CapturePhase.IDLE || phase == CapturePhase.RUNNING)
                    ViewerButton(
                        icon = PaperIcons.SwitchCamera,
                        contentDescription = stringResource(R.string.cd_switch_camera),
                        onClick = onFlip,
                        enabled = canFlip,
                        size = SideButtonSize,
                        modifier = Modifier.graphicsLayer { rotationZ = flipRotation }
                    )
                }
            }
        }
    }
}

/** Photo or video: the same sliding switch as the stream's quality. */
@Composable
private fun ModeSwitch(mode: CameraMode, onMode: (CameraMode) -> Unit) {
    PaperSegmented(
        options = CameraMode.entries,
        selected = mode,
        onSelect = onMode,
        label = {
            stringResource(if (it == CameraMode.PHOTO) R.string.camera_mode_photo else R.string.video_mode_clip)
        },
        modifier = Modifier.width(208.dp)
    )
}

/** Keeps the check exactly where the shutter was, with the row of modes left empty below it. */
@Composable
private fun ReviewControls(keeping: Boolean, onRetake: () -> Unit, onKeep: () -> Unit) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = Modifier
            .padding(bottom = ModeRowGap + ModeRowHeight)
            .fillMaxWidth()
            .height(ShutterRowHeight)
            .padding(horizontal = PaperSpacing.Screen)
    ) {
        PaperButton(
            text = stringResource(R.string.cd_retake_photo),
            onClick = onRetake,
            style = PaperButtonStyle.Text,
            enabled = !keeping,
            leadingIcon = PaperIcons.RotateCcw,
            modifier = Modifier.align(Alignment.CenterStart)
        )
        Box(modifier = Modifier.align(Alignment.Center), contentAlignment = Alignment.Center) {
            PaperIconButton(
                // A check rather than the arrow: it goes above the field, where it can still be left out.
                icon = PaperIcons.Check,
                contentDescription = stringResource(R.string.cd_attach),
                onClick = onKeep,
                size = KeepButtonSize,
                iconSize = 32.dp,
                filled = true,
                enabled = !keeping,
                container = palette.action,
                tint = if (keeping) Color.Transparent else palette.onAction
            )
            if (keeping) {
                CircularProgressIndicator(color = palette.onAction, strokeWidth = 2.5.dp, modifier = Modifier.size(26.dp))
            }
        }
    }
}
