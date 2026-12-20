package com.bitchat.watch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Forum
import androidx.compose.material.icons.filled.MailOutline
import androidx.compose.material.icons.filled.People
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.Text
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.services.AppStateStore
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.media.FileMessageChip
import com.bitchat.watch.ui.media.FullScreenImageViewer
import com.bitchat.watch.ui.media.ImageMessageItem
import com.bitchat.watch.ui.media.VoiceNoteItem
import com.bitchat.watch.ui.theme.BitchatMotion
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.watch.ui.theme.LocalBitchatPalette
import com.bitchat.watch.ui.theme.colorForPeer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.ceil

@Composable
fun ChatScreen(
    active: Boolean = true,
    onOpenPeople: () -> Unit,
    onOpenTextInput: () -> Unit,
    onHorizontalGestureActive: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val messages by AppStateStore.publicMessages.collectAsState()
    val peers by AppStateStore.peers.collectAsState()
    val unreadDms by WearChatState.unreadDms.collectAsState()
    val mesh = WearMeshService.peek()
    val myPeerID = mesh?.myPeerID ?: ""
    var viewerPath by remember { mutableStateOf<String?>(null) }
    val liveVoiceManager = remember(context) {
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(context)
    }
    val busyTalker by liveVoiceManager.activePublicTalker.collectAsState()
    val voice = rememberVoiceNoteController(
        recorderFactory = {
            val target = if (
                mesh != null &&
                com.bitchat.android.features.voice.LiveVoicePreferences.isEnabled(context) &&
                mesh.getPeerNicknames().isNotEmpty()
            ) com.bitchat.android.features.voice.LiveVoiceTarget { payload ->
                mesh.sendVoiceFrame(null, payload)
            } else null
            com.bitchat.android.features.voice.VoiceRecorder(context, target)
        }
    ) { path -> mesh?.let { sendVoiceNote(it, null, path) } }

    // Push-to-talk drags and the image viewer own the whole screen; the home pager must not
    // turn them into a page swipe.
    val horizontalGestureActive = voice.recording || viewerPath != null
    LaunchedEffect(horizontalGestureActive) { onHorizontalGestureActive(horizontalGestureActive) }

    // Only the foreground copy claims the conversation; a copy revealed behind a swipe must
    // not clear the screen it is revealed from when the swipe is cancelled.
    if (active) {
        androidx.compose.runtime.DisposableEffect(liveVoiceManager) {
            liveVoiceManager.showPublicMesh()
            onDispose { liveVoiceManager.clearVisibleConversation() }
        }
    }

    ChatScaffold(
        timeline = messages,
        myPeerID = myPeerID,
        emptyText = "No messages yet\nSay hi to the mesh",
        emptyIcon = Icons.Filled.Forum,
        voice = voice,
        onOpenImage = { viewerPath = it },
        header = { expanded ->
            ChatHeader(
                peerCount = peers.size,
                unreadDms = unreadDms.values.sum(),
                expanded = expanded,
                onOpenPeople = onOpenPeople
            )
        },
        actionBar = {
            ChatActionBar(onKeyboard = onOpenTextInput, voice = voice, busyTalker = busyTalker)
        }
    )

    viewerPath?.let { path ->
        FullScreenImageViewer(path = path, onClose = { viewerPath = null })
    }
}

@Composable
private fun ChatHeader(
    peerCount: Int,
    unreadDms: Int,
    expanded: Boolean,
    onOpenPeople: () -> Unit,
) {
    // Floating title row: full-size at the newest messages, shrinks to its dense form
    // while scrolling up into history. Rendered as an overlay, so the animation only
    // relayouts this row, never the message list.
    val spec =
        androidx.compose.animation.core.tween<androidx.compose.ui.unit.Dp>(
            BitchatMotion.STANDARD_MS
        )
    val iconSize by
        androidx.compose.animation.core.animateDpAsState(
            targetValue = if (expanded) 13.dp else 11.dp,
            animationSpec = spec,
            label = "hdrIcon",
        )
    val titleSize by
        androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (expanded) 14f else 12f,
            animationSpec = androidx.compose.animation.core.tween(BitchatMotion.STANDARD_MS),
            label = "hdrTitle",
        )
    val palette = LocalBitchatPalette.current

    // The entire header region opens the People screen. When there are unread DMs the
    // title gives way so the people and mail chips (with counts) fit side by side on the
    // round screen instead of clipping at the edges.
    WearChatHeader(
        fontSize = titleSize,
        onClickLabel = "Open people",
        onClick = onOpenPeople,
    ) {
        if (unreadDms == 0) {
            Text(
                text = "bitchat",
                style = MaterialTheme.typography.titleSmall,
                fontSize = titleSize.sp,
                lineHeight = (titleSize * 1.3f).sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(end = 6.dp),
            )
        }
        HeaderChip(container = MaterialTheme.colorScheme.surfaceContainerHigh) {
            Icon(
                imageVector = Icons.Filled.People,
                contentDescription = "People",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(iconSize),
            )
            Text(
                text = if (peerCount > 99) "99+" else "$peerCount",
                style = MaterialTheme.typography.labelSmall,
                fontSize = 11.sp,
                lineHeight = 13.sp,
                maxLines = 1,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(start = 3.dp),
            )
        }
        if (unreadDms > 0) {
            HeaderChip(
                container = palette.accentOrange,
                modifier = Modifier.padding(start = 4.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.MailOutline,
                    contentDescription = unreadDescription(unreadDms),
                    tint = MaterialTheme.colorScheme.onTertiary,
                    modifier = Modifier.size(iconSize),
                )
                Text(
                    text = if (unreadDms > 99) "99+" else "$unreadDms",
                    style = MaterialTheme.typography.labelSmall,
                    fontSize = 11.sp,
                    lineHeight = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    color = MaterialTheme.colorScheme.onTertiary,
                    modifier = Modifier.padding(start = 3.dp),
                )
            }
        }
    }
}

