package com.bitchat.android.ui.composer

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import com.bitchat.android.core.ui.ComposerButtonInset
import com.bitchat.android.core.ui.ComposerMinHeight
import com.bitchat.android.core.ui.ComposerShape
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.composerOutline
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.ui.media.AttachmentPicker
import com.bitchat.android.ui.media.VideoComposerActions
import com.bitchat.android.ui.media.capture.MediaCaptureSheet
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.model.PeerIdentity

@Composable
internal fun MessageInput(
    value: TextFieldValue,
    onValueChange: (TextFieldValue) -> Unit,
    /** Each new non-null value focuses the field and raises the keyboard, as when a reply starts. */
    focusRequestKey: Any? = null,
    onSend: () -> Unit,
    onSendVoiceNote: (String?, String?, String) -> Unit,
    // Both get the chat the camera was opened in, which may no longer be this one.
    /** Gets the recording of a live stream once it is over. */
    onStreamEnded: (peerID: String?, channel: String?, path: String) -> Unit = { _, _, _ -> },
    /** Gets a photo or clip from the camera, to wait above the field. */
    onAttach: (peerID: String?, channel: String?, ComposerAttachment) -> Unit = { _, _, _ -> },
    selectedPrivatePeer: String?,
    currentChannel: String?,
    nickname: String,
    /** Shows the attach button and the microphone. One without the other is not on offer anywhere. */
    showMediaButtons: Boolean,
    attachmentPicker: AttachmentPicker,
    /** Says who gets what is attached, as in "To Alice". */
    attachmentRecipient: String,
    canSendFiles: Boolean = true,
    /** A photo, video or file waits above the field, so there is something to send without any text. */
    hasAttachment: Boolean = false,
    onProblem: (ComposerProblem) -> Unit = {},
    mentionPeerIdentities: Map<String, PeerIdentity> = emptyMap(),
    recorderFactory: ((String?, String?) -> VoiceRecorder)? = null,
    activePublicTalker: String? = null,
    videoActions: VideoComposerActions? = null,
    /** Who gets what is typed here, for the button at the start of the field. */
    reach: ComposerReach? = null,
    /** Offers the choice between the bridge and nearby only; null where there is none. */
    onNearbyOnlyChange: ((Boolean) -> Unit)? = null,
    /** Opens the walkie-talkie when the microphone is tapped; null where there is none. */
    onOpenWalkieTalkie: (() -> Unit)? = null,
    /** The person in this private chat is talking live, which lights up the microphone. */
    isPrivatePeerTalking: Boolean = false,
    modifier: Modifier = Modifier
) {
    // Null while closed; otherwise whether the capture sheet opens on the tray or straight in the camera.
    var captureStartsInCamera by remember { mutableStateOf<Boolean?>(null) }
    captureStartsInCamera?.let { startInCamera ->
        MediaCaptureSheet(
            openedForPeer = selectedPrivatePeer,
            openedForChannel = currentChannel,
            recipient = attachmentRecipient,
            videoActions = videoActions,
            canSendFiles = canSendFiles,
            startInCamera = startInCamera,
            onAttach = onAttach,
            onStreamEnded = onStreamEnded,
            onPickFromGallery = attachmentPicker.pickFromGallery,
            onPickFile = attachmentPicker.pickFile,
            onClose = { captureStartsInCamera = null }
        )
    }
    val isFocused = remember { mutableStateOf(false) }
    val canSend = value.text.isNotBlank() || hasAttachment
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    LaunchedEffect(focusRequestKey) {
        if (focusRequestKey != null) {
            runCatching { focusRequester.requestFocus() }
            keyboardController?.show()
        }
    }
    val recording = remember { ComposerRecordingState() }
    val holdHint = rememberHoldHint()
    val cancelSlide = recording.cancelSlide(LocalDensity.current)
    CancelTargetHaptics(isRecording = recording.isRecording, isOverCancel = cancelSlide.isOver)

    ComposerPill(
        isFocused = isFocused.value,
        isRecording = recording.isRecording,
        modifier = modifier.padding(horizontal = 12.dp, vertical = 10.dp)
    ) {
        val showReach = reach != null && !recording.isRecording
        val fieldStartPadding by animateDpAsState(
            targetValue = if (showReach) 6.dp else 18.dp,
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            label = "composerFieldStart",
        )
        ReachSlot(isVisible = showReach) {
            reach?.let {
                ComposerReachButton(
                    reach = it,
                    onNearbyOnlyChange = onNearbyOnlyChange,
                    modifier = Modifier.padding(start = ComposerButtonInset, bottom = ComposerButtonInset)
                )
            }
        }
        ComposerField(
            value = value,
            onValueChange = onValueChange,
            onSend = { if (canSend) onSend() },
            recording = recording,
            isOverCancel = cancelSlide.isOver,
            showsHoldHint = holdHint.isShown,
            publicTalker = activePublicTalker.takeIf { selectedPrivatePeer == null && currentChannel == null },
            mentionPeerIdentities = mentionPeerIdentities,
            focusRequester = focusRequester,
            onFocusChange = { isFocused.value = it },
            modifier = Modifier
                .weight(1f)
                .padding(
                    start = fieldStartPadding,
                    end = 4.dp,
                    top = 15.dp,
                    bottom = 15.dp
                )
        )

        val latestSelectedPeer = rememberUpdatedState(selectedPrivatePeer)
        val latestChannel = rememberUpdatedState(currentChannel)
        val latestOnSendVoiceNote = rememberUpdatedState(onSendVoiceNote)

        // Steps aside while recording, so the microphone is the only thing that can be
        // released, and while something is attached already. Stays beside typed text, which
        // can go out with a photo.
        SideActionSlot(isVisible = showMediaButtons && !recording.isRecording && !hasAttachment) {
            AttachButton(
                isOpen = captureStartsInCamera != null,
                enabled = !attachmentPicker.isPreparing,
                onOpenTray = { captureStartsInCamera = false },
                onOpenCamera = { captureStartsInCamera = true },
                modifier = Modifier.padding(bottom = ComposerButtonInset)
            )
        }

        SendOrRecordSwap(
            // Removing the microphone cancels its recording, so a photo that gets ready, or a
            // draft that is put back, has to wait until the finger lifts.
            action = when {
                canSend && !recording.isRecording -> ComposerAction.Send
                showMediaButtons -> ComposerAction.Microphone
                else -> ComposerAction.None
            },
            modifier = Modifier.padding(end = ComposerButtonInset, bottom = ComposerButtonInset)
        ) { action ->
            when (action) {
                ComposerAction.Send -> SendButton(
                    isAccented = latestSelectedPeer.value != null || latestChannel.value != null,
                    onSend = onSend
                )
                // No media in this context, so keep an inert send button rather than
                // leaving a hole where the action cluster should be.
                ComposerAction.None -> SendButton(isAccented = false, onSend = {}, enabled = false)
                ComposerAction.Microphone -> {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RecordingControls(
                            recording = recording,
                            cancelSlide = cancelSlide,
                            courtesyActive = if (selectedPrivatePeer != null) {
                                isPrivatePeerTalking
                            } else {
                                currentChannel == null && activePublicTalker != null
                            },
                            recorderFactory = recorderFactory?.let { factory ->
                                { factory(latestSelectedPeer.value, latestChannel.value) }
                            },
                            onOpenWalkieTalkie = onOpenWalkieTalkie,
                            onStart = { live ->
                                recording.start(latestSelectedPeer.value, latestChannel.value, live)
                                holdHint.hide()
                                // Keep existing focus to avoid IME collapse, but do not
                                // force-show the keyboard.
                                if (isFocused.value) {
                                    try { focusRequester.requestFocus() } catch (_: Exception) {}
                                }
                            },
                            onHoldNeeded = { holdHint.show() },
                            onProblem = onProblem,
                            onFinish = { path ->
                                val (peer, channel) = recording.startedFor
                                latestOnSendVoiceNote.value(peer, channel, path)
                            }
                        )
                    }
                }
            }
        }
    }
}

