package com.bitchat.watch.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.model.miniAppInvite
import com.bitchat.android.model.remoteMedia
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.ui.peerIdentityForMessage
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.ui.media.FileMessageChip
import com.bitchat.watch.ui.media.FullScreenImageViewer
import com.bitchat.watch.ui.media.ImageMessageItem
import com.bitchat.watch.ui.media.VoiceNoteItem
import com.bitchat.watch.ui.theme.ChatVisualTokens
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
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
            ) TapSafeLiveTarget({ payload -> mesh.sendVoiceFrame(null, payload) }) else null
            com.bitchat.android.features.voice.VoiceRecorder(context, target)
        }
    ) { path -> mesh?.let { sendVoiceNote(it, null, path) } }

    // The recording view and the image viewer own the whole screen; the home pager must not
    // turn them into a page swipe.
    val horizontalGestureActive = voice.isOpen || viewerPath != null
    LaunchedEffect(horizontalGestureActive) { onHorizontalGestureActive(horizontalGestureActive) }
    // The pager outlives this page and must not stay locked without it.
    DisposableEffect(Unit) { onDispose { onHorizontalGestureActive(false) } }

    ChatScaffold(
        timeline = messages,
        myPeerID = myPeerID,
        emptyText = "No messages yet\nSay hi to the mesh",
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
            targetValue = if (expanded) 14.dp else 12.dp,
            animationSpec = spec,
            label = "hdrIcon",
        )
    val titleSize by
        androidx.compose.animation.core.animateFloatAsState(
            targetValue = if (expanded) 14f else 12f,
            animationSpec = androidx.compose.animation.core.tween(BitchatMotion.STANDARD_MS),
            label = "hdrTitle",
        )

    // The entire header region opens the People screen. When there are unread DMs the
    // title gives way so the people and mail icons (with counts) fit side by side on the
    // round screen instead of clipping at the edges.
    WearChatHeader(
        fontSize = titleSize,
        onClickLabel = "Open people",
        onClick = onOpenPeople,
    ) {
        WearReveal(
            visible = unreadDms == 0,
            modifier = Modifier.weight(1f, fill = false),
            style = PaperRevealStyle.Inline,
        ) {
            Text(
                text = "bitchat",
                style = MaterialTheme.typography.titleSmall,
                fontSize = titleSize.sp,
                lineHeight = (titleSize * 1.3f).sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(end = 2.dp),
            )
        }
        Icon(
            imageVector = WearGlyphs.Users,
            contentDescription = "People",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(iconSize),
        )
        Text(
            text = if (peerCount > 99) "99+" else "$peerCount",
            style = ChatVisualTokens.MonoValueStyle,
            lineHeight = (titleSize * 1.3f).sp,
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp).easedCountWidth(),
        )
        WearReveal(unreadDms.takeIf { it > 0 }, style = PaperRevealStyle.Inline) { count ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = WearGlyphs.Mail,
                    contentDescription = unreadDescription(count),
                    tint = LocalPaperPalette.current.accentOrange,
                    modifier = Modifier.padding(start = 6.dp).size(iconSize),
                )
                Text(
                    text = if (count > 99) "99+" else "$count",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 12.sp,
                    lineHeight = (titleSize * 1.3f).sp,
                    maxLines = 1,
                    color = LocalPaperPalette.current.accentOrange,
                    modifier = Modifier.padding(start = 2.dp).easedCountWidth(),
                )
            }
        }
    }
}

@Composable
fun MessageItem(
    message: BitchatMessage,
    myPeerID: String,
    onOpenImage: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    /** Whether the sender and time stand above it; not when it goes on with the run before it. */
    startsRun: Boolean = true,
    animateAppear: Boolean = true,
    reactions: List<MessageReaction> = emptyList()
) {
    val palette = LocalPaperPalette.current
    if (message.isAppNotice) {
        Text(
            text = message.content,
            style = ChatVisualTokens.HintStyle,
            color = palette.inkFaint,
            textAlign = TextAlign.Center,
            modifier = modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp)
        )
        return
    }
    val isSelf = message.isFromSelf(myPeerID)
    val senderColor = when {
        isSelf -> palette.accentOrange
        else -> colorForPeer(peerIdentityForMessage(message), palette)
    }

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

    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 1.dp)
            // Lambda overloads read the animation in layout/draw only, so an arriving message
            // no longer recomposes its row on every frame.
            .offset { IntOffset(0, offset.roundToPx()) }
            .graphicsLayer { this.alpha = alpha }
    ) {
        WearReveal(startsRun) {
            Row(
                modifier = Modifier.padding(top = RunGap),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(SenderDotSize).background(senderColor, CircleShape))
                Text(
                    text = if (isSelf) "you" else message.sender,
                    style = ChatVisualTokens.SenderStyle,
                    color = senderColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 5.dp).weight(1f, fill = false)
                )
                Text(
                    text = formatTime(message.timestamp),
                    style = ChatVisualTokens.TimestampStyle,
                    color = palette.inkFaint,
                    modifier = Modifier.padding(start = 7.dp)
                )
            }
        }
        val remote = message.remoteMedia
        val miniApp = message.miniAppInvite
        if (miniApp != null) {
            // The watch has no browser engine to run it.
            FileMessageChip(name = miniApp.name, detail = "Open on phone")
        } else if (remote != null) {
            // Its file is on the internet, where the watch never goes.
            FileMessageChip(name = remoteMediaLabel(message.type), detail = "Open on phone")
        } else when (message.type) {
            BitchatMessageType.Image -> ImageMessageItem(
                path = message.content.trim(),
                onOpen = onOpenImage
            )
            BitchatMessageType.Audio -> VoiceNoteItem(
                path = message.content.trim(),
                messageID = message.id
            )
            // The watch has no video player; a video reads as an attachment chip.
            BitchatMessageType.File, BitchatMessageType.Video -> {
                val path = message.content.trim()
                val file = remember(path) { File(path) }
                val sizeBytes = remember(path) { file.length() }
                FileMessageChip(name = file.name, sizeBytes = sizeBytes)
            }
            BitchatMessageType.Message -> Text(
                text = message.content,
                style = ChatVisualTokens.MessageBodyStyle,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.padding(top = 1.dp)
            )
        }
        WearReveal(isSelf && message.deliveryStatus is DeliveryStatus.Failed) {
            Text(
                text = "Not delivered",
                style = ChatVisualTokens.TimestampStyle,
                color = palette.accentRed,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
        WearReveal(reactions.takeIf { it.isNotEmpty() }) {
            Text(
                text = reactionLine(it),
                style = ChatVisualTokens.TimestampStyle,
                color = palette.inkFaint,
                modifier = Modifier.padding(top = 2.dp).wearEasedTextHeight()
            )
        }
    }
}

private fun remoteMediaLabel(type: BitchatMessageType): String = when (type) {
    BitchatMessageType.Image -> "Photo"
    BitchatMessageType.Audio -> "Voice message"
    BitchatMessageType.Video -> "Video"
    else -> "File"
}

/** Air above the first message of a run. */
private val RunGap = 5.dp
private val SenderDotSize = 6.dp

/** `👍 2  ❤️` — counts only where more than one person agrees. */
internal fun reactionLine(reactions: List<MessageReaction>): String =
    reactions.joinToString("  ") { if (it.count > 1) "${it.emoji} ${it.count}" else it.emoji }

internal fun unreadDescription(count: Int): String =
    if (count == 1) "1 unread message" else "$count unread messages"

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun formatTime(date: Date): String = timeFormat.format(date)
