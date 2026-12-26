package com.bitchat.android.ui.message

import com.bitchat.android.chat.splitSuffix
import com.bitchat.android.chat.truncateNickname
import com.bitchat.android.core.ui.component.paper.onHold
import com.bitchat.android.model.peerIdentityForMessage
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.draw.clip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.core.ui.component.text.AnnotatedClickableText
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.ui.reactions.ReactionChips
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.PaperPalette
import com.bitchat.android.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.MessageSenderTextStyle
import com.bitchat.android.ui.theme.PaperType
import com.bitchat.android.ui.theme.colorForPeer
import java.text.SimpleDateFormat
import kotlin.math.roundToInt

/*
 * The Soft Paper transcript.
 *
 * Other people's messages are white cards (lifted charcoal at night), the user's own are solid
 * ink. Cards of one run stack into a single paper object: the corners where they meet tighten to
 * [ChatVisualTokens.BubbleTailRadius]. The speaker's name, with an identity dot, sits above the
 * first card of a run; time and delivery state sit under the last one as a small mono label.
 */

/** Colours for content drawn inside a message card, which differ between card and ink. */
@Immutable
data class PaperBubbleStyle(
    val container: Color,
    val content: Color,
    val muted: Color,
    val faint: Color,
    val link: Color,
    /** Fill for wells inside the card: quotes, file glyphs, ecash tickets' stubs. */
    val well: Color,
    val isInk: Boolean,
)

/** The style of the card currently being drawn; media items read it to match their bubble. */
val LocalPaperBubbleStyle = staticCompositionLocalOf<PaperBubbleStyle?> { null }

/**
 * Where a row sits in its run, and the reactions to draw under its card. Carries plain data
 * (never a fresh composable lambda) so [LocalPaperRowContext] stays stable across recompositions.
 */
@Immutable
data class PaperRowContext(
    val endsRun: Boolean = true,
    /** The same sender's next message is just arriving, so the time label moves on to that one. */
    val handsOnTime: Boolean = false,
    /** False in a chat with one person, where the header already says who writes. */
    val namesSpeaker: Boolean = true,
    val reactions: List<MessageReaction> = emptyList(),
    val onToggleReaction: ((String) -> Unit)? = null,
    /** Sends this message again; offered under the card once it has failed. */
    val onRetryFailed: (() -> Unit)? = null,
)

val LocalPaperRowContext = compositionLocalOf { PaperRowContext() }

fun paperBubbleStyle(palette: PaperPalette, isSelf: Boolean): PaperBubbleStyle = if (isSelf) {
    PaperBubbleStyle(
        container = palette.selfBubble,
        content = palette.onSelfBubble,
        muted = palette.onSelfBubble.copy(alpha = 0.72f),
        faint = palette.onSelfBubble.copy(alpha = 0.56f),
        link = palette.onSelfBubble,
        well = palette.onSelfBubble.copy(alpha = if (palette.isDark) 0.12f else 0.14f),
        isInk = true,
    )
} else {
    PaperBubbleStyle(
        container = palette.card,
        content = palette.ink,
        muted = palette.inkMuted,
        faint = palette.inkFaint,
        link = palette.link,
        well = palette.sunken,
        isInk = false,
    )
}

/**
 * How far a message of this user is from ink to the plain card of a failed send: 0 while it is on
 * its way or there, 1 once it could not be sent, eased between the two.
 */
@Composable
internal fun failedFraction(message: BitchatMessage, isSelf: Boolean): Float {
    if (!isSelf) return 0f
    val fraction by animateFloatAsState(
        if (message.deliveryStatus is DeliveryStatus.Failed) 1f else 0f,
        tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "sendFailed",
    )
    return fraction
}

/** The style of a card that is [failed] of the way from ink to a plain card. */
internal fun paperBubbleStyle(palette: PaperPalette, isSelf: Boolean, failed: Float): PaperBubbleStyle {
    val ink = paperBubbleStyle(palette, isSelf)
    if (!isSelf || failed == 0f) return ink
    val card = paperBubbleStyle(palette, isSelf = false)
    return PaperBubbleStyle(
        container = lerp(ink.container, card.container, failed),
        content = lerp(ink.content, card.content, failed),
        muted = lerp(ink.muted, card.muted, failed),
        faint = lerp(ink.faint, card.faint, failed),
        link = lerp(ink.link, card.link, failed),
        well = lerp(ink.well, card.well, failed),
        isInk = failed < 0.5f,
    )
}

