package com.bitchat.android.ui

import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.combinedClickable
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextDirection
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.ui.theme.MessageBodyTextStyle
import com.bitchat.android.ui.theme.PaperType
import android.view.HapticFeedbackConstants
import com.bitchat.android.ui.theme.BitchatFontFamily


import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateOffsetAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.*
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import androidx.compose.ui.unit.sp
import com.bitchat.android.R
import com.bitchat.android.features.voice.VoiceRecorder
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.features.voice.normalizeAmplitudeSample
import com.bitchat.android.features.voice.AudioWaveformExtractor
import com.bitchat.android.ui.media.RealtimeScrollingWaveform
import com.bitchat.android.ui.media.AttachmentPicker

/**
 * Input components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

/**
 * VisualTransformation that styles slash commands with background and color
 * while preserving cursor positioning and click handling
 */
class SlashCommandVisualTransformation(
    private val commandColor: Color,
    private val commandBackground: Color,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text)
        SLASH_COMMAND_REGEX.findAll(text.text).forEach { match ->
            builder.addStyle(
                style = SpanStyle(
                    color = commandColor,
                    fontFamily = BitchatFontFamily,
                    fontWeight = FontWeight.Medium,
                    background = commandBackground
                ),
                start = match.range.first,
                end = match.range.last + 1,
            )
        }

        return TransformedText(
            text = builder.toAnnotatedString(),
            offsetMapping = OffsetMapping.Identity
        )
    }

    private companion object {
        val SLASH_COMMAND_REGEX = Regex("(/\\w+)(?=\\s|$)")
    }
}

/**
 * VisualTransformation that styles mentions with background and color
 * while preserving cursor positioning and click handling
 */
class MentionVisualTransformation(
    private val mentionPeerIdentities: Map<String, PeerIdentity>,
    private val palette: PaperPalette,
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text)

        MENTION_TOKEN_REGEX.findAll(text.text).forEach { match ->
            val start = match.range.first
            val end = match.range.last + 1
            val suffixOffset = match.value.lastIndexOf('#').takeIf { it > 0 }
            val suffixStart = suffixOffset?.let(start::plus) ?: end
            val mentionColor = colorForMention(
                mention = match.value,
                mentionPeerIdentities = mentionPeerIdentities,
                palette = palette,
            )

            // Keep the whole token on one continuous color-derived chip.
            builder.addStyle(
                style = SpanStyle(
                    background = mentionColor.copy(alpha = MENTION_CHIP_ALPHA),
                ),
                start = start,
                end = end,
            )
            builder.addStyle(
                style = SpanStyle(
                    color = mentionColor,
                    fontWeight = FontWeight.SemiBold,
                ),
                start = start,
                end = suffixStart,
            )
            if (suffixStart < end) {
                builder.addStyle(
                    style = SpanStyle(
                        color = mentionColor.copy(alpha = SUFFIX_ALPHA),
                        fontFamily = BitchatFontFamily,
                        fontWeight = FontWeight.Medium,
                    ),
                    start = suffixStart,
                    end = end,
                )
            }
        }
        
        return TransformedText(
            text = builder.toAnnotatedString(),
            offsetMapping = OffsetMapping.Identity
        )
    }
}

/**
 * VisualTransformation that combines multiple visual transformations
 */
class CombinedVisualTransformation(private val transformations: List<VisualTransformation>) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        var resultText = text
        
        // Apply each transformation in order
        transformations.forEach { transformation ->
            resultText = transformation.filter(resultText).text
        }
        
        return TransformedText(
            text = resultText,
            offsetMapping = OffsetMapping.Identity
        )
    }
}





/**
 * Minimum height of the composer pill.
 *
 * Roomy on purpose. The composer is a primary target that gets hit constantly, and the previous
 * 44.dp felt cramped once the action buttons moved inside it.
 */
private val ComposerMinHeight = 52.dp

/**
 * Composer corner radius.
 *
 * Half of [ComposerMinHeight], so a single-line composer is a true capsule. Fixed rather than
 * percentage-based so that when the field grows to several lines it stays a generously rounded
 * rectangle instead of degenerating into a stadium.
 */
