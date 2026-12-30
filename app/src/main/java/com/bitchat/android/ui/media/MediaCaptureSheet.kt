package com.bitchat.android.ui.media

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsIgnoringVisibility
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CornerSize
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.round
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.features.video.LiveVideoCapture
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.features.video.VideoTranscoder
import com.bitchat.android.onboarding.CameraPermission
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.ui.AttachmentKind
import com.bitchat.android.ui.ComposerAttachment
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val TAG = "MediaCaptureSheet"
private const val PHOTO_DRAFT_MAX_DIM = 1600

/**
 * Finishes what the user has already kept or streamed. Leaving the conversation meanwhile must not
 * drop a photo still being scaled or a recording still being written.
 */
private val CaptureDeliveryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/** What was just taken and is being looked at. It is the user's only once they keep it. */
private sealed interface CaptureDraft {
    val path: String
}

private class PhotoDraft(override val path: String, val bitmap: ImageBitmap) : CaptureDraft

private class ClipDraft(override val path: String, durationMs: Long) : CaptureDraft {
    val trim = ClipTrim(durationMs)
    val frames = mutableStateListOf<ImageBitmap>()
}

/**
 * The composer's attachment tray and camera in one surface.
 *
 * The tray shows a live camera tile beside Gallery and (when video is possible) Go live, and File
 * below them where files can be sent. Gallery and File leave to the phone's own pickers. Tapping
 * the tile grows it into a full camera without rebinding: tap the shutter for a photo, hold it to
 * record video, or switch to VIDEO. Video is recorded and goes nowhere, unless the user turned the
 * live broadcast on or came by way of Go live; then it streams to the conversation while a live path
 * exists. The lens can be flipped at any time, including mid-recording.
 *
 * A photo or clip is looked at first, a clip can be cut, and then it waits above the message field,
 * like what comes from the gallery. Only a live stream goes out by itself, as its viewers have seen
 * it already.
 *
 * Whatever is captured goes to the conversation the sheet was opened in, even when another one is on
 * screen by the time it is ready. The tray is paper; the camera is a [Darkroom] in every theme.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MediaCaptureSheet(
    openedForPeer: String?,
    openedForChannel: String?,
    /** Says who gets what is captured, as in "To Alice". */
    recipient: String,
    videoActions: VideoComposerActions?,
    canSendFiles: Boolean,
    startInCamera: Boolean,
    /** Gets a photo or clip the user keeps. */
    onAttach: (peer: String?, channel: String?, ComposerAttachment) -> Unit,
    /** Gets the recording of a live stream once it is over. */
    onStreamEnded: (peer: String?, channel: String?, path: String) -> Unit,
    onPickFromGallery: (withVideos: Boolean) -> Unit,
    onPickFile: () -> Unit,
    onClose: () -> Unit,
    captureFactory: (File, LiveVideoTarget?, LiveVideoQuality, Boolean) -> LiveVideoCapture =
        { dir, target, quality, audioEnabled -> LiveVideoCapture(dir, target, quality, audioEnabled) }
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val latestOnClose by rememberUpdatedState(onClose)
    val latestOnAttach by rememberUpdatedState(onAttach)
    val latestOnStreamEnded by rememberUpdatedState(onStreamEnded)

    val peer = remember { openedForPeer }
    val channel = remember { openedForChannel }
    val shownRecipient = remember { recipient }
    val filesEnabled = remember { canSendFiles }
    val videoEnabled = remember { videoActions?.canSendVideo?.invoke(peer, channel) == true }
    val liveTarget = remember { videoActions?.createLiveTarget(peer, channel) }
    val activePublicStreamer by remember(context) {
        LiveVideoManager.getInstance(context).activePublicStreamer
    }.collectAsState()
    val publicLiveBlockedBy = if (peer == null && channel == null) activePublicStreamer else null
    val liveAvailable = liveTarget != null && publicLiveBlockedBy == null
    val openedFromTray = remember { !startInCamera }

    var expanded by remember { mutableStateOf(startInCamera) }
    var mode by remember { mutableStateOf(CameraMode.PHOTO) }
    var phase by remember { mutableStateOf(CapturePhase.IDLE) }
    var hold by remember { mutableStateOf(HoldState.NONE) }
    var holdProgress by remember { mutableFloatStateOf(0f) }
    var recordingLive by remember { mutableStateOf(false) }
    var recordingPreset by remember { mutableStateOf(LiveVideoQuality.LOW) }
    var stopWhenStarted by remember { mutableStateOf(false) }
    var quality by remember { mutableStateOf(LiveVideoQuality.LOW) }
    var wantsLive by remember { mutableStateOf(false) }
    val cameraPermission = rememberPermissionRequester(CameraPermission)
    var micOn by remember { mutableStateOf(false) }
    val micPermission = rememberPermissionRequester(MicrophonePermission) { micOn = it }
    val cameraGranted = cameraPermission.isGranted
    var captureHasAudio by remember { mutableStateOf(false) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var weakLink by remember { mutableStateOf(false) }
    var clipProgress by remember { mutableFloatStateOf(0f) }
    var draft by remember { mutableStateOf<CaptureDraft?>(null) }
    var keepingDraft by remember { mutableStateOf(false) }
    var processingLabel by remember { mutableStateOf(R.string.video_finishing) }
    var closing by remember { mutableStateOf(false) }
    var flipTurns by remember { mutableFloatStateOf(0f) }
    var askedForCamera by remember { mutableStateOf(false) }
    var askedForMic by remember { mutableStateOf(false) }
    val captureRef = remember { AtomicReference<LiveVideoCapture?>(null) }
    val startCanceled = remember { AtomicBoolean(false) }
    val draftRef = remember { AtomicReference<CaptureDraft?>(null) }
    val disposed = remember { AtomicBoolean(false) }
    val videoDir = remember { videoOutgoingDirectory(context) }
    val imageDir = remember { File(context.filesDir, "images/outgoing").apply { mkdirs() } }

    // On unless the user mutes it, also when access was given in the system settings meanwhile.
    LaunchedEffect(micPermission.isGranted) { micOn = micPermission.isGranted }

    val session = rememberCameraSession(enabled = cameraGranted, useFrontCamera = useFrontCamera)
    SideEffect { session.ambientEnabled = expanded }
    DisposableEffect(session) {
        session.frameSink = { image, rotation -> captureRef.get()?.offerFrame(image, rotation) }
        onDispose { session.frameSink = null }
    }

    // Motion: the tray rises, the tile morphs into the stage, and the whole surface fades on close.
    val progress = remember { Animatable(if (startInCamera) 1f else 0f) }
    val sheetIn = remember { Animatable(0f) }
    val sheetDrag = remember { Animatable(0f) }
    val contentAlpha = remember { Animatable(if (startInCamera) 0f else 1f) }
    val flash = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (startInCamera) {
            contentAlpha.animateTo(1f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
        } else {
            sheetIn.animateTo(1f, spring(dampingRatio = 0.9f, stiffness = 520f))
        }
    }
    LaunchedEffect(expanded) {
        progress.animateTo(if (expanded) 1f else 0f, spring(dampingRatio = 0.86f, stiffness = 380f))
    }

    fun haptic(type: Int) {
        hostView.performHapticFeedback(type)
    }

    fun toast(res: Int) {
        Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
    }

    // Ask for the camera when the stage opens and for the microphone when video is chosen, once
    // each and one after the other, as Android shows a single dialog at a time. What the user has
    // turned off for good is asked for only by a tap, which leads to the system settings.
    LaunchedEffect(expanded, mode, cameraGranted) {
        if (!expanded) return@LaunchedEffect
        if (!cameraGranted) {
            if (!askedForCamera && !cameraPermission.isBlocked) {
                askedForCamera = true
                cameraPermission.request()
            }
        } else if (mode == CameraMode.VIDEO && !micPermission.isGranted &&
            !askedForMic && !micPermission.isBlocked
        ) {
            askedForMic = true
            micPermission.request()
        }
    }

    fun dismiss() {
        if (closing || disposed.get()) return
        closing = true
        if (!lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            phase = CapturePhase.IDLE
            latestOnClose()
            return
        }
        scope.launch {
            if (progress.value < 0.5f) {
                sheetIn.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
            } else {
                contentAlpha.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
            }
            if (!disposed.get()) latestOnClose()
        }
    }

    fun enterFinishing() {
        phase = CapturePhase.FINISHING
        processingLabel = R.string.video_finishing
        hold = HoldState.NONE
        holdProgress = 0f
        clipProgress = 0f
        weakLink = false
        stopWhenStarted = false
    }

    fun resetCaptureState() {
        phase = CapturePhase.IDLE
        hold = HoldState.NONE
        holdProgress = 0f
        clipProgress = 0f
        weakLink = false
        stopWhenStarted = false
        captureHasAudio = false
    }

    fun discardDraft() {
        draftRef.getAndSet(null)?.let { discarded -> Thread { File(discarded.path).delete() }.start() }
        draft = null
    }

    fun review(taken: CaptureDraft) {
        draftRef.set(taken)
        draft = taken
        phase = CapturePhase.REVIEW
    }

    fun finish(canceled: Boolean, suppressToasts: Boolean = false) {
        val capture = captureRef.getAndSet(null) ?: return
        val wasLive = recordingLive
        val tooShort = capture.elapsedMs() < LiveVideoCapture.MIN_VALID_DURATION_MS
        enterFinishing()
        CaptureDeliveryScope.launch {
            val file = withContext(Dispatchers.IO) { capture.stop(canceled) }
            captureHasAudio = false
            if (file == null) {
                if (!canceled && !suppressToasts && !disposed.get()) {
                    if (tooShort) toast(R.string.video_too_short) else if (!wasLive) toast(R.string.video_prepare_failed)
                }
                if (!disposed.get()) {
                    if (wasLive && !canceled && !tooShort) dismiss() else resetCaptureState()
                }
                return@launch
            }
            if (wasLive) {
                latestOnStreamEnded(peer, channel, file.absolutePath)
                dismiss()
                return@launch
            }
            // Clips are recorded to fit; re-encode the rare one that overshoots the budget. Clips are
            // renamed away from `video_<streamID>` so receivers never treat them as a live final.
            val clip = File(videoDir, "clip_${System.currentTimeMillis()}.mp4")
            val ready = if (file.length() <= LiveVideoLimits.MAX_VIDEO_FILE_BYTES) {
                if (file.renameTo(clip)) clip else file
            } else {
                phase = CapturePhase.PROCESSING
                processingLabel = R.string.video_preparing
                withContext(Dispatchers.IO) {
                    VideoTranscoder.transcode(context, Uri.fromFile(file), clip)?.file.also { file.delete() }
                }
            }
            when {
                ready == null -> {
                    toast(R.string.video_prepare_failed)
                    phase = CapturePhase.IDLE
                }
                // Nobody is left to look at it here, but above the field it is not lost.
                disposed.get() ->
                    latestOnAttach(peer, channel, ComposerAttachment(ready.absolutePath, AttachmentKind.Video))
                else -> {
                    val length = withContext(Dispatchers.IO) { readClipDurationMs(ready.absolutePath) }
                    when {
                        length == null -> {
                            ready.delete()
                            toast(R.string.video_prepare_failed)
                            phase = CapturePhase.IDLE
                        }
                        disposed.get() ->
                            latestOnAttach(peer, channel, ComposerAttachment(ready.absolutePath, AttachmentKind.Video))
                        else -> review(ClipDraft(ready.absolutePath, length))
                    }
                }
            }
        }
    }

    fun startVideo(holding: Boolean) {
        if (phase != CapturePhase.IDLE || !videoEnabled || !cameraGranted) return
        // In PHOTO the switch is out of sight, so what a held shutter records there stays private.
        val live = liveAvailable && wantsLive && mode == CameraMode.VIDEO
        val preset = if (live) quality else LiveVideoQuality.CLIP
        val audioEnabled = micOn && micPermission.isGranted
        // Its microphone would record a voice note that is still playing.
        VoiceNotePlayback.getInstance(context).pause()
        val capture = captureFactory(
            videoDir,
            if (live) liveTarget else null,
            preset,
            audioEnabled
        )
        startCanceled.set(false)
        recordingLive = live
        recordingPreset = preset
        captureHasAudio = audioEnabled
        hold = if (holding) HoldState.HOLDING else HoldState.NONE
        stopWhenStarted = false
        weakLink = false
        clipProgress = 0f
        phase = CapturePhase.STARTING
        haptic(HapticFeedbackConstants.LONG_PRESS)
        // Finish or cancel outside the composed scope so disposal never drops cleanup after start().
        CaptureDeliveryScope.launch {
            var published = false
            try {
                // Codec enumeration, MediaCodec configuration, and AudioRecord setup can block on
                // vendor media services, so keep initialization off the main thread.
                val started = withContext(Dispatchers.IO) {
                    if (disposed.get() || startCanceled.get()) {
                        null
                    } else {
                        val id = capture.start(isCanceled = { disposed.get() || startCanceled.get() })
                        if (id != null && (disposed.get() || startCanceled.get())) {
                            capture.stop(canceled = true)
                            null
                        } else {
                            id
                        }
                    }
                }
                if (started == null) {
                    if (!disposed.get() && !startCanceled.get()) {
                        toast(R.string.video_camera_failed)
                    }
                    return@launch
                }
                if (disposed.get() || startCanceled.get()) {
                    withContext(Dispatchers.IO) { capture.stop(canceled = true) }
                    return@launch
                }
                published = true
                captureRef.set(capture)
                startedAt = System.currentTimeMillis()
                phase = CapturePhase.RUNNING
                if (stopWhenStarted) finish(canceled = false)
            } finally {
                if (!published && !disposed.get() &&
                    (phase == CapturePhase.STARTING || phase == CapturePhase.FINISHING)
                ) {
                    resetCaptureState()
                }
            }
        }
    }

    fun takePhoto() {
        if (phase != CapturePhase.IDLE) return
        val stills = session.imageCapture
        if (stills == null) {
            toast(R.string.photo_capture_failed)
            return
        }
        phase = CapturePhase.CAPTURING_PHOTO
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
        scope.launch {
            flash.snapTo(0.85f)
            flash.animateTo(0f, tween(280, easing = FastOutSlowInEasing))
        }
        val mirror = useFrontCamera
        val main = ContextCompat.getMainExecutor(context)
        stills.takePicture(Dispatchers.IO.asExecutor(), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                val taken = try {
                    buildPhotoDraft(image, mirror, imageDir)
                } catch (e: Exception) {
                    Log.w(TAG, "Photo processing failed: ${e.message}")
                    null
                } finally {
                    image.close()
                }
                main.execute {
                    if (disposed.get()) {
                        taken?.let { File(it.path).delete() }
                        return@execute
                    }
                    if (taken == null) {
                        toast(R.string.photo_capture_failed)
                        phase = CapturePhase.IDLE
                    } else {
                        review(taken)
                    }
                }
            }

            override fun onError(exception: ImageCaptureException) {
                Log.w(TAG, "Photo capture failed: ${exception.message}")
                main.execute {
                    if (!disposed.get()) {
                        toast(R.string.photo_capture_failed)
                        phase = CapturePhase.IDLE
                    }
                }
            }
        })
    }

    fun keepDraft() {
        val kept = draft ?: return
        if (phase != CapturePhase.REVIEW || keepingDraft || closing) return
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
        // The user's from here on, so closing the sheet no longer discards it.
        draftRef.set(null)
        if (kept is ClipDraft) {
            kept.trim.pause()
            if (kept.trim.isWhole) {
                latestOnAttach(peer, channel, ComposerAttachment(kept.path, AttachmentKind.Video))
                dismiss()
                return
            }
            keepingDraft = true
            CaptureDeliveryScope.launch {
                val cut = withContext(Dispatchers.IO) {
                    val out = File(videoDir, "clip_${System.currentTimeMillis()}.mp4")
                    VideoTranscoder.trim(context, File(kept.path), out, kept.trim.startMs, kept.trim.endMs)
                }
                if (cut != null || disposed.get()) File(kept.path).delete()
                if (cut == null) {
                    toast(R.string.video_prepare_failed)
                    // Still there to be cut another way, or kept as it is.
                    if (!disposed.get()) draftRef.set(kept)
                    keepingDraft = false
                    return@launch
                }
                latestOnAttach(peer, channel, ComposerAttachment(cut.absolutePath, AttachmentKind.Video))
                dismiss()
            }
            return
        }
        keepingDraft = true
        CaptureDeliveryScope.launch {
            val out = withContext(Dispatchers.IO) {
                ImageUtils.downscalePathAndSaveToAppFiles(context, kept.path).also { File(kept.path).delete() }
            }
            if (out.isNullOrBlank()) {
                toast(R.string.photo_capture_failed)
                draft = null
                keepingDraft = false
                phase = CapturePhase.IDLE
                return@launch
            }
            latestOnAttach(peer, channel, ComposerAttachment(out, AttachmentKind.Photo))
            dismiss()
        }
    }

    // What is picked waits above the message field, so the sheet makes way for it.
    fun leaveFor(picker: () -> Unit) {
        if (phase != CapturePhase.IDLE || closing) return
        picker()
        dismiss()
    }

    fun openGallery() = leaveFor { onPickFromGallery(videoEnabled) }

    fun openFiles() = leaveFor(onPickFile)

    fun switchMode(target: CameraMode) {
        if (phase != CapturePhase.IDLE || target == mode) return
        if (target == CameraMode.VIDEO && !videoEnabled) return
        mode = target
        haptic(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun stopVideo(canceled: Boolean = false) {
        if (phase == CapturePhase.STARTING) {
            if (stopWhenStarted) return
            stopWhenStarted = true
        } else {
            finish(canceled)
        }
        haptic(HapticFeedbackConstants.LONG_PRESS)
    }

    fun onShutter(gesture: ShutterGesture) {
        when (resolveShutterAction(mode, phase, hold, gesture, videoEnabled)) {
            ShutterAction.TAKE_PHOTO -> takePhoto()
            ShutterAction.START_VIDEO -> startVideo(holding = false)
            ShutterAction.START_HOLD -> startVideo(holding = true)
            ShutterAction.STOP_VIDEO -> stopVideo()
            ShutterAction.LOCK -> {
                hold = HoldState.LOCKED
                holdProgress = 0f
                haptic(HapticFeedbackConstants.CONTEXT_CLICK)
            }
            ShutterAction.NONE -> Unit
        }
    }

    fun onMic() {
        val canToggle = phase == CapturePhase.IDLE || (phase == CapturePhase.RUNNING && captureHasAudio)
        if (!canToggle) return
        if (!micPermission.isGranted) {
            micPermission.request()
        } else {
            micOn = !micOn
            captureRef.get()?.setMuted(!micOn)
            haptic(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }

    fun onFlip() {
        if (phase == CapturePhase.CAPTURING_PHOTO || phase == CapturePhase.REVIEW || hold == HoldState.HOLDING) return
        useFrontCamera = !useFrontCamera
        flipTurns += 1f
        haptic(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun onBack() {
        if (closing) return
        when (phase) {
            CapturePhase.REVIEW -> if (!keepingDraft && !closing) {
                discardDraft()
                phase = CapturePhase.IDLE
            }
            // Ending a live stream keeps what viewers received; an unfinished clip is discarded.
            CapturePhase.RUNNING -> stopVideo(canceled = !recordingLive)
            CapturePhase.IDLE -> if (expanded && openedFromTray) expanded = false else dismiss()
            else -> Unit
        }
    }

    LaunchedEffect(draft) {
        val clip = draft as? ClipDraft ?: return@LaunchedEffect
        loadClipFrames(clip.path, clip.trim.durationMs) { clip.frames += it }
    }

    // Live health, clip length limit and the clip progress ring while recording.
    LaunchedEffect(phase) {
        var lastSkipped = 0
        var lastSkipAt = 0L
        while (phase == CapturePhase.RUNNING) {
            val capture = captureRef.get() ?: break
            val stats = capture.stats()
            val now = SystemClock.elapsedRealtime()
            if (stats.congestionSkippedUnits > lastSkipped) {
                lastSkipped = stats.congestionSkippedUnits
                lastSkipAt = now
            }
            weakLink = recordingLive && (
                (lastSkipAt != 0L && now - lastSkipAt < 3_000L) ||
                    stats.videoBitrate < recordingPreset.videoBitrate / 2
                )
            if (!recordingLive) {
                val elapsed = capture.elapsedMs()
                clipProgress = (elapsed.toFloat() / LiveVideoLimits.MAX_CLIP_DURATION_MS).coerceIn(0f, 1f)
                if (elapsed >= LiveVideoLimits.MAX_CLIP_DURATION_MS) {
                    stopVideo()
                    break
                }
            }
            delay(100)
        }
    }

    fun interruptCapture() {
        if (phase == CapturePhase.STARTING && startCanceled.compareAndSet(false, true)) {
            enterFinishing()
        }
        finish(canceled = !recordingLive, suppressToasts = true)
    }

    // Stop active or starting capture when CameraX stops on backgrounding or screen lock.
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) interruptCapture()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            startCanceled.set(true)
            // Leaving ends an active live stream (viewers already received it), but discards an
            // unfinished clip or photo so disposal never sends unconfirmed media.
            captureRef.getAndSet(null)?.let { capture ->
                val wasLive = recordingLive
                val sendStream = latestOnStreamEnded
                CaptureDeliveryScope.launch {
                    val file = withContext(Dispatchers.IO) { capture.stop(canceled = !wasLive) }
                    if (file != null && wasLive) {
                        sendStream(peer, channel, file.absolutePath)
                    }
                }
            }
            draftRef.getAndSet(null)?.let { left -> Thread { File(left.path).delete() }.start() }
        }
    }

    val liveUnavailableText = when {
        publicLiveBlockedBy != null -> stringResource(R.string.video_live_busy, publicLiveBlockedBy)
        peer == null && channel == null -> stringResource(R.string.video_live_nobody_nearby)
        else -> stringResource(R.string.video_live_not_in_chat)
    }
    val cameraProblem = when {
        session.isUnavailable -> CameraProblem.UNAVAILABLE
        cameraGranted -> null
        cameraPermission.isBlocked -> CameraProblem.BLOCKED
        else -> CameraProblem.NOT_ALLOWED
    }

    Dialog(
        onDismissRequest = {},
        properties = DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
            dismissOnBackPress = false,
            dismissOnClickOutside = false
        )
    ) {
        val palette = LocalPaperPalette.current
        CaptureWindowEffect(immersive = expanded, lightBars = !palette.isDark)
        BackHandler(enabled = true) { onBack() }
        val density = LocalDensity.current
        val insets = WindowInsets.systemBarsIgnoringVisibility.union(WindowInsets.displayCutout)
        val topInset = insets.getTop(density).toFloat()
        val bottomInset = insets.getBottom(density).toFloat()

        BoxWithConstraints(
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer { alpha = contentAlpha.value }
        ) {
            val widthPx = constraints.maxWidth.toFloat()
            val heightPx = constraints.maxHeight.toFloat()
            val geometry = remember(widthPx, heightPx, topInset, bottomInset, density) {
                CaptureLayout.compute(widthPx, heightPx, topInset, bottomInset, density, withFileRow = filesEnabled)
            }
            val stageVisible by remember { derivedStateOf { progress.value > 0.001f } }
            val trayVisible by remember { derivedStateOf { progress.value < 0.999f } }
            val recordingNow = phase == CapturePhase.RUNNING
            val choosingVideo = phase == CapturePhase.IDLE && mode == CameraMode.VIDEO && videoEnabled && draft == null

            // Scrim: the one every sheet has behind the tray, turning into the stage's black.
            val scrim = palette.shadow.copy(alpha = if (palette.isDark) 0.6f else 0.32f)
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .drawBehind {
                        val resting = scrim.copy(alpha = scrim.alpha * sheetIn.value.coerceIn(0f, 1f))
                        drawRect(lerpColor(resting, ViewerBackdrop, progress.value.coerceIn(0f, 1f)))
                    }
                    .pointerInput(expanded) {
                        if (!expanded) detectTapGestures { dismiss() }
                    }
            )

            if (stageVisible) {
                AmbientBackdrop(
                    session = session,
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = progress.value }
                )
                if (recordingNow && recordingLive) {
                    Darkroom { RecordingGlow(frame = geometry.frame, cornerPx = geometry.frameCorner, weak = weakLink) }
                }
            }

            if (trayVisible) {
                TraySheet(
                    geometry = geometry,
                    heightPx = heightPx,
                    sheetIn = sheetIn,
                    sheetDrag = sheetDrag,
                    progress = progress,
                    videoEnabled = videoEnabled,
                    liveAvailable = liveAvailable,
                    onGallery = ::openGallery,
                    onFile = if (filesEnabled) ::openFiles else null,
                    onVideo = {
                        mode = CameraMode.VIDEO
                        wantsLive = liveAvailable
                        expanded = true
                    },
                    onDismiss = ::dismiss
                )
            }

            // Gives the timeline of a clip its room, where there is not enough.
            val clipRoom by animateFloatAsState(
                targetValue = if (draft is ClipDraft) 1f else 0f,
                animationSpec = tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing),
                label = "clipRoom"
            )

            // The viewfinder lives in one place and morphs between the tray tile and the stage frame.
            val tileInteraction = remember { MutableInteractionSource() }
            val swipeThreshold = with(density) { 48.dp.toPx() }
            val cameraLabel = stringResource(R.string.attach_camera)
            Box(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val p = progress.value
                        val sheetTop = heightPx - geometry.sheetHeight +
                            (1f - sheetIn.value) * geometry.sheetHeight + sheetDrag.value
                        val stage = lerp(geometry.frame, geometry.clipFrame, clipRoom)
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
                        val p = progress.value
                        shape = RoundedCornerShape(CornerSize(geometry.tileCorner + (geometry.frameCorner - geometry.tileCorner) * p))
                        clip = true
                    }
                    .background(ViewerBackdrop)
                    .then(
                        if (!expanded) {
                            Modifier
                                .clickable(interactionSource = tileInteraction, indication = null, role = Role.Button) {
                                    mode = CameraMode.PHOTO
                                    wantsLive = false
                                    expanded = true
                                }
                                .semantics { contentDescription = cameraLabel }
                        } else if (phase == CapturePhase.IDLE && videoEnabled) {
                            Modifier.pointerInput(mode) {
                                var total = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { total = 0f },
                                    onDragEnd = {
                                        if (total < -swipeThreshold) switchMode(CameraMode.VIDEO)
                                        else if (total > swipeThreshold) switchMode(CameraMode.PHOTO)
                                    }
                                ) { change, dragAmount ->
                                    total += dragAmount
                                    change.consume()
                                }
                            }
                        } else {
                            Modifier
                        }
                    )
            ) {
                Viewfinder(session = session, cameraGranted = cameraGranted, flipTurns = flipTurns)

                AnimatedVisibility(
                    visible = draft != null,
                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 1.03f, animationSpec = tween(BitchatMotion.EMPHASIZED_MS)),
                    exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                ) {
                    // Kept through the exit, which would otherwise have nothing left to show.
                    when (val shown = remember { draft }) {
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

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .drawBehind {
                            val a = flash.value
                            if (a > 0f) drawRect(ViewerContent.copy(alpha = a))
                        }
                )

                // Tile chrome, fading out as the tile grows.
                if (trayVisible) {
                    TileLabel(
                        showsCamera = cameraProblem == null,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = (1f - progress.value * 4f).coerceIn(0f, 1f) }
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

                if (expanded) {
                    Darkroom {
                        FrameOverlays(
                            phase = phase,
                            cameraProblem = cameraProblem,
                            recordingLive = recordingLive,
                            startedAt = startedAt,
                            weakLink = weakLink,
                            frameCorner = with(density) { geometry.frameCorner.toDp() },
                            showLiveSwitch = choosingVideo,
                            wantsLive = wantsLive,
                            showQuality = choosingVideo && wantsLive && liveAvailable,
                            quality = quality,
                            showClipReason = choosingVideo && wantsLive && !liveAvailable,
                            clipReason = liveUnavailableText,
                            processingLabel = processingLabel,
                            onWantsLive = {
                                if (phase == CapturePhase.IDLE) {
                                    wantsLive = it
                                    haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                                }
                            },
                            onQuality = {
                                if (phase == CapturePhase.IDLE && it != quality) {
                                    quality = it
                                    haptic(HapticFeedbackConstants.CONTEXT_CLICK)
                                }
                            },
                            onGrantCamera = cameraPermission::request,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = ((progress.value - 0.6f) / 0.4f).coerceIn(0f, 1f) }
                        )
                    }
                }
            }

            AnimatedVisibility(
                visible = draft is ClipDraft,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
                modifier = Modifier
                    .offset { geometry.timeline.topLeft.round() }
                    .size(with(density) { geometry.timeline.size.toDpSize() })
            ) {
                // Kept through the exit, as the clip above it.
                val clip = remember { draft as? ClipDraft }
                if (clip != null) {
                    ClipTimeline(
                        trim = clip.trim,
                        frames = clip.frames,
                        enabled = !keepingDraft,
                        onLimit = { haptic(HapticFeedbackConstants.CONTEXT_CLICK) },
                        modifier = Modifier.fillMaxSize()
                    )
                }
            }

            if (expanded) {
                Darkroom {
                    StageChrome(
                        geometry = geometry,
                        heightPx = heightPx,
                        recipient = shownRecipient,
                        topInset = topInset,
                        bottomInset = bottomInset,
                        mode = mode,
                        phase = phase,
                        hold = hold,
                        holdProgress = holdProgress,
                        videoEnabled = videoEnabled,
                        goesLive = videoEnabled && wantsLive && liveAvailable,
                        micOn = micOn,
                        captureHasAudio = captureHasAudio,
                        clipProgress = clipProgress,
                        flipTurns = flipTurns,
                        keepingDraft = keepingDraft,
                        hasCamera = cameraProblem == null,
                        onBack = ::onBack,
                        onMic = ::onMic,
                        onFlip = ::onFlip,
                        onGallery = ::openGallery,
                        onMode = ::switchMode,
                        onShutter = ::onShutter,
                        onHoldDrag = { holdProgress = it },
                        onRetake = {
                            if (!keepingDraft && !closing) {
                                discardDraft()
                                phase = CapturePhase.IDLE
                            }
                        },
                        onKeep = ::keepDraft,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = ((progress.value - 0.55f) / 0.45f).coerceIn(0f, 1f) }
                    )
                }
            }
        }
    }
}

// MARK: - Photo helpers

/** Uprights (and mirrors, for the selfie lens) a captured still and keeps a review-sized copy. */
private fun buildPhotoDraft(image: ImageProxy, mirror: Boolean, directory: File): PhotoDraft? {
    val source = image.toBitmap()
    val longest = max(source.width, source.height).toFloat()
    val scale = min(1f, PHOTO_DRAFT_MAX_DIM / longest)
    val matrix = Matrix().apply {
        postRotate(image.imageInfo.rotationDegrees.toFloat())
        if (mirror) postScale(-1f, 1f)
        postScale(scale, scale)
    }
    val upright = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    if (upright !== source) source.recycle()
    val file = File(directory, "camera_${System.currentTimeMillis()}.jpg")
    FileOutputStream(file).use { upright.compress(Bitmap.CompressFormat.JPEG, 92, it) }
    return PhotoDraft(file.absolutePath, upright.asImageBitmap())
}
