package com.bitchat.android.ui.media.capture

import android.content.Context
import android.media.Image
import android.net.Uri
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.Toast
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.bitchat.android.R
import com.bitchat.android.features.media.ImageUtils
import com.bitchat.android.features.video.LiveVideoCapture
import com.bitchat.android.features.video.LiveVideoLimits
import com.bitchat.android.features.video.LiveVideoQuality
import com.bitchat.android.features.video.LiveVideoTarget
import com.bitchat.android.features.video.VideoTranscoder
import com.bitchat.android.onboarding.PermissionRequester
import com.bitchat.android.chat.AttachmentKind
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.ui.media.VoiceNotePlayback
import com.bitchat.android.ui.media.videoOutgoingDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Finishes what the user has already kept or streamed. Leaving the conversation meanwhile must not
 * drop a photo still being scaled or a recording still being written.
 */
private val CaptureDeliveryScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

/**
 * One opening of the [MediaCaptureSheet]: what the camera is doing, and what the user can make it
 * do. Lives as long as the sheet; what must outlive it runs in [CaptureDeliveryScope].
 */
@Stable
internal class MediaCaptureState(
    private val context: Context,
    private val hostView: View,
    private val scope: CoroutineScope,
    private val motion: CaptureMotion,
    private val cameraPermission: PermissionRequester,
    private val micPermission: PermissionRequester,
    micOn: MutableState<Boolean>,
    val videoEnabled: Boolean,
    private val liveTarget: LiveVideoTarget?,
    /** Whoever keeps a public stream from starting, null where several can run. */
    private val liveBlockedBy: () -> String?,
    startInCamera: Boolean,
    private val onAttach: (ComposerAttachment) -> Unit,
    private val onStreamEnded: (path: String) -> Unit,
    private val onClose: () -> Unit
) {
    var expanded by mutableStateOf(startInCamera)
        private set
    var mode by mutableStateOf(CameraMode.PHOTO)
        private set
    var phase by mutableStateOf(CapturePhase.IDLE)
        private set
    var hold by mutableStateOf(HoldState.NONE)
        private set
    var holdProgress by mutableFloatStateOf(0f)
        private set
    var recordingLive by mutableStateOf(false)
        private set
    private var recordingPreset by mutableStateOf(LiveVideoQuality.LOW)
    private var stopWhenStarted by mutableStateOf(false)
    var quality by mutableStateOf(LiveVideoQuality.LOW)
        private set
    var wantsLive by mutableStateOf(false)
        private set
    var micOn by micOn
        private set
    var captureHasAudio by mutableStateOf(false)
        private set
    var useFrontCamera by mutableStateOf(false)
        private set
    var startedAt by mutableLongStateOf(0L)
        private set
    var weakLink by mutableStateOf(false)
        private set
    var clipProgress by mutableFloatStateOf(0f)
        private set
    var draft by mutableStateOf<CaptureDraft?>(null)
        private set
    var keepingDraft by mutableStateOf(false)
        private set
    var processingLabel by mutableStateOf(R.string.video_finishing)
        private set
    private var closing by mutableStateOf(false)
    var flipTurns by mutableFloatStateOf(0f)
        private set
    private var askedForCamera by mutableStateOf(false)
    private var askedForMic by mutableStateOf(false)

    private val openedFromTray = !startInCamera
    private val captureRef = AtomicReference<LiveVideoCapture?>(null)
    private val draftRef = AtomicReference<CaptureDraft?>(null)
    private val disposed = AtomicBoolean(false)
    private val videoDir = videoOutgoingDirectory(context)
    private val imageDir = File(context.filesDir, "images/outgoing").apply { mkdirs() }

    val cameraGranted: Boolean get() = cameraPermission.isGranted
    val liveAvailable: Boolean get() = liveTarget != null && liveBlockedBy() == null

    fun cameraProblem(camera: CameraSession): CameraProblem? = when {
        camera.isUnavailable -> CameraProblem.UNAVAILABLE
        cameraGranted -> null
        cameraPermission.isBlocked -> CameraProblem.BLOCKED
        else -> CameraProblem.NOT_ALLOWED
    }

    fun offerFrame(image: Image, rotation: Int) {
        captureRef.get()?.offerFrame(image, rotation)
    }

    private fun haptic(type: Int) {
        hostView.performHapticFeedback(type)
    }

    private fun toast(res: Int) {
        Toast.makeText(context, res, Toast.LENGTH_SHORT).show()
    }

    /**
     * Asks for the camera when the stage opens and for the microphone when video is chosen, once
     * each and one after the other, as Android shows a single dialog at a time. What the user has
     * turned off for good is asked for only by a tap, which leads to the system settings.
     */
    fun askForPermissions() {
        if (!expanded) return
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

    fun requestCamera() = cameraPermission.request()

    /** From the tray's tile: a camera that keeps what it records to itself. */
    fun openCamera() {
        mode = CameraMode.PHOTO
        wantsLive = false
        expanded = true
    }

    /** From the tray's Go live, which asks for a stream where one is possible. */
    fun openForVideo() {
        mode = CameraMode.VIDEO
        wantsLive = liveAvailable
        expanded = true
    }

    fun dismiss() {
        if (closing) return
        closing = true
        scope.launch {
            motion.leave()
            onClose()
        }
    }

    private fun discardDraft() {
        draftRef.getAndSet(null)?.let { discarded -> Thread { File(discarded.path).delete() }.start() }
        draft = null
    }

    private fun review(taken: CaptureDraft) {
        draftRef.set(taken)
        draft = taken
        phase = CapturePhase.REVIEW
    }

    private fun finish(canceled: Boolean) {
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
                onStreamEnded(file.absolutePath)
                dismiss()
                return@launch
            }
            val ready = prepareClip(file)
            when {
                ready == null -> {
                    toast(R.string.video_prepare_failed)
                    phase = CapturePhase.IDLE
                }
                // Nobody is left to look at it here, but above the field it is not lost.
                disposed.get() -> onAttach(ComposerAttachment(ready.absolutePath, AttachmentKind.Video))
                else -> {
                    val length = withContext(Dispatchers.IO) { readClipDurationMs(ready.absolutePath) }
                    when {
                        length == null -> {
                            ready.delete()
                            toast(R.string.video_prepare_failed)
                            phase = CapturePhase.IDLE
                        }
                        disposed.get() -> onAttach(ComposerAttachment(ready.absolutePath, AttachmentKind.Video))
                        else -> review(ClipDraft(ready.absolutePath, length))
                    }
                }
            }
        }
    }

    /**
     * Clips are recorded to fit; re-encodes the rare one that overshoots the budget. Clips are
     * renamed away from `video_<streamID>` so receivers never treat them as a live final.
     */
    private suspend fun prepareClip(file: File): File? {
        val clip = File(videoDir, "clip_${System.currentTimeMillis()}.mp4")
        if (file.length() <= LiveVideoLimits.MAX_VIDEO_FILE_BYTES) {
            return if (file.renameTo(clip)) clip else file
        }
        phase = CapturePhase.PROCESSING
        processingLabel = R.string.video_preparing
        return withContext(Dispatchers.IO) {
            VideoTranscoder.transcode(context, Uri.fromFile(file), clip)?.file.also { file.delete() }
        }
    }

    private fun startVideo(holding: Boolean) {
        if (phase != CapturePhase.IDLE || !videoEnabled || !cameraGranted) return
        // In PHOTO the switch is out of sight, so what a held shutter records there stays private.
        val live = liveAvailable && wantsLive && mode == CameraMode.VIDEO
        val preset = if (live) quality else LiveVideoQuality.CLIP
        val audioEnabled = micOn && micPermission.isGranted
        // Its microphone would record a voice note that is still playing.
        VoiceNotePlayback.getInstance(context).pause()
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

    private fun takePhoto(camera: CameraSession) {
        if (phase != CapturePhase.IDLE) return
        val stills = camera.imageCapture
        if (stills == null) {
            toast(R.string.photo_capture_failed)
            return
        }
        phase = CapturePhase.CAPTURING_PHOTO
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
        scope.launch { motion.flashOnce() }
        stills.takePhotoDraft(context, mirror = useFrontCamera, directory = imageDir) { taken ->
            when {
                disposed.get() -> taken?.let { File(it.path).delete() }
                taken == null -> {
                    toast(R.string.photo_capture_failed)
                    phase = CapturePhase.IDLE
                }
                else -> review(taken)
            }
        }
    }

    fun keepDraft() {
        val kept = draft ?: return
        if (phase != CapturePhase.REVIEW || keepingDraft || closing) return
        haptic(HapticFeedbackConstants.VIRTUAL_KEY)
        // The user's from here on, so closing the sheet no longer discards it.
        draftRef.set(null)
        if (kept is ClipDraft) {
            keepClip(kept)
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
            onAttach(ComposerAttachment(out, AttachmentKind.Photo))
            dismiss()
        }
    }

    private fun keepClip(kept: ClipDraft) {
        kept.trim.pause()
        if (kept.trim.isWhole) {
            onAttach(ComposerAttachment(kept.path, AttachmentKind.Video))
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
            onAttach(ComposerAttachment(cut.absolutePath, AttachmentKind.Video))
            dismiss()
        }
    }

    /** Fills the timeline of the clip being looked at. */
    suspend fun loadFrames() {
        val clip = draft as? ClipDraft ?: return
        loadClipFrames(clip.path, clip.trim.durationMs) { clip.frames += it }
    }

    fun retake() {
        if (!keepingDraft && !closing) {
            discardDraft()
            phase = CapturePhase.IDLE
        }
    }

    /** What is picked waits above the message field, so the sheet makes way for it. */
    fun leaveFor(picker: () -> Unit) {
        if (phase != CapturePhase.IDLE || closing) return
        picker()
        dismiss()
    }

    fun switchMode(target: CameraMode) {
        if (phase != CapturePhase.IDLE || target == mode) return
        if (target == CameraMode.VIDEO && !videoEnabled) return
        mode = target
        haptic(HapticFeedbackConstants.CONTEXT_CLICK)
    }

    fun switchLive(on: Boolean) {
        if (phase == CapturePhase.IDLE) {
            wantsLive = on
            haptic(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }

    fun selectQuality(selected: LiveVideoQuality) {
        if (phase == CapturePhase.IDLE && selected != quality) {
            quality = selected
            haptic(HapticFeedbackConstants.CONTEXT_CLICK)
        }
    }

    /** An end of the clip was dragged as far as it goes. */
    fun onTrimLimit() = haptic(HapticFeedbackConstants.CONTEXT_CLICK)

    private fun stopVideo(canceled: Boolean = false) {
        if (phase == CapturePhase.STARTING) {
            if (stopWhenStarted) return
            stopWhenStarted = true
        } else {
            finish(canceled)
        }
        haptic(HapticFeedbackConstants.LONG_PRESS)
    }

    fun onShutter(gesture: ShutterGesture, camera: CameraSession) {
        when (resolveShutterAction(mode, phase, hold, gesture, videoEnabled)) {
            ShutterAction.TAKE_PHOTO -> takePhoto(camera)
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

    fun onHoldDrag(progress: Float) {
        holdProgress = progress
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
            CapturePhase.REVIEW -> retake()
            // Ending a live stream keeps what viewers received; an unfinished clip is discarded.
            CapturePhase.RUNNING -> stopVideo(canceled = !recordingLive)
            CapturePhase.IDLE -> if (expanded && openedFromTray) expanded = false else dismiss()
            else -> Unit
        }
    }

    /** Live health, clip length limit and the clip progress ring while recording. */
    suspend fun watchRecording() {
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

    /**
     * The sheet is gone. Leaving ends an active live stream (viewers already received it), but
     * discards an unfinished clip or photo so disposal never sends unconfirmed media.
     */
    fun onDisposed() {
        disposed.set(true)
        captureRef.getAndSet(null)?.let { capture ->
            val wasLive = recordingLive
            CaptureDeliveryScope.launch {
                val file = withContext(Dispatchers.IO) { capture.stop(canceled = !wasLive) }
                if (file != null && wasLive) {
                    onStreamEnded(file.absolutePath)
                }
            }
        }
        draftRef.getAndSet(null)?.let { left -> Thread { File(left.path).delete() }.start() }
    }
}