private val ComposerShape = RoundedCornerShape(ComposerMinHeight / 2)

/** Tap target for every button inside the pill. */
private val ComposerButtonSize = 48.dp

/** Between a button's tap target and the pill's edge. */
private val ComposerButtonInset = 2.dp

/** Diameter of the visible disc inside that tap target. */
private val ComposerButtonDisc = 36.dp

/** Icon size shared by the composer's glyphs. */
internal val ComposerIconSize = 20.dp

/**
 * The shared visual treatment for every button in the composer: attach, microphone, send.
 *
 * Soft Paper: at rest a button is a bare ink glyph on the white pill; "active" (send with
 * something to send, microphone while recording) fills into a solid disc — ink by default, the
 * caller's accent otherwise — with the glyph knocked out in paper. One clear primary action at a
 * time, the rest quiet.
 *
 * The caller owns the gesture, because the buttons need different ones (a click, or
 * press-and-hold for the microphone). This composable only supplies
 * the geometry, the colours, and the press feedback.
 */

/**
 * The message body, centred in its line: the default puts the extra line height above the
 * letters, so text sat lower than the buttons beside it.
 */
/**
 * The message field's outline, shared by every composer: a hairline at rest (where the palette
 * draws card hairlines), a soft action-coloured ring while focused, and a firmer red one while
 * recording, which is the one state worth shouting about and so overrides focus.
 */
@Composable
internal fun Modifier.composerOutline(
    isFocused: Boolean,
    isRecording: Boolean = false,
    shape: Shape = ComposerShape,
): Modifier {
    val palette = LocalPaperPalette.current
    val color by animatePaperColorAsState(
        targetValue = when {
            isRecording -> palette.accentRed.copy(alpha = 0.55f)
            isFocused -> palette.action.copy(alpha = if (palette.isDark) 0.50f else 0.35f)
            else -> if (palette.useCardHairline) palette.composerBorder else Color.Transparent
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerBorder"
    )
    val width by animateDpAsState(
        targetValue = if (isRecording) 1.5.dp else 1.dp,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerBorderWidth"
    )
    return this.border(width, color, shape)
}

internal val ComposerTextStyle = MessageBodyTextStyle.copy(
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.None,
    )
)