/** A compact rounded chip that fits the header's single text line. */
@Composable
private fun HeaderChip(
    container: Color,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(container)
            .padding(horizontal = 6.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
}

/** Where a message sits in a run of consecutive messages from the same author. */
internal data class RunPosition(val first: Boolean, val last: Boolean)

/**
 * Consecutive messages from one author within [RUN_GAP_MS] merge into a run: the name heads
 * only its first bubble and the joined corners tighten.
 */
internal fun runPositions(messages: List<BitchatMessage>): Map<String, RunPosition> {
    fun joins(a: BitchatMessage, b: BitchatMessage): Boolean =
        a.sender == b.sender &&
            a.senderPeerID == b.senderPeerID &&
            kotlin.math.abs(b.timestamp.time - a.timestamp.time) <= RUN_GAP_MS
    return messages.indices.associate { i ->
        val message = messages[i]
        val first = i == 0 || !joins(messages[i - 1], message)
        val last = i == messages.lastIndex || !joins(message, messages[i + 1])
        message.id to RunPosition(first = first, last = last)
    }
}

private const val RUN_GAP_MS = 5 * 60 * 1000L

/**
 * One message as a bubble: yours solid green on the right, everyone else's graphite on the
 * left with their name in their colour (public chat only). Times sit inside the bubble in
 * mono; photos are frameless with the time in a dark pill.
 */
@Composable
fun MessageItem(
    message: BitchatMessage,
    myPeerID: String,
    onOpenImage: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    animateAppear: Boolean = true,
    reactions: List<MessageReaction> = emptyList(),
    showSender: Boolean = true,
    firstInRun: Boolean = true,
    lastInRun: Boolean = true,
) {
    val palette = LocalBitchatPalette.current
    val isSelf = message.senderPeerID == myPeerID
    val senderColor = colorForPeer(message.sender + (message.senderPeerID ?: ""), palette)
    val container = if (isSelf) palette.bubbleOwn else palette.bubbleOther
    val content = if (isSelf) palette.onBubbleOwn else MaterialTheme.colorScheme.onSurface
    val metaColor = if (isSelf) palette.onBubbleOwn.copy(alpha = 0.6f) else palette.textTertiary

    // Snappy appear animation for new messages (BitchatMotion.EMPHASIZED_MS)
    var appeared by remember { mutableStateOf(!animateAppear) }
    LaunchedEffect(message.id) { appeared = true }
    val alpha by androidx.compose.animation.core.animateFloatAsState(
        targetValue = if (appeared) 1f else 0f,
        animationSpec = androidx.compose.animation.core.tween(BitchatMotion.EMPHASIZED_MS),
        label = "msgAlpha"
    )
    val offset by androidx.compose.animation.core.animateDpAsState(
        targetValue = if (appeared) 0.dp else 6.dp,
        animationSpec = androidx.compose.animation.core.tween(BitchatMotion.EMPHASIZED_MS),
        label = "msgOffset"
    )

    val big = ChatVisualTokens.BubbleCornerRadius
    val joinedTop = if (firstInRun) big else ChatVisualTokens.BubbleJoinedRadius
    val joinedBottom = if (lastInRun) ChatVisualTokens.BubbleTailRadius else ChatVisualTokens.BubbleJoinedRadius
    val shape = if (isSelf) {
        RoundedCornerShape(topStart = big, topEnd = joinedTop, bottomEnd = joinedBottom, bottomStart = big)
    } else {
        RoundedCornerShape(topStart = joinedTop, topEnd = big, bottomEnd = big, bottomStart = joinedBottom)
    }
    val time = formatTime(message.timestamp)
    val showName = showSender && !isSelf && firstInRun

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 6.dp)
            .padding(top = if (firstInRun) 6.dp else 1.5.dp)
            // Lambda overloads read the animation in layout/draw only, so an arriving message
            // no longer recomposes its row on every frame.
            .offset { IntOffset(0, offset.roundToPx()) }
            .graphicsLayer { this.alpha = alpha },
        horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start,
    ) {
        Box(
            modifier = Modifier.fillMaxWidth(ChatVisualTokens.BubbleMaxWidthFraction),
            contentAlignment = if (isSelf) Alignment.TopEnd else Alignment.TopStart,
        ) {
            if (message.type == BitchatMessageType.Image) {
                Column(horizontalAlignment = if (isSelf) Alignment.End else Alignment.Start) {
                    if (showName) {
                        SenderName(
                            name = message.sender,
                            color = senderColor,
                            modifier = Modifier.padding(start = 10.dp, bottom = 2.dp),
                        )
                    }
                    ImageMessageItem(
                        path = message.content.trim(),
                        onOpen = onOpenImage,
                        time = time,
                        isOwn = isSelf,
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .clip(shape)
                        .background(container)
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                ) {
                    if (showName) {
                        SenderName(
                            name = message.sender,
                            color = senderColor,
                            modifier = Modifier.padding(bottom = 1.dp),
                        )
                    }
                    when (message.type) {
                        BitchatMessageType.Audio -> {
                            VoiceNoteItem(
                                path = message.content.trim(),
                                messageID = message.id,
                                isOwn = isSelf,
                            )
                            BubbleMeta(time, metaColor, Modifier.align(Alignment.End))
                        }
                        BitchatMessageType.File -> {
                            val path = message.content.trim()
                            val file = remember(path) { File(path) }
                            val sizeBytes = remember(path) { file.length() }
                            FileMessageChip(
                                name = file.name,
                                sizeBytes = sizeBytes,
                                isOwn = isSelf,
                                framed = false,
                            )
                            BubbleMeta(time, metaColor, Modifier.align(Alignment.End))
                        }
                        else -> TextWithMeta(
                            text = message.content,
                            style = ChatVisualTokens.MessageBodyStyle,
                            color = content,
                            meta = { BubbleMeta(time, metaColor) },
                        )
                    }
                }
            }
        }
        if (reactions.isNotEmpty()) {
            Row(
                modifier = Modifier.padding(top = 2.dp, start = 4.dp, end = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                reactions.forEach { reaction -> ReactionChip(reaction) }
            }
        }
    }
}

@Composable
private fun SenderName(name: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = name,
        style = ChatVisualTokens.SenderStyle,
        color = color,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier,
    )
}