/** The pill. Field and action buttons are one visual object. */
@Composable
private fun ComposerPill(
    isFocused: Boolean,
    isRecording: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    val palette = LocalPaperPalette.current
    val outline = Modifier.composerOutline(isFocused = isFocused, isRecording = isRecording)
    Row(modifier = modifier, verticalAlignment = Alignment.Bottom) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = ComposerMinHeight)
                // The surface (and its shadow) sits outside the size animation: animateContentSize
                // clips to its bounds, which would square off the shadow's corners.
                .paperSurface(palette, ComposerShape, color = palette.composerSurface, elevation = PaperElevation.Floating)
                .then(outline)
                // Grow smoothly as the field wraps to more lines rather than jumping a line at
                // a time.
                .animateContentSize(
                    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                ),
            verticalAlignment = Alignment.Bottom,
            content = content
        )
    }
}

/** How long "Hold to record" stands in for the placeholder. */
private const val HoldHintMs = 2_500L

/** Explains a microphone that only listens to a hold, for a moment after it was tapped. */
@Stable
private class HoldHint {
    /** Counts the taps, so each one explains it again. */
    var taps by mutableIntStateOf(0)
        private set
    var isShown by mutableStateOf(false)
        private set

    fun show() {
        taps++
    }

    fun hide() {
        isShown = false
    }

    suspend fun showForAWhile() {
        isShown = true
        delay(HoldHintMs)
        isShown = false
    }
}

@Composable
private fun rememberHoldHint(): HoldHint {
    val hint = remember { HoldHint() }
    LaunchedEffect(hint.taps) {
        if (hint.taps > 0) hint.showForAWhile()
    }
    return hint
}