/**
 * Card shape for one message: full corners, except where it meets the previous or next card of
 * the same run, on the speaker's side.
 */
fun paperBubbleShape(isSelf: Boolean, startsRun: Boolean, endsRun: Boolean): Shape =
    paperBubbleShape(isSelf, top = paperRunCorner(startsRun), bottom = paperRunCorner(endsRun))

/** The speaker-side corner of a card: fully round where a run starts or ends, tight inside it. */
fun paperRunCorner(open: Boolean): Dp =
    if (open) ChatVisualTokens.BubbleCornerRadius else ChatVisualTokens.BubbleTailRadius

/** [top] and [bottom] are the speaker-side corners; the far side is always fully round. */
fun paperBubbleShape(isSelf: Boolean, top: Dp, bottom: Dp): Shape {
    val full = ChatVisualTokens.BubbleCornerRadius
    return if (isSelf) {
        RoundedCornerShape(topStart = full, topEnd = top, bottomEnd = bottom, bottomStart = full)
    } else {
        RoundedCornerShape(topStart = top, topEnd = full, bottomEnd = full, bottomStart = bottom)
    }
}

/** Name line above the first card of a run: identity dot, name, faint `#abcd` suffix. */
@Composable
fun PaperSenderLine(
    message: BitchatMessage,
    myPeerID: String,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val palette = LocalPaperPalette.current
    val haptic = LocalHapticFeedback.current
    val identity = remember(message) { peerIdentityForMessage(message) }
    val dot = remember(identity, palette) { colorForPeer(identity, palette) }
    val nameText = remember(message, palette) {
        val (base, suffix) = splitSuffix(message.sender)
        buildAnnotatedString {
            val start = length
            withStyle(SpanStyle(color = palette.ink)) { append(truncateNickname(base)) }
            addStringAnnotation("nickname_click", message.originalSender ?: message.sender, start, length)
            if (suffix.isNotEmpty()) {
                withStyle(
                    SpanStyle(
                        color = palette.inkFaint,
                        fontFamily = PaperType.monoLabel.fontFamily,
                        fontSize = PaperType.monoValue.fontSize,
                    )
                ) { append(" $suffix") }
            }
        }
    }
    Row(
        modifier = modifier.padding(start = 4.dp, end = 4.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        PaperDot(color = dot, size = 8.dp)
        if (message.isBridged) {
            Icon(
                imageVector = PaperIcons.Mesh,
                contentDescription = stringResource(R.string.cd_bridged_message),
                tint = palette.inkFaint,
                modifier = Modifier.size(12.dp),
            )
        }
        AnnotatedClickableText(
            text = nameText,
            annotationTags = listOf("nickname_click"),
            clickLabel = if (onNicknameClick != null) {
                stringResource(R.string.cd_mention_person, splitSuffix(message.sender).first)
            } else {
                null
            },
            onAnnotationClick = { tag, item ->
                if (tag == "nickname_click" && onNicknameClick != null) {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onNicknameClick.invoke(item)
                    true
                } else {
                    false
                }
            },
            onLongPress = onLongPress,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = MessageSenderTextStyle,
        )
    }
}

/**
 * Frame shared by every message in the Soft Paper transcript: the name line, the card (or a bare
 * slot for figures that bring their own frame), reactions and the meta label.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaperMessageFrame(
    message: BitchatMessage,
    myPeerID: String,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    /** False for content that draws its own frame (photos). */
    card: Boolean = true,
    /** For content that lies on the paper, without its card, unless it could not be sent. */
    cardOnlyOnceFailed: Boolean = false,
    contentPadding: Dp = 0.dp,
    /** Drawn after the card and before the meta label, e.g. a payment ticket. */
    below: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val row = LocalPaperRowContext.current
    val endsRun = row.endsRun
    val palette = LocalPaperPalette.current
    val isSelf = message.isFromSelf(myPeerID)
    val failed = isSelf && message.deliveryStatus is DeliveryStatus.Failed
    // A failed send drops out of ink onto a plain card, so it reads as "not sent" at a glance;
    // its content colours must follow the card, not the ink.
    val failedFraction = failedFraction(message, isSelf)
    val style = remember(palette, isSelf, cardOnlyOnceFailed, failedFraction) {
        paperBubbleStyle(palette, isSelf && !cardOnlyOnceFailed, failedFraction)
    }
    val cardPresence = if (!card) 0f else if (cardOnlyOnceFailed) failedFraction else 1f
    // Animated: a same-sender arrival ends the run one card later, and the previous card's corner
    // should tighten with the list's glide rather than snap in a single frame.
    val topCorner by animateDpAsState(paperRunCorner(showSender), RunChangeSpec, label = "runTopCorner")
    val bottomCorner by animateDpAsState(paperRunCorner(endsRun), RunChangeSpec, label = "runBottomCorner")
    val shape = remember(isSelf, topCorner, bottomCorner) { paperBubbleShape(isSelf, topCorner, bottomCorner) }

    Column(
        modifier = modifier.fillMaxWidth(),
        horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start,
    ) {
        if (!isSelf && row.namesSpeaker) {
            // Comes to a card that starts the run once the one before it is gone.
            AnimatedRowSlot(
                if (showSender) {
                    {
                        PaperSenderLine(
                            message = message,
                            myPeerID = myPeerID,
                            onNicknameClick = onNicknameClick,
                            onLongPress = { onLongPress?.invoke() },
                        )
                    }
                } else {
                    null
                }
            )
        }
        Column(horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start) {
            CompositionLocalProvider(
                LocalPaperBubbleStyle provides style,
                LocalContentColor provides style.content,
            ) {
                val surface = if (cardPresence > 0f) {
                    Modifier
                        .messageSurface(
                            palette = palette,
                            shape = shape,
                            color = style.container.copy(alpha = style.container.alpha * cardPresence),
                            lift = if (isSelf) failedFraction else 1f,
                        )
                        .then(
                            if (failedFraction > 0f) {
                                Modifier.border(
                                    1.dp, palette.accentRed.copy(alpha = 0.45f * failedFraction), shape
                                )
                            } else {
                                Modifier
                            }
                        )
                        .then(
                            if (onLongPress != null && (failed || !cardOnlyOnceFailed)) {
                                Modifier.onHold(onLongPress)
                            } else {
                                Modifier
                            }
                        )
                        .padding(contentPadding)
                } else {
                    Modifier
                }
                Column(
                    modifier = Modifier.maxWidthFraction(ChatVisualTokens.BubbleMaxWidthFraction).then(surface),
                    content = content,
                )
                below?.invoke(this)
            }
        }
        AnimatedRowSlot(
            if (row.reactions.isNotEmpty()) {
                {
                    ReactionChips(
                        reactions = row.reactions,
                        onToggle = { emoji -> row.onToggleReaction?.invoke(emoji) },
                        overlapBubble = true,
                        alignEnd = isSelf,
                    )
                }
            } else {
                null
            }
        )
        AnimatedRowSlot(
            if (endsRun || failed) {
                {
                    PaperMessageMeta(
                        message = message,
                        isSelf = isSelf,
                        timeFormatter = timeFormatter,
                        onRetry = row.onRetryFailed,
                    )
                }
            } else {
                null
            },
            leavesAtOnce = row.handsOnTime
        )
    }
}