@Composable
private fun BubbleMeta(time: String, color: Color, modifier: Modifier = Modifier) {
    Text(
        text = time,
        style = ChatVisualTokens.TimestampStyle,
        color = color,
        maxLines = 1,
        modifier = modifier,
    )
}

/** `👍 2` as a small pill under the bubble; counts only where more than one person agrees. */
@Composable
private fun ReactionChip(reaction: MessageReaction) {
    Text(
        text = if (reaction.count > 1) "${reaction.emoji} ${reaction.count}" else reaction.emoji,
        style = ChatVisualTokens.SystemActionStyle.copy(fontSize = 11.sp, lineHeight = 14.sp),
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        modifier = Modifier
            .clip(CircleShape)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
            .padding(horizontal = 6.dp, vertical = 1.dp),
    )
}

/**
 * Message text with its time tucked into the bottom-right of the last line when it fits, and
 * on a line of its own when it does not, so short messages stay one line tall.
 */
@Composable
private fun TextWithMeta(
    text: String,
    style: TextStyle,
    color: Color,
    meta: @Composable () -> Unit,
) {
    // Written by the text's own measure pass and read right after it in the same pass.
    val textLayout = remember { arrayOfNulls<TextLayoutResult>(1) }
    Layout(
        content = {
            Text(text = text, style = style, color = color, onTextLayout = { textLayout[0] = it })
            meta()
        }
    ) { measurables, constraints ->
        val gap = 6.dp.roundToPx()
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val textPlaceable = measurables[0].measure(loose)
        val metaPlaceable = measurables[1].measure(Constraints(maxWidth = loose.maxWidth))
        val layout = textLayout[0]
        val lastLineWidth = if (layout != null && layout.lineCount > 0) {
            val line = layout.lineCount - 1
            ceil(layout.getLineRight(line) - layout.getLineLeft(line)).toInt()
        } else {
            textPlaceable.width
        }
        val inlineWidth = lastLineWidth + gap + metaPlaceable.width
        val inline = inlineWidth <= loose.maxWidth
        val width = if (inline) maxOf(textPlaceable.width, inlineWidth) else maxOf(textPlaceable.width, metaPlaceable.width)
        val height = if (inline) textPlaceable.height else textPlaceable.height + metaPlaceable.height
        layout(width.coerceAtMost(loose.maxWidth), height) {
            textPlaceable.placeRelative(0, 0)
            metaPlaceable.placeRelative(width.coerceAtMost(loose.maxWidth) - metaPlaceable.width, height - metaPlaceable.height)
        }
    }
}

internal fun unreadDescription(count: Int): String =
    if (count == 1) "1 unread message" else "$count unread messages"

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun formatTime(date: Date): String = timeFormat.format(date)