@Composable
internal fun ComposerActionSurface(
    isActive: Boolean,
    modifier: Modifier = Modifier,
    isPressed: Boolean = false,
    /** Fill for the active state. Defaults to ink. */
    activeColor: Color = Color.Unspecified,
    contentDescription: String? = null,
    content: @Composable (tint: Color) -> Unit
) {
    val palette = LocalPaperPalette.current
    val accent = if (activeColor == Color.Unspecified) palette.action else activeColor

    val container by animatePaperColorAsState(
        targetValue = if (isActive) accent else accent.copy(alpha = 0f),
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerButtonContainer"
    )
    val activeTint = when (activeColor) {
        palette.accentRed -> palette.onAccentRed
        palette.accentOrange -> palette.onAccentOrange
        else -> palette.onAction
    }
    val tint by animatePaperColorAsState(
        targetValue = if (isActive) activeTint else palette.inkMuted,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "composerButtonTint"
    )
    // A small dip on press. Spring rather than tween so the release overshoots very slightly and
    // the button feels physical instead of merely animated.
    val scale by animateFloatAsState(
        targetValue = if (isPressed) 0.88f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessHigh
        ),
        label = "composerButtonScale"
    )

    Box(
        modifier = modifier.size(ComposerButtonSize),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(ComposerButtonDisc)
                .scale(scale)
                .background(container, CircleShape)
                .semantics { contentDescription?.let { this.contentDescription = it } },
            contentAlignment = Alignment.Center
        ) {
            content(tint)
        }
    }
}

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

                PaperReveal(cashuToken, style = PaperRevealStyle.Overlay) { token ->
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
                    val hint = FieldHint(
                        text = when {
                            showsHoldHint -> stringResource(R.string.voice_hold_to_record)
                            selectedPrivatePeer == null && currentChannel == null &&
                                activePublicTalker != null ->
                                stringResource(R.string.composer_talking_now, activePublicTalker)
                            else -> stringResource(R.string.type_a_message_placeholder)
                        },
                        isAnswer = showsHoldHint
                    )
                    PaperSwap(hint, Modifier.fillMaxWidth().alpha(placeholderAlpha)) { shown ->
                        Text(
                            text = shown.text,
                            style = ComposerTextStyle,
                            color = if (shown.isAnswer) palette.ink else palette.inkFaint,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .then(
                                    if (shown.isAnswer) {
                                        Modifier.semantics { liveRegion = LiveRegionMode.Polite }
                                    } else Modifier
                                )
                                .fillMaxWidth()
                                // Clear of the cursor, which otherwise covers the first letter.
                                .padding(start = 2.dp)
                        )
                    }
                }

                // Recording visualiser, layered over the (empty) field.
                val waveformAlpha by animateFloatAsState(
                    targetValue = if (isRecording) 1f else 0f,
                    animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    label = "waveformAlpha"
                )
                // Over the cancel button, letting go does the opposite. Held while it fades out, when
                // the finger is nowhere any more.
                val showsFull = remember { booleanArrayOf(false) }
                if (isRecording) showsFull[0] = isRecordingFull && !cancelHover
                if (waveformAlpha > 0f) {
                    RecordingStatus(
                        elapsedMs = elapsedMs,
                        amplitude = amplitude,
                        isLive = isLiveRecording,
                        isFull = showsFull[0],
                        modifier = Modifier
                            // Level with the buttons, also where large text makes the field taller.
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            // Same content height as the single-line text field, so the pill
                            // (and the separator above it) does not change size when the
                            // recording visualizer replaces the field.
                            .height(22.dp)
                            .alpha(waveformAlpha)
                    )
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
                targetState = when {
                    canSend && !isRecording -> ComposerAction.Send
                    showMediaButtons -> ComposerAction.Microphone
                    else -> ComposerAction.None
                },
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
                                    amplitude = 0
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
                                // The time and the mark for live stay as they are while they fade
                                // out. The next recording starts them anew.
                                onFinish = { path ->
                                    isRecording = false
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
                                onCancel = { isRecording = false }
                            )
                        }
                    }
                }
            }
        }
    }

    // Auto-stop handled inside VoiceRecordButton
}

/** What the button at the end of the field does. */
private enum class ComposerAction { Send, Microphone, None }

/** What stands in the empty field. */
private data class FieldHint(
    val text: String,
    /** Answers a tap, rather than inviting one. */
    val isAnswer: Boolean
)

/** How long "Hold to record" stands in for the placeholder. */
private const val HoldHintMs = 2_500L

/** From here on the time left is shown instead of the time gone. */
private const val CountdownMs = 3_000L

/** Above this text size the cancel button has to speak for itself. */
private const val CancelLabelMaxFontScale = 1.3f

/**
 * What the field shows while recording: the time, the voice and the way to cancel. Near the limit
 * it counts down, and at the limit it says that nothing is sent before the finger lifts.
 */
@Composable
private fun RecordingStatus(
    elapsedMs: Long,
    amplitude: Int,
    isLive: Boolean,
    isFull: Boolean,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    PaperSwap(isFull, modifier, Alignment.CenterStart) { showsFull ->
        if (showsFull) {
            Text(
                text = stringResource(R.string.voice_recording_full),
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                color = palette.ink,
                maxLines = 1,
                autoSize = TextAutoSize.StepBased(minFontSize = 9.sp, maxFontSize = 14.sp),
                modifier = Modifier
                    .fillMaxWidth()
                    .wrapContentHeight()
                    .semantics { liveRegion = LiveRegionMode.Assertive }
            )
        } else {
            RecordingProgress(elapsedMs, amplitude, isLive)
        }
    }
}

