package com.bitchat.android.ui.media.capture

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.ui.media.Darkroom
import com.bitchat.android.ui.media.ViewerBackdrop
import com.bitchat.android.ui.media.ViewerContent
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlin.math.roundToInt

/** Everything the [MediaCaptureSheet] draws, from the tray at rest to the camera filling the screen. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaCaptureSurface(
    state: MediaCaptureState,
    motion: CaptureMotion,
    session: CameraSession,
    cameraProblem: CameraProblem?,
    recipient: String,
    liveUnavailableText: String,
    onGallery: () -> Unit,
    /** Null where files cannot be sent. */
    onFile: (() -> Unit)?
) {
    val density = LocalDensity.current
    val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
    val topInset = insets.getTop(density).toFloat()
    val bottomInset = insets.getBottom(density).toFloat()

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = motion.contentAlpha.value }
    ) {
        val widthPx = constraints.maxWidth.toFloat()
        val heightPx = constraints.maxHeight.toFloat()
        val geometry = remember(widthPx, heightPx, topInset, bottomInset, density) {
            CaptureLayout.compute(widthPx, heightPx, topInset, bottomInset, density, withFileRow = onFile != null)
        }
        val stageVisible by remember { derivedStateOf { motion.progress.value > 0.001f } }
        val trayVisible by remember { derivedStateOf { motion.progress.value < 0.999f } }

        CaptureScrim(motion = motion, expanded = state.expanded, onTap = state::dismiss)

        if (stageVisible) {
            AmbientBackdrop(
                session = session,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = motion.progress.value }
            )
            if (state.phase == CapturePhase.RUNNING && state.recordingLive) {
                Darkroom { RecordingGlow(frame = geometry.frame, cornerPx = geometry.frameCorner, weak = state.weakLink) }
            }
        }

        if (trayVisible) {
            TraySheet(
                geometry = geometry,
                heightPx = heightPx,
                sheetIn = motion.sheetIn,
                sheetDrag = motion.sheetDrag,
                progress = motion.progress,
                videoEnabled = state.videoEnabled,
                liveAvailable = state.liveAvailable,
                onGallery = onGallery,
                onFile = onFile,
                onVideo = state::openForVideo,
                onDismiss = state::dismiss
            )
        }

        CapturePicture(
            state = state,
            motion = motion,
            session = session,
            cameraProblem = cameraProblem,
            liveUnavailableText = liveUnavailableText,
            geometry = geometry,
            heightPx = heightPx,
            trayVisible = trayVisible
        )

        ClipCut(
            state = state,
            modifier = Modifier
                .offset { geometry.timeline.topLeft.round() }
                .size(with(density) { geometry.timeline.size.toDpSize() })
        )

        if (state.expanded) {
            Darkroom {
                StageChrome(
                    geometry = geometry,
                    heightPx = heightPx,
                    recipient = recipient,
                    topInset = topInset,
                    bottomInset = bottomInset,
                    mode = state.mode,
                    phase = state.phase,
                    hold = state.hold,
                    holdProgress = state.holdProgress,
                    videoEnabled = state.videoEnabled,
                    goesLive = state.videoEnabled && state.wantsLive && state.liveAvailable,
                    micOn = state.micOn,
                    captureHasAudio = state.captureHasAudio,
                    clipProgress = state.clipProgress,
                    flipTurns = state.flipTurns,
                    keepingDraft = state.keepingDraft,
                    hasCamera = cameraProblem == null,
                    onBack = state::onBack,
                    onMic = state::onMic,
                    onFlip = state::onFlip,
                    onGallery = onGallery,
                    onMode = state::switchMode,
                    onShutter = { state.onShutter(it, session) },
                    onHoldDrag = state::onHoldDrag,
                    onRetake = state::retake,
                    onKeep = state::keepDraft,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = ((motion.progress.value - 0.55f) / 0.45f).coerceIn(0f, 1f) }
                )
            }
        }
    }
}

/** The one every sheet has behind the tray, turning into the stage's black. */
@Composable
private fun CaptureScrim(motion: CaptureMotion, expanded: Boolean, onTap: () -> Unit) {
    val palette = LocalPaperPalette.current
    val scrim = palette.shadow.copy(alpha = if (palette.isDark) 0.6f else 0.32f)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val resting = scrim.copy(alpha = scrim.alpha * motion.sheetIn.value.coerceIn(0f, 1f))
                drawRect(lerpColor(resting, ViewerBackdrop, motion.progress.value.coerceIn(0f, 1f)))
            }
            .pointerInput(expanded) {
                if (!expanded) detectTapGestures { onTap() }
            }
    )
}

