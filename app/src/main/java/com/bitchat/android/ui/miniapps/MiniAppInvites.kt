package com.bitchat.android.ui.miniapps

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperElevation
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.paperSurface
import com.bitchat.android.miniapps.LibraryApp
import com.bitchat.android.miniapps.MiniAppCoordinator
import com.bitchat.android.miniapps.MiniAppSessionState
import com.bitchat.android.miniapps.PinnedMiniApp
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MiniAppInvite
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.ConversationPerson
import com.bitchat.android.ui.PaperMessageFrame
import com.bitchat.android.ui.theme.LocalPaperPalette
import java.text.SimpleDateFormat

/**
 * What the mini apps know a private chat by, or null for a chat that has none: they need the
 * other person's mesh identity, which nobody from a location channel or another Nostr client has.
 */
internal fun miniAppConversationOf(peerID: String, person: ConversationPerson): String? = when {
    GroupIds.isGroup(peerID) -> peerID
    person.isLocationContact || person.isStandardNostrContact -> null
    else -> person.fingerprint?.lowercase()?.let(MiniAppCoordinator::directConversation)
}

/** What the invites of an open chat need. */
@Immutable
internal class MiniAppInvites(
    private val conversationID: String,
    private val sessions: Map<String, MiniAppSessionState>,
    private val apps: List<LibraryApp>,
    private val onOpen: (invite: String, host: String?) -> Unit
) {
    fun state(invite: MiniAppInvite): MiniAppSessionState =
        sessions[MiniAppCoordinator.sessionKey(conversationID, invite.sessionHex)] ?: MiniAppSessionState()

    /** The app, if we have it. */
    fun app(invite: MiniAppInvite): LibraryApp? = apps.firstOrNull { it.hashHex == invite.appHex }

    fun open(message: BitchatMessage, invite: MiniAppInvite, isOwn: Boolean) =
        onOpen(invite.encode(), if (isOwn) null else message.senderPeerID)

    fun open(pinned: PinnedMiniApp) = onOpen(pinned.invite, pinned.host)
}

/** Null where an invite cannot be opened. */
internal val LocalMiniAppInvites = staticCompositionLocalOf<MiniAppInvites?> { null }

@Composable
internal fun rememberMiniAppInvites(
    conversationID: String?,
    viewModel: ChatViewModel,
    onOpen: (invite: String, host: String?) -> Unit
): MiniAppInvites? {
    val sessions by viewModel.miniApps.sessions.collectAsStateWithLifecycle()
    val apps by viewModel.miniApps.apps.collectAsStateWithLifecycle()
    val currentOnOpen by rememberUpdatedState(onOpen)
    return remember(conversationID, sessions, apps) {
        conversationID?.let { MiniAppInvites(it, sessions, apps) { invite, host -> currentOnOpen(invite, host) } }
    }
}

/** A message that invites to a mini app: a ticket that opens it. */
@Composable
internal fun MiniAppInviteMessage(
    message: BitchatMessage,
    invite: MiniAppInvite,
    myPeerID: String,
    showSender: Boolean,
    timeFormatter: SimpleDateFormat,
    onNicknameClick: ((String) -> Unit)?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val invites = LocalMiniAppInvites.current
    val isSelf = message.isFromSelf(myPeerID)
    PaperMessageFrame(
        message = message,
        myPeerID = myPeerID,
        showSender = showSender,
        timeFormatter = timeFormatter,
        onNicknameClick = onNicknameClick,
        onLongPress = onLongPress,
        modifier = modifier,
        card = false,
        below = {
            MiniAppTicket(
                invite = invite,
                name = invites?.app(invite)?.shownName() ?: invite.name,
                state = invites?.state(invite) ?: MiniAppSessionState(),
                isOwn = isSelf,
                onOpen = if (invites != null && invite.isSupported) {
                    { invites.open(message, invite, isSelf) }
                } else {
                    null
                },
                onLongPress = onLongPress
            )
        }
    ) {}
}

@Composable
internal fun MiniAppTicket(
    invite: MiniAppInvite,
    name: String,
    state: MiniAppSessionState,
    isOwn: Boolean,
    onOpen: (() -> Unit)?,
    onLongPress: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    val status = when {
        !invite.isSupported -> stringResource(R.string.mini_app_needs_update)
        state.hasNews && state.isOpened -> stringResource(R.string.mini_app_news)
        state.participants.isNotEmpty() ->
            pluralStringResource(R.plurals.mini_app_joined, state.participants.size, state.participants.size)
        else -> stringResource(R.string.mini_app)
    }
    val action = stringResource(if (isOwn || state.isOpened) R.string.mini_app_open else R.string.join)
    val description = stringResource(R.string.mini_app_preview, name)
    val isLargeText = LocalDensity.current.fontScale > 1.3f
    // The whole ticket is one target already.
    val button: @Composable () -> Unit = {
        PaperReveal(onOpen, modifier = Modifier.clearAndSetSemantics {}) { open ->
            PaperButton(text = action, onClick = open, compact = true)
        }
    }
    Row(
        modifier = modifier
            .widthIn(min = 232.dp, max = 320.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.3f))
            .paperSurface(palette = palette, shape = PaperShapes.CardSmall, elevation = PaperElevation.Raised)
            .combinedClickable(
                onClick = { onOpen?.invoke() },
                onClickLabel = action.takeIf { onOpen != null },
                onLongClick = onLongPress
            )
            .semantics(mergeDescendants = true) { contentDescription = "$description, $status" }
            .padding(12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        MiniAppIcon(invite.icon, size = 44.dp)
        Column(modifier = Modifier.weight(1f).clearAndSetSemantics {}, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                text = name,
                style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Content),
                color = palette.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            PaperSwap(status) { shown ->
                Text(
                    text = shown,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            // Side by side, large text would be squeezed to a word a line.
            if (isLargeText) Box(Modifier.padding(top = 8.dp)) { button() }
        }
        if (!isLargeText) button()
    }
}

/** The picture an app gave itself, on a tile, or a gamepad if it has none. */
@Composable
internal fun MiniAppIcon(icon: String, size: Dp, modifier: Modifier = Modifier) {
    val palette = LocalPaperPalette.current
    Box(
        modifier = modifier
            .size(size)
            .clip(PaperShapes.Chip)
            // Some emoji are black, so in the dark they need a lighter tile.
            .background(if (palette.isDark && icon.isNotEmpty()) lerp(palette.sunken, palette.ink, 0.75f) else palette.sunken)
            .clearAndSetSemantics {},
        contentAlignment = Alignment.Center
    ) {
        if (icon.isEmpty()) {
            Icon(PaperIcons.Gamepad, contentDescription = null, tint = palette.ink, modifier = Modifier.size(size / 2))
        } else {
            // A picture, so it keeps its size when text gets larger.
            val fontSize = with(LocalDensity.current) { (size * 0.52f).toSp() }
            Text(text = icon, fontSize = fontSize, lineHeight = fontSize * 1.2f, letterSpacing = 0.sp, maxLines = 1)
        }
    }
}