@Composable
private fun RecordingProgress(elapsedMs: Long, amplitude: Int, isLive: Boolean) {
    val palette = LocalPaperPalette.current
    val leftMs = MaxRecordingMs - elapsedMs
    val seconds = (elapsedMs / 1000).toInt()
    val isCountdown = leftMs <= CountdownMs
    val time = if (isCountdown) {
        // Rounded up, so it reaches zero only when the recording ends.
        stringResource(R.string.voice_seconds_left, ((leftMs + 999) / 1000).toInt().coerceAtLeast(1))
    } else {
        (if (isLive) stringResource(R.string.voice_live_label).uppercase() + " " else "") +
            "%d:%02d".format(seconds / 60, seconds % 60)
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        // The digits just change. Only the turn into a countdown fades, and moves what follows.
        PaperSwap(isCountdown to time, contentKey = { it.first }) { (_, shown) ->
            Text(
                text = shown,
                style = PaperType.monoValue,
                color = palette.accentRed,
                maxLines = 1
            )
        }
        Spacer(Modifier.width(10.dp))
        RealtimeScrollingWaveform(
            modifier = Modifier.weight(1f).height(22.dp),
            amplitudeNorm = normalizeAmplitudeSample(amplitude)
        )
        if (LocalDensity.current.fontScale <= CancelLabelMaxFontScale) {
            Spacer(Modifier.width(6.dp))
            // Points at the cancel button, which is where the finger has to go.
            Text(
                text = stringResource(R.string.cancel),
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkFaint,
                maxLines = 1
            )
            Icon(
                imageVector = PaperIcons.ChevronRight,
                contentDescription = null,
                tint = palette.inkFaint,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}

/**
 * Opens the tray with everything that can be attached, or the camera at once when held. The plus
 * turns into a cross while either is open.
 */
@Composable
private fun AttachButton(
    isOpen: Boolean,
    enabled: Boolean,
    onOpenTray: () -> Unit,
    onOpenCamera: () -> Unit,
    modifier: Modifier = Modifier
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val turn by animateFloatAsState(
        targetValue = if (isOpen) 45f else 0f,
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "attachTurn"
    )
    ComposerActionSurface(
        isActive = false,
        isPressed = isPressed,
        modifier = modifier.combinedClickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled,
            role = Role.Button,
            onLongClickLabel = stringResource(R.string.attach_camera),
            onLongClick = onOpenCamera,
            onClick = onOpenTray
        )
    ) { tint ->
        Icon(
            imageVector = PaperIcons.Plus,
            contentDescription = stringResource(R.string.cd_attach),
            tint = tint,
            modifier = Modifier.size(ComposerIconSize).rotate(turn)
        )
    }
}

/**
 * Slide-to-cancel target shown beside the record button while capturing. It always shows the
 * cancel glyph so the destination is unambiguous; as the finger approaches it leans toward
 * it (magnetic pull) and blushes red, and on contact it blooms. Release there cancels;
 * sliding back out returns to send mode. All motion is spring-driven so it stays fluid.
 */
@Composable
private fun RecordingCancelButton(
    hover: Boolean,
    proximity: Float,
    pull: Offset,
    onBounds: (Rect) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme

    val pullAnim by animateOffsetAsState(
        targetValue = pull,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "cancelPull"
    )
    val scale by animateFloatAsState(
        targetValue = if (hover) 1.28f else 1f + 0.1f * proximity,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium
        ),
        label = "cancelScale"
    )
    val container = androidx.compose.ui.graphics.lerp(
        palette.sunken,
        palette.accentRed,
        if (hover) 1f else proximity * 0.85f
    )
    val tint = androidx.compose.ui.graphics.lerp(
        palette.inkMuted,
        palette.onAccentRed,
        if (hover) 1f else proximity * 0.6f
    )

    Box(
        modifier = modifier
            .onGloballyPositioned { coords ->
                onBounds(Rect(coords.localToRoot(Offset.Zero), coords.size.toSize()))
            }
            .size(ComposerButtonSize),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .size(ComposerButtonDisc)
                .scale(scale)
                .offset { IntOffset(pullAnim.x.roundToInt(), pullAnim.y.roundToInt()) }
                .background(container, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = PaperIcons.Close,
                contentDescription = stringResource(R.string.cd_cancel_recording),
                tint = tint,
                modifier = Modifier.size(ComposerIconSize)
            )
        }
    }
}