internal val RunChangeSpec = tween<Dp>(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)

/** A card that lies flat at [lift] 0, like ink on the page, and is raised off it at 1. */
private fun Modifier.messageSurface(palette: PaperPalette, shape: Shape, color: Color, lift: Float): Modifier {
    if (lift == 0f || lift == 1f) {
        val elevation = if (lift == 0f) PaperElevation.Flat else PaperElevation.Raised
        return paperSurface(palette = palette, shape = shape, color = color, elevation = elevation)
    }
    val shadowed = if (palette.isDark) this else shadow(
        elevation = PaperElevation.Raised.shadow * lift,
        shape = shape,
        clip = false,
        ambientColor = palette.shadow.copy(alpha = 0.05f),
        spotColor = palette.shadow.copy(alpha = 0.12f),
    )
    val outlined = if (palette.useCardHairline) {
        shadowed.border(1.dp, palette.hairline.copy(alpha = palette.hairline.alpha * lift), shape)
    } else {
        shadowed
    }
    return outlined.paperSurface(palette = palette, shape = shape, color = color, elevation = PaperElevation.Flat)
}

private class HeldSlot { var content: (@Composable () -> Unit)? = null }

/**
 * A part of a message row that comes and goes after the row is on screen: its reactions, or the
 * time label that moves to the next card when the same sender writes again. The row grows and
 * shrinks with it instead of moving every message above it in one frame. A row composed with the
 * slot already present (scrolled into view, or just arrived) shows it without animating.
 *
 * Unclipped, so reaction chips tucked onto the card keep their overlap and shadow. The last
 * content is held through the exit, which otherwise would have nothing left to show.
 *
 * With [leavesAtOnce] the room is given up immediately and only the content fades. This is for an
 * arrival, where the list already moves every row: a second movement would make them overshoot.
 */
