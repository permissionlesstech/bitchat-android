package com.bitchat.android.ui

import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.ui.media.AttachmentPicker
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay
import com.bitchat.android.chat.ComposerAttachment
import com.bitchat.android.features.cashu.CashuTokenDecoder
import com.bitchat.android.model.PeerIdentity

@Composable
fun MessageInput(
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
    videoActions: com.bitchat.android.ui.media.VideoComposerActions? = null,
    showBridgeScopeToggle: Boolean = false,
    bridgeNearbyOnly: Boolean = false,
    onBridgeNearbyOnlyChange: (Boolean) -> Unit = {},
    /** Opens the walkie-talkie when the microphone is tapped; null where there is none. */
    onOpenWalkieTalkie: (() -> Unit)? = null,
    /** The person in this private chat is talking live, which lights up the microphone. */
    isPrivatePeerTalking: Boolean = false,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    // Null while closed; otherwise whether the capture sheet opens on the tray or straight in the camera.
    var captureStartsInCamera by remember { mutableStateOf<Boolean?>(null) }
    captureStartsInCamera?.let { startInCamera ->
        com.bitchat.android.ui.media.MediaCaptureSheet(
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
    val colorScheme = MaterialTheme.colorScheme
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
    var isRecording by remember { mutableStateOf(false) }
    var isLiveRecording by remember { mutableStateOf(false) }
    var elapsedMs by remember { mutableStateOf(0L) }
    var amplitude by remember { mutableStateOf(0) }
    var isRecordingFull by remember { mutableStateOf(false) }
    // Counts the taps on a microphone that only listens to a hold, so each one explains it again.
    var holdHints by remember { mutableIntStateOf(0) }
    var showsHoldHint by remember { mutableStateOf(false) }
    LaunchedEffect(holdHints) {
        if (holdHints == 0) return@LaunchedEffect
        showsHoldHint = true
        delay(HoldHintMs)
        showsHoldHint = false
    }
    val cashuToken = remember(value.text) {
        CashuTokenDecoder.bareToken(value.text)
    }

    // Slide-to-cancel: while recording, the mic button streams the finger position (root
    // coords) up here; the cancel disc beside it reports its bounds. Approaching the disc
    // makes it lean toward the finger and blush red; only entering it activates cancel.
    var cancelBounds by remember { mutableStateOf<Rect?>(null) }
    var cancelFinger by remember { mutableStateOf<Offset?>(null) }
    val density = LocalDensity.current
    val cancelSlackPx = with(density) { 4.dp.toPx() }
    val cancelHover = cancelFinger != null &&
        cancelBounds?.inflate(cancelSlackPx)?.contains(cancelFinger!!) == true
    val cancelCenter = cancelBounds?.center
    val cancelProximity: Float
    val cancelPull: Offset
    val trackedFinger = cancelFinger
    if (trackedFinger != null && cancelCenter != null) {
        val toFinger = trackedFinger - cancelCenter
        val dist = toFinger.getDistance()
        val outer = with(density) { 36.dp.toPx() }
        val inner = with(density) { 18.dp.toPx() }
        cancelProximity = ((outer - dist) / (outer - inner)).coerceIn(0f, 1f)
        cancelPull = if (dist > 1f) {
            toFinger * (cancelProximity * with(density) { 12.dp.toPx() } / dist)
        } else Offset.Zero
    } else {
        cancelProximity = 0f
        cancelPull = Offset.Zero
    }
    // A firm, physical click each time the finger enters or leaves the cancel target.
    val view = LocalView.current
    var cancelHoverHapticState by remember { mutableStateOf(false) }
    LaunchedEffect(cancelHover, isRecording) {
        if (!isRecording) {
            cancelHoverHapticState = false
        } else if (cancelHover != cancelHoverHapticState) {
            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
            cancelHoverHapticState = cancelHover
        }
    }

    val outline = Modifier.composerOutline(isFocused = isFocused.value, isRecording = isRecording)
    Row(
        modifier = modifier.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        // MARK: - The pill. Field and action buttons are one visual object.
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
            verticalAlignment = Alignment.Bottom
        ) {
            // Slides away while recording rather than vanishing, so the field and its waveform
            // do not jump sideways under the user's thumb.
            val showBridgeToggle = showBridgeScopeToggle && !isRecording
            val fieldStartPadding by animateDpAsState(
                targetValue = if (showBridgeToggle) 6.dp else 18.dp,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                label = "composerFieldStart",
            )
            AnimatedVisibility(
                visible = showBridgeToggle,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandHorizontally(
                    tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    expandFrom = Alignment.Start,
                ),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkHorizontally(
                    tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    shrinkTowards = Alignment.Start,
                ),
            ) {
                BridgeScopeButton(
                    nearbyOnly = bridgeNearbyOnly,
                    onNearbyOnlyChange = onBridgeNearbyOnlyChange,
                    modifier = Modifier.padding(start = ComposerButtonInset, bottom = ComposerButtonInset)
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .padding(
                        start = fieldStartPadding,
                        end = 4.dp,
                        top = 15.dp,
                        bottom = 15.dp
                    )
            ) {
                // Always keep the text field mounted to retain focus and avoid IME collapse
                BasicTextField(
                    value = value,
                    onValueChange = onValueChange,
                    // Near-white, not terminal green: this is the one place in the app where the
                    // user is composing rather than reading, and green-on-black is tiring to
                    // type into.
                    textStyle = ComposerTextStyle.copy(
                        color = if (cashuToken == null) palette.ink else Color.Transparent,
                        textDirection = TextDirection.Content,
                    ),
                    cursorBrush = SolidColor(
                        if (isRecording || cashuToken != null) Color.Transparent else palette.action
                    ),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        if (canSend) onSend()
                    }),
                    singleLine = cashuToken != null,
                    // Cap the growth so a pasted wall of text cannot swallow the message list.
                    maxLines = 6,
                    visualTransformation = remember(
                        palette,
                        mentionPeerIdentities,
                    ) {
                        CombinedVisualTransformation(
                            listOf(
                                SlashCommandVisualTransformation(
                                    commandColor = palette.link,
                                    commandBackground = palette.sunken,
                                ),
                                MentionVisualTransformation(
                                    mentionPeerIdentities = mentionPeerIdentities,
                                    palette = palette,
                                ),
                            )
                        )
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .onFocusChanged { focusState ->
                            isFocused.value = focusState.isFocused
                        }
                )

                cashuToken?.let { token ->
                    CashuPaymentChip(
                        token = token,
                        onClick = { focusRequester.requestFocus() },
                        showActions = false,
                        onClear = { onValueChange(TextFieldValue("")) },
                    )
                }

                // Placeholder fades in when returning to empty (e.g. after sending), but hides
                // immediately as soon as text is present so it never overlaps typed characters.
                val placeholderAlpha by animateFloatAsState(
                    targetValue = if (value.text.isEmpty() && !isRecording) 1f else 0f,
                    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    label = "placeholderAlpha"
                )
                if (value.text.isEmpty() && placeholderAlpha > 0f) {
                    Text(
                        text = when {
                            showsHoldHint -> stringResource(R.string.voice_hold_to_record)
                            selectedPrivatePeer == null && currentChannel == null &&
                                activePublicTalker != null ->
                                stringResource(R.string.composer_talking_now, activePublicTalker)
                            else -> stringResource(R.string.type_a_message_placeholder)
                        },
                        style = ComposerTextStyle,
                        color = if (showsHoldHint) palette.ink else palette.inkFaint,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .then(
                                if (showsHoldHint) {
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                } else Modifier
                            )
                            .fillMaxWidth()
                            // Clear of the cursor, which otherwise covers the first letter.
                            .padding(start = 2.dp)
                            .alpha(placeholderAlpha)
                    )
                }

                // Recording visualiser, layered over the (empty) field.
                val waveformAlpha by animateFloatAsState(
                    targetValue = if (isRecording) 1f else 0f,
                    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    label = "waveformAlpha"
                )
                if (waveformAlpha > 0f) {
                    Row(
                        modifier = Modifier
                            // Level with the buttons, also where large text makes the field taller.
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            // Same content height as the single-line text field, so the pill
                            // (and the separator above it) does not change size when the
                            // recording visualizer replaces the field.
                            .height(22.dp)
                            .alpha(waveformAlpha),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RecordingStatus(
                            elapsedMs = elapsedMs,
                            amplitude = amplitude,
                            isLive = isLiveRecording,
                            // Over the cancel button, letting go does the opposite.
                            isFull = isRecordingFull && !cancelHover
                        )
                    }
                }
            }

            // MARK: - Action cluster, inside the pill.
            //
            // The microphone turns into send once there is something to send. AnimatedContent
            // cross-fades and scales between the two, and SizeTransform animates the width change.
            val latestSelectedPeer = rememberUpdatedState(selectedPrivatePeer)
            val latestChannel = rememberUpdatedState(currentChannel)
            val latestOnSendVoiceNote = rememberUpdatedState(onSendVoiceNote)
            // The conversation a voice note was started in, which is where it goes.
            var recordingFor by remember { mutableStateOf<Pair<String?, String?>>(null to null) }

            // Steps aside while recording, so the microphone is the only thing that can be
            // released, and while something is attached already. Stays beside typed text, which
            // can go out with a photo.
            AnimatedVisibility(
                visible = showMediaButtons && !isRecording && !hasAttachment,
                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                    expandHorizontally(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                    shrinkHorizontally(tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing))
            ) {
                AttachButton(
                    isOpen = captureStartsInCamera != null,
                    enabled = !attachmentPicker.isPreparing,
                    onOpenTray = { captureStartsInCamera = false },
                    onOpenCamera = { captureStartsInCamera = true },
                    modifier = Modifier.padding(bottom = ComposerButtonInset)
                )
            }

            AnimatedContent(
                // Removing the microphone cancels its recording, so a photo that gets ready, or a
                // draft that is put back, has to wait until the finger lifts.
                targetState = canSend && !isRecording,
                contentAlignment = Alignment.CenterEnd,
                transitionSpec = {
                    (
                        fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                            scaleIn(
                                initialScale = 0.7f,
                                animationSpec = tween(
                                    BitchatMotion.STANDARD_MS,
                                    easing = FastOutSlowInEasing
                                )
                            )
                    ).togetherWith(
                        fadeOut(tween(BitchatMotion.QUICK_MS)) +
                            scaleOut(
                                targetScale = 0.7f,
                                animationSpec = tween(
                                    BitchatMotion.QUICK_MS,
                                    easing = FastOutSlowInEasing
                                )
                            )
                    ) using SizeTransform(clip = false) { _, _ ->
                        tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                    }
                },
                modifier = Modifier.padding(end = ComposerButtonInset, bottom = ComposerButtonInset),
                label = "composerActions"
            ) { showSend ->
                if (showSend) {
                    SendButton(
                        isAccented = latestSelectedPeer.value != null || latestChannel.value != null,
                        onSend = onSend
                    )
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (showMediaButtons) {
                            // The slide-to-cancel target sits well clear of the record
                            // button (the attach button's slot plus a gap), rests as a cancel disc,
                            // leans toward an approaching finger and snaps red on hover.
                            AnimatedVisibility(
                                visible = isRecording,
                                enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
                                    expandHorizontally(
                                        tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
                                    ),
                                exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
                                    shrinkHorizontally(
                                        tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)
                                    )
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    RecordingCancelButton(
                                        hover = cancelHover,
                                        proximity = cancelProximity,
                                        pull = cancelPull,
                                        onBounds = { cancelBounds = it }
                                    )
                                    Spacer(Modifier.width(16.dp))
                                }
                            }

                            VoiceRecordButton(
                                isRecording = isRecording,
                                recorderFactory = recorderFactory?.let { factory ->
                                    { factory(latestSelectedPeer.value, latestChannel.value) }
                                },
                                courtesyActive = if (selectedPrivatePeer != null) {
                                    isPrivatePeerTalking
                                } else {
                                    currentChannel == null && activePublicTalker != null
                                },
                                onOpenWalkieTalkie = onOpenWalkieTalkie,
                                shouldCancel = { pos ->
                                    cancelBounds?.inflate(cancelSlackPx)?.contains(pos) == true
                                },
                                onTrackFinger = { cancelFinger = it },
                                onStart = { live ->
                                    recordingFor = latestSelectedPeer.value to latestChannel.value
                                    isRecording = true
                                    isLiveRecording = live
                                    isRecordingFull = false
                                    showsHoldHint = false
                                    elapsedMs = 0L
                                    // Keep existing focus to avoid IME collapse, but do not
                                    // force-show the keyboard.
                                    if (isFocused.value) {
                                        try { focusRequester.requestFocus() } catch (_: Exception) {}
                                    }
                                },
                                onAmplitude = { amp, ms ->
                                    amplitude = amp
                                    elapsedMs = ms
                                },
                                onFull = { isRecordingFull = true },
                                onHoldNeeded = { holdHints++ },
                                onProblem = onProblem,
                                onFinish = { path ->
                                    isRecording = false
                                    isLiveRecording = false
                                    // Extract and cache the waveform from the actual audio file
                                    // so it matches the receiver's rendering.
                                    AudioWaveformExtractor.extractAsync(path, sampleCount = 120) { arr ->
                                        if (arr != null) {
                                            try {
                                                com.bitchat.android.features.voice.VoiceWaveformCache.put(path, arr)
                                            } catch (_: Exception) {}
                                        }
                                    }
                                    val (peer, channel) = recordingFor
                                    latestOnSendVoiceNote.value(peer, channel, path)
                                },
                                // Any capture that ends without a file must clear the recording
                                // state here too, otherwise the pill stays red with a live
                                // waveform over an empty field.
                                onCancel = {
                                    isRecording = false
                                    isLiveRecording = false
                                    amplitude = 0
                                    elapsedMs = 0L
                                }
                            )
                        } else {
                            // No media in this context, so keep an inert send button rather than
                            // leaving a hole where the action cluster should be.
                            SendButton(isAccented = false, onSend = {}, enabled = false)
                        }
                    }
                }
            }
        }
    }

    // Auto-stop handled inside VoiceRecordButton
}

/** How long "Hold to record" stands in for the placeholder. */
private const val HoldHintMs = 2_500L