/**
 * Send affordance. Only rendered when there is something to send, so its mere presence is the
 * signal; it does not need to shout in the terminal's full-brightness green as well.
 */
@Composable
private fun SendButton(
    isAccented: Boolean,
    onSend: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true
) {
    val palette = LocalPaperPalette.current
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    ComposerActionSurface(
        isActive = enabled,
        isPressed = isPressed,
        // Private chats and channels keep their orange identity, disc and glyph together.
        activeColor = if (isAccented) palette.accentOrange else palette.action,
        modifier = modifier.clickable(
            interactionSource = interactionSource,
            indication = null,
            enabled = enabled
        ) { onSend() }
    ) { tint ->
        Icon(
            imageVector = PaperIcons.ArrowUp,
            contentDescription = stringResource(id = R.string.send_message),
            modifier = Modifier.size(ComposerIconSize),
            tint = tint
        )
    }
}

/**
 * How far a message in `#mesh` travels while the mesh bridge is on: the bridge's glyph while it also
 * goes over the internet, a radio tower while it stays in radio range. An icon alone cannot explain
 * that, so a tap names both choices instead of switching at once.
 */
@Composable
internal fun BridgeScopeButton(
    nearbyOnly: Boolean,
    onNearbyOnlyChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var isMenuOpen by remember { mutableStateOf(false) }
    Box(modifier) {
        ComposerActionSurface(
            isActive = !nearbyOnly,
            isPressed = isPressed,
            activeColor = palette.accentPurple,
            contentDescription = stringResource(
                if (nearbyOnly) R.string.cd_bridge_scope_nearby_only else R.string.cd_bridge_scope_bridged
            ),
            modifier = Modifier.clickable(
                interactionSource = interactionSource,
                // The disc dips under the finger, like every other button in the composer.
                indication = null,
                role = Role.Button
            ) { isMenuOpen = true }
        ) { tint ->
            PaperSwap(nearbyOnly) { shown ->
                Icon(
                    imageVector = if (shown) PaperIcons.RadioTower else PaperIcons.Mesh,
                    contentDescription = null,
                    tint = tint,
                    modifier = Modifier.size(ComposerIconSize)
                )
            }
        }
        PaperDropdownMenu(
            expanded = isMenuOpen,
            onDismissRequest = { isMenuOpen = false },
            actions = listOf(
                PaperMenuAction(
                    title = stringResource(R.string.about_mesh_bridge_title),
                    description = stringResource(R.string.bridge_scope_bridged_hint),
                    icon = PaperIcons.Mesh,
                    isSelected = !nearbyOnly,
                    onClick = { onNearbyOnlyChange(false) }
                ),
                PaperMenuAction(
                    title = stringResource(R.string.bridge_scope_nearby_only),
                    icon = PaperIcons.RadioTower,
                    isSelected = nearbyOnly,
                    onClick = { onNearbyOnlyChange(true) }
                )
            )
        )
    }
}

@Composable
fun CommandSuggestionsBox(
    suggestions: List<CommandSuggestion>,
    onSuggestionClick: (CommandSuggestion) -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            // As tall as the mention picker at most: the full command list is taller than the
            // space above the keyboard, and every change of this panel's height moves the
            // conversation behind it.
            .heightIn(max = MentionSuggestionsMaxHeight)
            .paperSurface(LocalPaperPalette.current, PaperShapes.CardSmall, elevation = PaperElevation.Floating)
            // Narrowing the list as the user types eases the panel shorter instead of snapping.
            .animateContentSize(tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)),
        contentPadding = PaddingValues(vertical = 6.dp)
    ) {
        items(items = suggestions, key = { it.command }) { suggestion ->
            CommandSuggestionItem(
                suggestion = suggestion,
                onClick = { onSuggestionClick(suggestion) },
                modifier = Modifier.animateItem(
                    fadeInSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    placementSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                    fadeOutSpec = tween(BitchatMotion.QUICK_MS)
                )
            )
        }
    }
}