@Composable
internal fun ColumnScope.AnimatedRowSlot(
    content: (@Composable () -> Unit)?,
    leavesAtOnce: Boolean = false
) {
    val held = remember { HeldSlot() }
    if (content != null) held.content = content
    val isGivenUp = leavesAtOnce && content == null
    AnimatedVisibility(
        visible = content != null,
        modifier = if (isGivenUp) Modifier.withoutHeight() else Modifier,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) + expandVertically(
            animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
            expandFrom = Alignment.Top,
            clip = false,
        ),
        exit = if (isGivenUp) {
            fadeOut(tween(BitchatMotion.QUICK_MS))
        } else {
            fadeOut(tween(BitchatMotion.QUICK_MS)) + shrinkVertically(
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                shrinkTowards = Alignment.Top,
                clip = false,
            )
        },
    ) {
        // Capture [content] directly so Strong Skipping recomposes when live data inside a
        // visible slot updates (delivery receipts, reaction counts), falling back to [held] only
        // while animating out.
        (content ?: held.content)?.invoke()
    }
}

/** Drawn, but taking no room below what comes before it. */
private fun Modifier.withoutHeight(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints)
    layout(placeable.width, 0) { placeable.place(0, 0) }
}

/**
 * Caps the width at [fraction] of the width on offer. Does what a BoxWithConstraints would,
 * without a subcomposition for every row of the transcript.
 */
internal fun Modifier.maxWidthFraction(fraction: Float): Modifier = layout { measurable, constraints ->
    val cap = if (constraints.hasBoundedWidth) {
        (constraints.maxWidth * fraction).roundToInt()
    } else {
        constraints.maxWidth
    }
    val placeable = measurable.measure(
        constraints.copy(minWidth = minOf(constraints.minWidth, cap), maxWidth = cap)
    )
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}

/** Narration, centred and quiet: "Tor started", or a person's `/hug`. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PaperSystemLine(
    message: BitchatMessage,
    timeFormatter: SimpleDateFormat,
    onLongPress: (() -> Unit)?,
    modifier: Modifier = Modifier,
    text: String = message.content,
) {
    val palette = LocalPaperPalette.current
    // Plain centred text; its time shows when it is tapped.
    var showsTime by rememberSaveable(message.id) { mutableStateOf(false) }
    val time = RtlBidiHelper.isolate(timeFormatter.format(message.timestamp))
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp, vertical = 6.dp)
            .combinedClickable(
                interactionSource = null,
                indication = null,
                onClick = { showsTime = !showsTime },
                onLongClick = onLongPress,
            )
            // A screen reader hears the time either way.
            .semantics(mergeDescendants = true) { contentDescription = "$text, $time" },
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = text,
            color = palette.inkMuted,
            style = ChatVisualTokens.SystemActionStyle.copy(fontFamily = PaperType.title.fontFamily),
            textAlign = TextAlign.Center,
        )
        AnimatedVisibility(visible = showsTime) {
            Text(
                text = time,
                color = palette.inkFaint,
                style = PaperType.monoLabel,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        val row = LocalPaperRowContext.current
        AnimatedRowSlot(
            if (row.reactions.isNotEmpty()) {
                {
                    ReactionChips(
                        reactions = row.reactions,
                        onToggle = { emoji -> row.onToggleReaction?.invoke(emoji) },
                    )
                }
            } else {
                null
            }
        )
    }
}
