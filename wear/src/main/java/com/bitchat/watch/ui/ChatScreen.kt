package com.bitchat.watch.ui

import androidx.compose.foundation.focusable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.wear.compose.foundation.rotary.RotaryScrollableDefaults
import androidx.wear.compose.foundation.rotary.rotaryScrollable
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.items
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.Text
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageReaction
import com.bitchat.android.services.AppStateStore
import com.bitchat.watch.mesh.WearMeshHolder
import com.bitchat.watch.ui.media.FileMessageChip
import com.bitchat.watch.ui.media.FullScreenImageViewer
import com.bitchat.watch.ui.media.ImageMessageItem
import com.bitchat.watch.ui.media.VoiceNoteItem
import com.bitchat.android.ui.peerIdentityForMessage
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.BitchatPalette
import com.bitchat.watch.ui.theme.ChatVisualTokens
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(
    appStateStore: AppStateStore,
    chatState: WearChatState,
    meshHolder: WearMeshHolder,
    liveVoiceManager: com.bitchat.android.features.voice.LiveVoiceManager,
    voiceWaveformCache: com.bitchat.android.features.voice.VoiceWaveformCache,
    active: Boolean = true,
    onOpenPeople: () -> Unit,
    onOpenTextInput: () -> Unit,
    onHorizontalGestureActive: (Boolean) -> Unit = {},
) {
    val context = LocalContext.current
    val messages by appStateStore.publicMessages.collectAsState()
    val peers by appStateStore.peers.collectAsState()
    val unreadDms by chatState.unreadDms.collectAsState()
    val mesh = meshHolder.peek()
    val myPeerID = mesh?.myPeerID ?: ""
    var viewerPath by remember { mutableStateOf<String?>(null) }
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
    ) { path -> mesh?.let { sendVoiceNote(appStateStore, it, it.nickname, null, path, it::sendFilePrivateEncrypted) } }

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
        nickname = appStateStore.nickname.collectAsState().value,
        emptyText = "No messages yet\nSay hi to the mesh",
        voice = voice,
        liveVoiceManager = liveVoiceManager,
        voiceWaveformCache = voiceWaveformCache,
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
        if (unreadDms == 0) {
            Text(
                text = "bitchat",
                style = MaterialTheme.typography.titleSmall,
                fontSize = titleSize.sp,
                lineHeight = (titleSize * 1.3f).sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false).padding(end = 2.dp),
            )
        }
        Icon(
            imageVector = Icons.Filled.People,
            contentDescription = "People",
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(iconSize),
        )
        Text(
            text = if (peerCount > 99) "99+" else "$peerCount",
            style = MaterialTheme.typography.bodySmall,
            fontSize = 12.sp,
            lineHeight = (titleSize * 1.3f).sp,
            maxLines = 1,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 2.dp),
        )
        if (unreadDms > 0) {
            Icon(
                imageVector = Icons.Filled.MailOutline,
                contentDescription = unreadDescription(unreadDms),
                tint = LocalBitchatPalette.current.accentOrange,
                modifier = Modifier.padding(start = 6.dp).size(iconSize),
            )
            Text(
                text = if (unreadDms > 99) "99+" else "$unreadDms",
                style = MaterialTheme.typography.bodySmall,
                fontSize = 12.sp,
                lineHeight = (titleSize * 1.3f).sp,
                maxLines = 1,
                color = LocalBitchatPalette.current.accentOrange,
                modifier = Modifier.padding(start = 2.dp),
            )
        }
    }
}

/**
 * The sender's name color: orange for this watch, otherwise the peer's identity color, keyed the
 * same way as on the phone and iOS so a nickname change never recolors a peer.
 */
internal fun messageSenderColor(
    message: BitchatMessage,
    myPeerID: String,
    palette: BitchatPalette,
): Color =
    if (message.senderPeerID == myPeerID) {
        palette.accentOrange
    } else {
        colorForPeer(peerIdentityForMessage(message).stableKey, palette)
    }

@Composable
fun MessageItem(
    message: BitchatMessage,
    myPeerID: String,
    liveVoiceManager: com.bitchat.android.features.voice.LiveVoiceManager,
    voiceWaveformCache: com.bitchat.android.features.voice.VoiceWaveformCache,
    onOpenImage: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    animateAppear: Boolean = true,
    reactions: List<MessageReaction> = emptyList()
) {
    val palette = LocalBitchatPalette.current
    val isSelf = message.senderPeerID == myPeerID
    val senderColor = messageSenderColor(message, myPeerID, palette)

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
            .padding(horizontal = 14.dp, vertical = 3.dp)
            // Lambda overloads read the animation in layout/draw only, so an arriving message
            // no longer recomposes its row on every frame.
            .offset { IntOffset(0, offset.roundToPx()) }
            .graphicsLayer { this.alpha = alpha }
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = if (isSelf) "you" else message.sender,
                style = ChatVisualTokens.SenderStyle,
                color = senderColor,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            Text(
                text = "  ${formatTime(message.timestamp)}",
                style = ChatVisualTokens.TimestampStyle,
                color = palette.textTertiary
            )
        }
        when (message.type) {
            BitchatMessageType.Image -> ImageMessageItem(
                path = message.content.trim(),
                onOpen = onOpenImage
            )
            BitchatMessageType.Audio -> VoiceNoteItem(
                path = message.content.trim(),
                liveVoiceManager = liveVoiceManager,
                voiceWaveformCache = voiceWaveformCache,
                messageID = message.id
            )
            BitchatMessageType.File -> {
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
        if (reactions.isNotEmpty()) {
            Text(
                text = reactionLine(reactions),
                style = ChatVisualTokens.TimestampStyle,
                color = palette.textTertiary,
                modifier = Modifier.padding(top = 2.dp)
            )
        }
    }
}

/** `👍 2  ❤️` — counts only where more than one person agrees. */
internal fun reactionLine(reactions: List<MessageReaction>): String =
    reactions.joinToString("  ") { if (it.count > 1) "${it.emoji} ${it.count}" else it.emoji }

internal fun unreadDescription(count: Int): String =
    if (count == 1) "1 unread message" else "$count unread messages"

private val timeFormat = SimpleDateFormat("HH:mm", Locale.getDefault())

private fun formatTime(date: Date): String = timeFormat.format(date)