/** One line: the command and what it does, or what to type next once it is chosen. */
@Composable
fun CommandSuggestionItem(
    suggestion: CommandSuggestion,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (suggestion.isChosen) Modifier else Modifier.clickable { onClick() })
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = RtlBidiHelper.isolateLtr(suggestion.command),
            style = PaperType.monoValue.copy(fontWeight = FontWeight.Medium, fontSize = 14.sp),
            color = palette.ink,
            modifier = Modifier.widthIn(min = 72.dp)
        )
        // Fades only: the panel around it already eases to its new height.
        Crossfade(
            targetState = if (suggestion.isChosen) suggestion.nextStep else suggestion.description,
            animationSpec = tween(BitchatMotion.STANDARD_MS),
            label = "commandHelp"
        ) { shown ->
            Text(
                text = stringResource(shown),
                style = MaterialTheme.typography.bodyMedium,
                color = palette.inkMuted
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun MentionSuggestionsBox(
    suggestions: List<String>,
    mentionPeerIdentities: Map<String, PeerIdentity>,
    onSuggestionClick: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current

    LazyColumn(
        modifier = modifier
            .heightIn(max = MentionSuggestionsMaxHeight)
            // The surface sits outside the size animation: animateContentSize clips to its
            // bounds, which would cut the floating shadow off.
            .paperSurface(palette, MentionSuggestionsShape, elevation = PaperElevation.Floating)
            .animateContentSize(
                animationSpec = tween(
                    BitchatMotion.STANDARD_MS,
                    easing = FastOutSlowInEasing
                )
            ),
        contentPadding = PaddingValues(vertical = MentionSuggestionsVerticalPadding)
    ) {
        items(
            items = suggestions,
            key = { suggestion -> suggestion.lowercase() }
        ) { suggestion ->
            MentionSuggestionItem(
                suggestion = suggestion,
                userColor = colorForMention(
                    mention = suggestion,
                    mentionPeerIdentities = mentionPeerIdentities,
                    palette = palette,
                ),
                onClick = { onSuggestionClick(suggestion) },
                modifier = Modifier.animateItem(
                    fadeInSpec = tween(
                        BitchatMotion.STANDARD_MS,
                        easing = FastOutSlowInEasing
                    ),
                    placementSpec = tween(
                        BitchatMotion.STANDARD_MS,
                        easing = FastOutSlowInEasing
                    ),
                    fadeOutSpec = tween(BitchatMotion.QUICK_MS)
                )
            )
        }
    }
}

@Composable
fun MentionSuggestionItem(
    suggestion: String,
    userColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val pressedBackground by animatePaperColorAsState(
        targetValue = if (isPressed) {
            userColor.copy(alpha = 0.10f)
        } else {
            Color.Transparent
        },
        animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing),
        label = "mentionSuggestionPressedBackground"
    )
    val pressedScale by animateFloatAsState(
        targetValue = if (isPressed) 0.985f else 1f,
        animationSpec = spring(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessHigh
        ),
        label = "mentionSuggestionPressedScale"
    )

    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(MentionSuggestionRowHeight)
            .scale(pressedScale)
            .background(pressedBackground)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                onClick = onClick
            )
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PaperDot(color = userColor, size = 8.dp)
        Spacer(modifier = Modifier.width(10.dp))
        Text(
            text = stringResource(R.string.mention_suggestion_at, suggestion),
            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
            color = palette.ink,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )

        Spacer(modifier = Modifier.width(12.dp))

        Text(
            text = stringResource(R.string.mention).uppercase(),
            style = PaperType.monoLabel,
            color = palette.inkFaint,
            maxLines = 1
        )
    }
}

/** Mention autocomplete stays compact even in crowded channels. */
internal const val MaxVisibleMentionSuggestions = 5
private val MentionSuggestionRowHeight = 48.dp
private val MentionSuggestionsVerticalPadding = 6.dp
private val MentionSuggestionsMaxHeight =
    (48 * MaxVisibleMentionSuggestions + 12).dp
private val MentionSuggestionsShape = RoundedCornerShape(16.dp)
