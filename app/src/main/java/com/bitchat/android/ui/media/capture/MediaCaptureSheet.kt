package com.bitchat.android.ui.media.capture

import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.bitchat.android.R
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.onboarding.CameraPermission
import com.bitchat.android.onboarding.MicrophonePermission
import com.bitchat.android.onboarding.rememberPermissionRequester
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.ui.media.VideoComposerActions
import com.bitchat.android.ui.theme.LocalPaperPalette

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
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val hostView = LocalView.current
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
    val isPublicMesh = peer == null && channel == null
    val activePublicStreamer = remember(context) {
        LiveVideoManager.getInstance(context).activePublicStreamer
    }.collectAsState()
    val publicLiveBlockedBy = { if (isPublicMesh) activePublicStreamer.value else null }

    val cameraPermission = rememberPermissionRequester(CameraPermission)
    val micOn = remember { mutableStateOf(false) }
    val micPermission = rememberPermissionRequester(MicrophonePermission) { micOn.value = it }
    val motion = remember { CaptureMotion(startInCamera) }
    val state = remember {
        MediaCaptureState(
            context = context,
            hostView = hostView,
            scope = scope,
            motion = motion,
            cameraPermission = cameraPermission,
            micPermission = micPermission,
            micOn = micOn,
            videoEnabled = videoEnabled,
            liveTarget = liveTarget,
            liveBlockedBy = publicLiveBlockedBy,
            startInCamera = startInCamera,
            onAttach = { latestOnAttach(peer, channel, it) },
            onStreamEnded = { path -> latestOnStreamEnded(peer, channel, path) },
            onClose = { latestOnClose() }
        )
    }
    val cameraGranted = state.cameraGranted

    // On unless the user mutes it, also when access was given in the system settings meanwhile.
    LaunchedEffect(micPermission.isGranted) { micOn.value = micPermission.isGranted }

    val session = rememberCameraSession(enabled = cameraGranted, useFrontCamera = state.useFrontCamera)
    SideEffect { session.ambientEnabled = state.expanded }
    DisposableEffect(session) {
        session.frameSink = state::offerFrame
        onDispose { session.frameSink = null }
    }

    LaunchedEffect(Unit) { motion.enter() }
    LaunchedEffect(state.expanded) { motion.expand(state.expanded) }
    LaunchedEffect(state.expanded, state.mode, cameraGranted) { state.askForPermissions() }
    LaunchedEffect(state.draft) { state.loadFrames() }
    LaunchedEffect(state.phase) { state.watchRecording() }
    DisposableEffect(Unit) {
        onDispose { state.onDisposed() }
    }

    val blockedBy = publicLiveBlockedBy()
    val liveUnavailableText = when {
        blockedBy != null -> stringResource(R.string.video_live_busy, blockedBy)
        isPublicMesh -> stringResource(R.string.video_live_nobody_nearby)
        else -> stringResource(R.string.video_live_not_in_chat)
    }
    val cameraProblem = state.cameraProblem(session)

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
        CaptureWindowEffect(immersive = state.expanded, lightBars = !palette.isDark)
        BackHandler(enabled = true) { state.onBack() }
        MediaCaptureSurface(
            state = state,
            motion = motion,
            session = session,
            cameraProblem = cameraProblem,
            recipient = shownRecipient,
            liveUnavailableText = liveUnavailableText,
            onGallery = { state.leaveFor { onPickFromGallery(videoEnabled) } },
            onFile = if (filesEnabled) ({ state.leaveFor(onPickFile) }) else null
        )
    }
}
