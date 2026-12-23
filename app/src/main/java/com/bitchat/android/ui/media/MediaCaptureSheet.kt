package com.bitchat.android.ui.media

import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import android.view.HapticFeedbackConstants
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import com.bitchat.android.R
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.features.video.LiveVideoCapture
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.features.video.VideoTranscoder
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
 * Finishes what the user has already sent. Leaving the conversation meanwhile must not drop a photo
 * still being scaled or a clip still being written.
 */
private val CaptureDeliveryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

private class PhotoDraft(val path: String, val bitmap: ImageBitmap)

/**
 * The composer's attachment tray and camera in one surface.
 *
 * The tray shows a live camera tile beside Gallery and (when video is possible) Go live. Tapping
 * the tile grows it into a full camera without rebinding: tap the shutter for a photo (reviewed
 * before sending), hold it to record video, or switch to VIDEO. Video streams live to the
 * conversation when a live path exists and otherwise records a clip. The lens can be flipped at
 * any time, including mid-recording.
 *
 * Whatever is captured goes to the conversation the sheet was opened in, even when another one is on
 * screen by the time it is ready. The tray is paper; the camera is a [Darkroom] in every theme.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MediaCaptureSheet(
    openedForPeer: String?,
    openedForChannel: String?,
    videoActions: VideoComposerActions?,
    startInCamera: Boolean,
    onImageReady: (peer: String?, channel: String?, path: String) -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val hostView = LocalView.current
    val scope = rememberCoroutineScope()
    val latestOnClose by rememberUpdatedState(onClose)
    val latestOnImageReady by rememberUpdatedState(onImageReady)

    val peer = remember { openedForPeer }
    val channel = remember { openedForChannel }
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
    var micOn by remember { mutableStateOf(hasPermission(context, Manifest.permission.RECORD_AUDIO)) }
    var captureHasAudio by remember { mutableStateOf(false) }
    var useFrontCamera by remember { mutableStateOf(false) }
    var cameraGranted by remember { mutableStateOf(hasPermission(context, Manifest.permission.CAMERA)) }
    var startedAt by remember { mutableLongStateOf(0L) }
    var weakLink by remember { mutableStateOf(false) }
    var clipProgress by remember { mutableFloatStateOf(0f) }
    var photo by remember { mutableStateOf<PhotoDraft?>(null) }
    var sendingPhoto by remember { mutableStateOf(false) }
    var processingLabel by remember { mutableStateOf(R.string.video_finishing) }
    var closing by remember { mutableStateOf(false) }
    var flipTurns by remember { mutableFloatStateOf(0f) }
    val askedPermissions = remember { mutableSetOf<String>() }
    val captureRef = remember { AtomicReference<LiveVideoCapture?>(null) }
    val draftRef = remember { AtomicReference<PhotoDraft?>(null) }
    val disposed = remember { AtomicBoolean(false) }
    val videoDir = remember { File(context.filesDir, "videos/outgoing").apply { mkdirs() } }
    val imageDir = remember { File(context.filesDir, "images/outgoing").apply { mkdirs() } }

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

    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
        if (Manifest.permission.CAMERA in result) {
            cameraGranted = result[Manifest.permission.CAMERA] == true || hasPermission(context, Manifest.permission.CAMERA)
        }
        if (Manifest.permission.RECORD_AUDIO in result) {
            micOn = result[Manifest.permission.RECORD_AUDIO] == true || hasPermission(context, Manifest.permission.RECORD_AUDIO)
        }
    }
    // Ask for the camera when the stage opens and for the microphone when video is chosen, once each.
    LaunchedEffect(expanded, mode) {
        if (!expanded) return@LaunchedEffect
        val wanted = buildList {
            add(Manifest.permission.CAMERA)
            if (mode == CameraMode.VIDEO) add(Manifest.permission.RECORD_AUDIO)
        }
        val missing = wanted.filter { !hasPermission(context, it) && askedPermissions.add(it) }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray())
    }

    fun dismiss() {
        if (closing) return
        closing = true
        scope.launch {
            if (progress.value < 0.5f) {
                sheetIn.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
            } else {
                contentAlpha.animateTo(0f, tween(BitchatMotion.EMPHASIZED_MS, easing = FastOutSlowInEasing))
            }
            latestOnClose()
        }
    }

    fun discardDraft() {
        draftRef.getAndSet(null)?.let { draft -> Thread { File(draft.path).delete() }.start() }
        photo = null
    }

    fun finish(canceled: Boolean) {
        val capture = captureRef.getAndSet(null) ?: return
        val wasLive = recordingLive
        val tooShort = capture.elapsedMs() < LiveVideoCapture.MIN_VALID_DURATION_MS
        phase = CapturePhase.FINISHING
        processingLabel = R.string.video_finishing
        hold = HoldState.NONE
        holdProgress = 0f
        CaptureDeliveryScope.launch {
            val file = withContext(Dispatchers.IO) { capture.stop(canceled) }
            captureHasAudio = false
            if (file == null) {
                if (!canceled) {
                    if (tooShort) toast(R.string.video_too_short) else if (!wasLive) toast(R.string.video_prepare_failed)
                }
                phase = CapturePhase.IDLE
                return@launch
            }
            if (wasLive) {
                videoActions?.onLiveFinished(peer, channel, file.absolutePath)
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
                processingLabel = R.string.video_compressing
                withContext(Dispatchers.IO) {
                    VideoTranscoder.transcode(context, Uri.fromFile(file), clip)?.file.also { file.delete() }
                }
            }
            if (ready != null) {
                videoActions?.onVideoReady(peer, channel, ready.absolutePath)
                dismiss()
            } else {
                toast(R.string.video_prepare_failed)
                phase = CapturePhase.IDLE
            }
        }
    }

    fun startVideo(holding: Boolean) {
        if (phase != CapturePhase.IDLE || !videoEnabled || !cameraGranted) return
        val live = liveAvailable
        val preset = if (live) quality else LiveVideoQuality.CLIP
        val audioEnabled = micOn && hasPermission(context, Manifest.permission.RECORD_AUDIO)
        val capture = LiveVideoCapture(
            outputDirectory = videoDir,
            target = if (live) liveTarget else null,
            quality = preset,
            audioEnabled = audioEnabled
        )
        recordingLive = live
        recordingPreset = preset
        captureHasAudio = audioEnabled
        hold = if (holding) HoldState.HOLDING else HoldState.NONE
        stopWhenStarted = false
        weakLink = false
        clipProgress = 0f
        phase = CapturePhase.STARTING
        haptic(HapticFeedbackConstants.LONG_PRESS)
        scope.launch {
            // Codec enumeration, MediaCodec configuration, and AudioRecord setup can block on
            // vendor media services, so keep initialization off the main thread.
            val started = withContext(Dispatchers.IO) {
                val id = capture.start()
                if (id != null && disposed.get()) {
                    capture.stop(canceled = true)
                    null
                } else {
                    id
                }
            }
            if (started == null) {
                if (!disposed.get()) {
                    toast(R.string.video_camera_failed)
                    if (phase == CapturePhase.STARTING) {
                        phase = CapturePhase.IDLE
                        hold = HoldState.NONE
                        captureHasAudio = false
                    }
                }
                return@launch
            }
            if (disposed.get()) {
                Thread { capture.stop(canceled = true) }.start()
                return@launch
            }
            captureRef.set(capture)
            startedAt = System.currentTimeMillis()
            phase = CapturePhase.RUNNING
            if (stopWhenStarted) finish(canceled = false)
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
                val draft = try {
                    buildPhotoDraft(image, mirror, imageDir)
                } catch (e: Exception) {
                    Log.w(TAG, "Photo processing failed: ${e.message}")
                    null
                } finally {
                    image.close()
                }
                main.execute {
                    if (disposed.get()) {
                        draft?.let { File(it.path).delete() }
                        return@execute
                    }
                    if (draft == null) {
                        toast(R.string.photo_capture_failed)
                        phase = CapturePhase.IDLE
                    } else {
                        draftRef.set(draft)
                        photo = draft
                        phase = CapturePhase.REVIEW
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

    fun sendPhoto() {
        val draft = photo ?: return
        if (phase != CapturePhase.REVIEW || sendingPhoto) return
        sendingPhoto = true
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
        // Sent from here on, so closing the sheet no longer discards it.
        draftRef.set(null)
        CaptureDeliveryScope.launch {
            val out = withContext(Dispatchers.IO) {
                ImageUtils.downscalePathAndSaveToAppFiles(context, draft.path).also { File(draft.path).delete() }
            }
            if (out.isNullOrBlank()) {
                toast(R.string.photo_capture_failed)
                photo = null
                sendingPhoto = false
                phase = CapturePhase.IDLE
                return@launch
            }
            latestOnImageReady(peer, channel, out)
            dismiss()
        }
    }

    fun handlePicked(uri: Uri) {
        if (phase != CapturePhase.IDLE) return
        val type = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        expanded = true
        phase = CapturePhase.PROCESSING
        if (type.startsWith("video/")) {
            if (videoActions == null || !videoEnabled) {
                phase = CapturePhase.IDLE
                return
            }
            processingLabel = R.string.video_compressing
            CaptureDeliveryScope.launch {
                val out = File(videoDir, "clip_${System.currentTimeMillis()}.mp4")
                val result = withContext(Dispatchers.IO) { VideoTranscoder.transcode(context, uri, out) }
                if (result != null) {
                    if (result.trimmed) toast(R.string.video_trimmed)
                    videoActions.onVideoReady(peer, channel, result.file.absolutePath)
                    dismiss()
                } else {
                    toast(R.string.video_prepare_failed)
                    phase = CapturePhase.IDLE
                }
            }
        } else {
            processingLabel = R.string.video_finishing
            scope.launch {
                val draft = withContext(Dispatchers.IO) { decodePickedPhoto(context, uri) }
                if (disposed.get()) {
                    draft?.let { File(it.path).delete() }
                    return@launch
                }
                if (draft == null) {
                    toast(R.string.photo_capture_failed)
                    phase = CapturePhase.IDLE
                } else {
                    draftRef.set(draft)
                    photo = draft
                    phase = CapturePhase.REVIEW
                }
            }
        }
    }

    val galleryPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) handlePicked(uri)
    }

    fun openGallery() {
        if (phase != CapturePhase.IDLE || closing) return
        galleryPicker.launch(
            PickVisualMediaRequest(
                if (videoEnabled) ActivityResultContracts.PickVisualMedia.ImageAndVideo
                else ActivityResultContracts.PickVisualMedia.ImageOnly
            )
        )
    }

    fun switchMode(target: CameraMode) {
        if (phase != CapturePhase.IDLE || target == mode) return
        if (target == CameraMode.VIDEO && !videoEnabled) return
        mode = target
        haptic(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun onShutter(gesture: ShutterGesture) {
        when (resolveShutterAction(mode, phase, hold, gesture, videoEnabled)) {
            ShutterAction.TAKE_PHOTO -> takePhoto()
            ShutterAction.START_VIDEO -> startVideo(holding = false)
            ShutterAction.START_HOLD -> startVideo(holding = true)
            ShutterAction.STOP_VIDEO -> if (phase == CapturePhase.STARTING) stopWhenStarted = true else finish(canceled = false)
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
        if (!hasPermission(context, Manifest.permission.RECORD_AUDIO)) {
            permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        } else {
            micOn = !micOn
            captureRef.get()?.setMuted(!micOn)
        }
    }

    fun onFlip() {
        if (phase == CapturePhase.CAPTURING_PHOTO || phase == CapturePhase.REVIEW || hold == HoldState.HOLDING) return
        useFrontCamera = !useFrontCamera
        flipTurns += 1f
        haptic(HapticFeedbackConstants.CLOCK_TICK)
    }

    fun onBack() {
        if (closing) return
        when (phase) {
            CapturePhase.REVIEW -> if (!sendingPhoto) {
                discardDraft()
                phase = CapturePhase.IDLE
            }
            // Ending a live stream keeps what viewers received; an unfinished clip is discarded.
            CapturePhase.RUNNING -> finish(canceled = !recordingLive)
            CapturePhase.IDLE -> if (expanded && openedFromTray) expanded = false else dismiss()
            else -> Unit
        }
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
                    finish(canceled = false)
                    break
                }
            }
            delay(100)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            disposed.set(true)
            // Leaving ends an active live stream (viewers already received it), but discards an
            // unfinished clip or photo so disposal never sends unconfirmed media.
            captureRef.getAndSet(null)?.let { capture ->
                val wasLive = recordingLive
                val actions = videoActions
                Thread {
                    val file = capture.stop(canceled = !wasLive)
                    if (file != null && wasLive) actions?.onLiveFinished(peer, channel, file.absolutePath)
                }.start()
            }
            draftRef.getAndSet(null)?.let { draft -> Thread { File(draft.path).delete() }.start() }
        }
    }

    val liveUnavailableText = if (publicLiveBlockedBy != null) {
        stringResource(R.string.video_live_busy, publicLiveBlockedBy)
    } else {
        stringResource(R.string.video_live_unavailable)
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
                CaptureLayout.compute(widthPx, heightPx, topInset, bottomInset, density)
            }
            val stageVisible by remember { derivedStateOf { progress.value > 0.001f } }
            val trayVisible by remember { derivedStateOf { progress.value < 0.999f } }
            val recordingNow = phase == CapturePhase.RUNNING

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
                    onVideo = {
                        mode = CameraMode.VIDEO
                        expanded = true
                    },
                    onDismiss = ::dismiss
                )
            }

            // The viewfinder lives in one place and morphs between the tray tile and the stage frame.
            val tileInteraction = remember { MutableInteractionSource() }
            val swipeThreshold = with(density) { 48.dp.toPx() }
            val cameraLabel = stringResource(R.string.media_tray_camera)
            Box(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val p = progress.value
                        val sheetTop = heightPx - geometry.sheetHeight +
                            (1f - sheetIn.value) * geometry.sheetHeight + sheetDrag.value
                        val target = lerp(geometry.tileInSheet.translate(0f, sheetTop), geometry.frame, p)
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
                    visible = photo != null,
                    enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + scaleIn(initialScale = 1.03f, animationSpec = tween(BitchatMotion.EMPHASIZED_MS)),
                    exit = fadeOut(tween(BitchatMotion.QUICK_MS))
                ) {
                    val bitmap = remember { photo?.bitmap }
                    if (bitmap != null) {
                        Image(
                            bitmap = bitmap,
                            contentDescription = null,
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Crop
                        )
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
                        cameraGranted = cameraGranted,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { alpha = (1f - progress.value * 4f).coerceIn(0f, 1f) }
                    )
                }

                if (expanded) {
                    Darkroom {
                        FrameOverlays(
                            phase = phase,
                            cameraGranted = cameraGranted,
                            recordingLive = recordingLive,
                            startedAt = startedAt,
                            weakLink = weakLink,
                            frameCorner = with(density) { geometry.frameCorner.toDp() },
                            showQuality = phase == CapturePhase.IDLE && mode == CameraMode.VIDEO && liveAvailable && photo == null,
                            quality = quality,
                            processingLabel = processingLabel,
                            onQuality = {
                                if (phase == CapturePhase.IDLE && it != quality) {
                                    quality = it
                                    haptic(HapticFeedbackConstants.CLOCK_TICK)
                                }
                            },
                            onGrantCamera = { permissions.launch(arrayOf(Manifest.permission.CAMERA)) },
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer { alpha = ((progress.value - 0.6f) / 0.4f).coerceIn(0f, 1f) }
                        )
                    }
                }
            }

            if (expanded) {
                Darkroom {
                    StageChrome(
                        geometry = geometry,
                        heightPx = heightPx,
                        topInset = topInset,
                        bottomInset = bottomInset,
                        mode = mode,
                        phase = phase,
                        hold = hold,
                        holdProgress = holdProgress,
                        videoEnabled = videoEnabled,
                        liveAvailable = liveAvailable,
                        liveUnavailableText = liveUnavailableText,
                        quality = quality,
                        micOn = micOn,
                        captureHasAudio = captureHasAudio,
                        clipProgress = clipProgress,
                        flipTurns = flipTurns,
                        sendingPhoto = sendingPhoto,
                        onBack = ::onBack,
                        onMic = ::onMic,
                        onFlip = ::onFlip,
                        onGallery = ::openGallery,
                        onMode = ::switchMode,
                        onShutter = ::onShutter,
                        onHoldDrag = { holdProgress = it },
                        onRetake = {
                            if (!sendingPhoto) {
                                discardDraft()
                                phase = CapturePhase.IDLE
                            }
                        },
                        accentedSend = peer != null || channel != null,
                        onSendPhoto = ::sendPhoto,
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

private fun decodePickedPhoto(context: android.content.Context, uri: Uri): PhotoDraft? {
    val path = ImageUtils.downscaleAndSaveToAppFiles(context, uri, maxDim = PHOTO_DRAFT_MAX_DIM, quality = 92) ?: return null
    val bitmap = BitmapFactory.decodeFile(path)
    if (bitmap == null) {
        File(path).delete()
        return null
    }
    return PhotoDraft(path, bitmap.asImageBitmap())
}

private fun hasPermission(context: android.content.Context, permission: String): Boolean =
    ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