/** The viewfinder lives in one place and morphs between the tray tile and the stage frame. */
@Composable
private fun CapturePicture(
    state: MediaCaptureState,
    motion: CaptureMotion,
    session: CameraSession,
    cameraProblem: CameraProblem?,
    liveUnavailableText: String,
    geometry: CaptureLayout,
    heightPx: Float,
    trayVisible: Boolean
) {
    val palette = LocalPaperPalette.current
    val density = LocalDensity.current
    // Gives the timeline of a clip its room, where there is not enough.
    val clipRoom = animateFloatAsState(
        targetValue = if (state.draft is ClipDraft) 1f else 0f,
        animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
        label = "clipRoom"
    )
    val tileInteraction = remember { MutableInteractionSource() }
    val swipeThreshold = with(density) { 48.dp.toPx() }
    val cameraLabel = stringResource(R.string.attach_camera)
    val choosingVideo = state.phase == CapturePhase.IDLE && state.mode == CameraMode.VIDEO &&
        state.videoEnabled && state.draft == null
    Box(
        modifier = Modifier
            .tileToFrame(motion, geometry, clipRoom, heightPx)
            .background(ViewerBackdrop)
            .then(
                if (!state.expanded) {
                    Modifier
                        .clickable(interactionSource = tileInteraction, indication = null, role = Role.Button) {
                            state.openCamera()
                        }
                        .semantics { contentDescription = cameraLabel }
                } else if (state.phase == CapturePhase.IDLE && state.videoEnabled) {
                    Modifier.swipeBetweenModes(state.mode, swipeThreshold, state::switchMode)
                } else {
                    Modifier
                }
            )
    ) {
        Viewfinder(session = session, cameraGranted = state.cameraGranted, flipTurns = state.flipTurns)

        DraftReview(state)

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val a = motion.flash.value
                    if (a > 0f) drawRect(ViewerContent.copy(alpha = a))
                }
        )

        // Tile chrome, fading out as the tile grows.
        if (trayVisible) {
            TileLabel(
                showsCamera = cameraProblem == null,
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = (1f - motion.progress.value * 4f).coerceIn(0f, 1f) }
                    // Edged like the cards beside it, or it has no shape until the first frame.
                    .then(
                        if (palette.useCardHairline) {
                            Modifier.border(1.dp, palette.hairline, PaperShapes.CardSmall)
                        } else {
                            Modifier
                        }
                    )
            )
        }

        if (state.expanded) {
            Darkroom {
                FrameOverlays(
                    phase = state.phase,
                    cameraProblem = cameraProblem,
                    recordingLive = state.recordingLive,
                    startedAt = state.startedAt,
                    weakLink = state.weakLink,
                    frameCorner = with(density) { geometry.frameCorner.toDp() },
                    showLiveSwitch = choosingVideo,
                    wantsLive = state.wantsLive,
                    showQuality = choosingVideo && state.wantsLive && state.liveAvailable,
                    quality = state.quality,
                    showClipReason = choosingVideo && state.wantsLive && !state.liveAvailable,
                    clipReason = liveUnavailableText,
                    processingLabel = state.processingLabel,
                    onWantsLive = state::switchLive,
                    onQuality = state::selectQuality,
                    onGrantCamera = state::requestCamera,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = ((motion.progress.value - 0.6f) / 0.4f).coerceIn(0f, 1f) }
                )
            }
        }
    }
}

/** The photo or clip just taken, over the viewfinder until the user keeps or retakes it. */
@Composable
private fun DraftReview(state: MediaCaptureState) {
    AnimatedVisibility(
        visible = state.draft != null,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 1.03f, animationSpec = tween(BitchatMotion.EMPHASIZED_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS))
    ) {
        // Kept through the exit, which would otherwise have nothing left to show.
        when (val shown = remember { state.draft }) {
            is PhotoDraft -> Image(
                bitmap = shown.bitmap,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop
            )
            is ClipDraft -> ClipReview(
                path = shown.path,
                trim = shown.trim,
                poster = shown.frames.firstOrNull(),
                modifier = Modifier.fillMaxSize()
            )
            null -> Unit
        }
    }
}

/** The timeline on which either end of the clip being looked at can be cut. */
@Composable
private fun ClipCut(state: MediaCaptureState, modifier: Modifier) {
    AnimatedVisibility(
        visible = state.draft is ClipDraft,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
        modifier = modifier
    ) {
        // Kept through the exit, as the clip above it.
        val clip = remember { state.draft as? ClipDraft }
        if (clip != null) {
            ClipTimeline(
                trim = clip.trim,
                frames = clip.frames,
                enabled = !state.keepingDraft,
                onLimit = state::onTrimLimit,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/** Places and clips the picture somewhere between the tray tile and the stage frame. */
private fun Modifier.tileToFrame(
    motion: CaptureMotion,
    geometry: CaptureLayout,
    clipRoom: State<Float>,
    heightPx: Float
): Modifier = this
    .layout { measurable, constraints ->
        val p = motion.progress.value
        val sheetTop = heightPx - geometry.sheetHeight +
            (1f - motion.sheetIn.value) * geometry.sheetHeight + motion.sheetDrag.value
        val stage = lerp(geometry.frame, geometry.clipFrame, clipRoom.value)
        val target = lerp(geometry.tileInSheet.translate(0f, sheetTop), stage, p)
        val placeable = measurable.measure(
            Constraints.fixed(
                target.width.roundToInt().coerceAtLeast(1),
                target.height.roundToInt().coerceAtLeast(1)
            )
        )
        layout(constraints.maxWidth, constraints.maxHeight) {
            placeable.place(target.left.roundToInt(), target.top.roundToInt())
        }
    }
    .graphicsLayer {
        val p = motion.progress.value
        shape = RoundedCornerShape(CornerSize(geometry.tileCorner + (geometry.frameCorner - geometry.tileCorner) * p))
        clip = true
    }

private fun Modifier.swipeBetweenModes(mode: CameraMode, threshold: Float, onMode: (CameraMode) -> Unit): Modifier =
    pointerInput(mode) {
        var total = 0f
        detectHorizontalDragGestures(
            onDragStart = { total = 0f },
            onDragEnd = {
                if (total < -threshold) onMode(CameraMode.VIDEO)
                else if (total > threshold) onMode(CameraMode.PHOTO)
            }
        ) { change, dragAmount ->
            total += dragAmount
            change.consume()
        }
    }
