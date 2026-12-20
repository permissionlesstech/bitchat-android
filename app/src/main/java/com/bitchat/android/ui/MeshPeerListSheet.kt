package com.bitchat.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.R
import android.text.format.DateUtils
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.polished.BitchatTextButton
import com.bitchat.android.core.ui.component.polished.BitchatTextField
import com.bitchat.android.core.ui.component.polished.CircleIconButton
import com.bitchat.android.core.ui.component.polished.EmptyState
import com.bitchat.android.core.ui.component.polished.GroupedDivider
import com.bitchat.android.core.ui.component.polished.IconTile
import com.bitchat.android.core.ui.component.polished.SectionTitle
import com.bitchat.android.ui.theme.BitchatMonoFontFamily
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.BitchatSheetCenterTopBar
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.favorites.FavoriteRelationship
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.ui.theme.BASE_FONT_SIZE
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.util.hexEncodedString
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay


/**
 * Sheet components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MeshPeerListSheet(
    isPresented: Boolean,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit,
    onShowVerification: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val selectedPrivatePeer by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val unreadChannelMessages by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    val unreadPrivateMessages by viewModel.unreadPrivateMessages.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val unseenGroupIDs by viewModel.unseenGroupIDs.collectAsStateWithLifecycle()
    var showNewGroupSheet by remember { mutableStateOf(false) }
    val peerNicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val peerRSSI by viewModel.peerRSSI.collectAsStateWithLifecycle()
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val geohashPeople by viewModel.geohashPeople.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val conversationStoreState by viewModel.conversationStoreState.collectAsStateWithLifecycle()
    val peerDirect by viewModel.peerDirect.collectAsStateWithLifecycle()
    val geohashPeopleCount = geohashPeople.size
    val wifiAwareConnected by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers.collectAsStateWithLifecycle()
    val wifiAwarePeerIDs = remember(wifiAwareConnected) { wifiAwareConnected.keys.toSet() }
    val directPeerIdentityIDs = remember(peerDirect) {
        peerDirect
            .asSequence()
            .filter { (_, isDirect) -> isDirect }
            .mapTo(mutableSetOf()) { (peerID, _) -> peerID.lowercase() }
    }
    val wifiAwareIdentityIDs = remember(wifiAwarePeerIDs) {
        wifiAwarePeerIDs.mapTo(mutableSetOf()) { it.lowercase() }
    }
    val conversationIdentityAliases = remember(conversations) {
        conversations
            .flatMapTo(mutableSetOf()) { it.identityAliases }
    }
    val visibleConnectedPeers = connectedPeers.filterNot { peerID ->
        val aliases = runCatching {
            ContactDirectory.aliasesForConversation(peerID)
        }.getOrDefault(setOf(peerID))
        aliases.any { it.lowercase() in conversationIdentityAliases }
    }
    var pendingConversationDelete by remember {
        mutableStateOf<ConversationSummary?>(null)
    }
    var conversationQuery by rememberSaveable { mutableStateOf("") }
    val filteredConversations = remember(conversations, conversationQuery) {
        val query = conversationQuery.trim()
        if (query.isEmpty()) conversations else conversations.filter { conversation ->
            conversation.displayName.contains(query, ignoreCase = true) ||
                conversation.latestMessagePreview.contains(query, ignoreCase = true) ||
                conversation.draft?.contains(query, ignoreCase = true) == true
        }
    }
    val onlineConversations = remember(filteredConversations) {
        filteredConversations.filter(ConversationSummary::isConnected)
    }
    val offlineConversations = remember(filteredConversations) {
        filteredConversations.filterNot(ConversationSummary::isConnected)
    }
    val sheetScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }

    // Bottom sheet state
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true
    )

    // Scroll state for animated top bar
    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 0.95f else 0f,
        label = "topBarAlpha"
    )

    if (isPresented) {
        BitchatBottomSheet(
            modifier = modifier,
            onDismissRequest = onDismiss,
            sheetState = sheetState,
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = 72.dp, bottom = 32.dp)
                ) {
                    val peopleCount = when (selectedLocationChannel) {
                        is ChannelID.Location -> geohashPeopleCount
                        else -> visibleConnectedPeers.count { it != viewModel.myPeerID }
                    }

                    item(key = "private_conversations_header") {
                        NetworkGroupLabel(
                            text = stringResource(R.string.conversations),
                            top = 8.dp
                        )
                    }

                    if (conversations.size >= CONVERSATION_SEARCH_THRESHOLD) {
                        item(key = "private_conversations_search") {
                            BitchatTextField(
                                value = conversationQuery,
                                onValueChange = { conversationQuery = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = AboutHorizontalPadding)
                                    .padding(bottom = 8.dp),
                                placeholder = stringResource(R.string.search_conversations),
                                leadingIcon = {
                                    Icon(
                                        Icons.Outlined.Search,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                trailingIcon = if (conversationQuery.isNotEmpty()) {
                                    {
                                        CircleIconButton(
                                            icon = Icons.Outlined.Close,
                                            contentDescription = stringResource(R.string.clear),
                                            onClick = { conversationQuery = "" },
                                            size = 22.dp,
                                            iconSize = 14.dp,
                                            containerColor = LocalBitchatPalette.current.textTertiary
                                                .copy(alpha = 0.35f),
                                            contentColor = MaterialTheme.colorScheme.onSurface
                                        )
                                    }
                                } else {
                                    null
                                }
                            )
                        }
                    }

                    when {
                        conversationStoreState is
                            com.bitchat.android.services.ConversationStoreState.Loading &&
                            conversations.isEmpty() -> {
                            item(key = "private_conversations_loading") {
                                NetworkCard() {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 64.dp)
                                            .padding(horizontal = 16.dp, vertical = 14.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(20.dp),
                                            strokeWidth = 2.dp
                                        )
                                        Text(
                                            text = stringResource(R.string.loading_conversations),
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }

                        conversationStoreState is
                            com.bitchat.android.services.ConversationStoreState.Error &&
                            conversations.isEmpty() -> {
                            item(key = "private_conversations_error") {
                                NetworkCard() {
                                    EmptyState(
                                        icon = Icons.Outlined.ErrorOutline,
                                        title = stringResource(R.string.conversation_storage_error)
                                    )
                                }
                            }
                        }

                        conversations.isEmpty() -> {
                            item(key = "private_conversations_empty") {
                                NetworkCard() {
                                    EmptyState(
                                        icon = Icons.Outlined.ChatBubbleOutline,
                                        title = stringResource(R.string.no_conversations_yet)
                                    )
                                }
                            }
                        }

                        filteredConversations.isEmpty() -> {
                            item(key = "private_conversations_no_results") {
                                NetworkCard() {
                                    EmptyState(
                                        icon = Icons.Outlined.SearchOff,
                                        title = stringResource(R.string.no_conversation_results)
                                    )
                                }
                            }
                        }
                    }

                    if (onlineConversations.isNotEmpty()) {
                        itemsIndexed(
                            items = onlineConversations,
                            key = { _, conversation ->
                                "conversation:${conversation.conversationID}"
                            }
                        ) { index, conversation ->
                            ConversationSwipeItem(
                                conversation = conversation,
                                directPeerIdentityIDs = directPeerIdentityIDs,
                                wifiAwareIdentityIDs = wifiAwareIdentityIDs,
                                viewModel = viewModel,
                                isFirst = index == 0,
                                isLast = index == onlineConversations.lastIndex,
                                onPrivateChatStart = { conversationID ->
                                    viewModel.showPrivateChatSheet(conversationID)
                                    onDismiss()
                                },
                                onDeleteRequested = { pendingConversationDelete = it },
                                onReadStateRequested = { item, isRead ->
                                    sheetScope.launch {
                                        viewModel.setConversationRead(item.conversationID, isRead)
                                    }
                                },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }

                    if (offlineConversations.isNotEmpty()) {
                        // Online conversations lead under the section title; offline ones get a
                        // sub-label only when there is something above them to separate from.
                        if (onlineConversations.isNotEmpty()) {
                            item(key = "private_conversations_offline_label") {
                                NetworkGroupLabel(
                                    text = stringResource(R.string.offline_conversations),
                                    top = 16.dp
                                )
                            }
                        }
                        itemsIndexed(
                            items = offlineConversations,
                            key = { _, conversation ->
                                "conversation:${conversation.conversationID}"
                            }
                        ) { index, conversation ->
                            ConversationSwipeItem(
                                conversation = conversation,
                                directPeerIdentityIDs = directPeerIdentityIDs,
                                wifiAwareIdentityIDs = wifiAwareIdentityIDs,
                                viewModel = viewModel,
                                isFirst = index == 0,
                                isLast = index == offlineConversations.lastIndex,
                                onPrivateChatStart = { conversationID ->
                                    viewModel.showPrivateChatSheet(conversationID)
                                    onDismiss()
                                },
                                onDeleteRequested = { pendingConversationDelete = it },
                                onReadStateRequested = { item, isRead ->
                                    sheetScope.launch {
                                        viewModel.setConversationRead(item.conversationID, isRead)
                                    }
                                },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }

                    // Channels section
                    if (joinedChannels.isNotEmpty()) {
                        item(key = "channels_section") {
                            Column {
                                NetworkGroupLabel(text = stringResource(R.string.channels))
                                NetworkCard() {
                                    Column {
                                        joinedChannels.toList().forEachIndexed { index, channel ->
                                            if (index > 0) GroupedDivider(startInset = ChannelRowDividerInset)
                                            val isSelected = channel == currentChannel
                                            val unreadCount = unreadChannelMessages[channel] ?: 0
                                            ChannelRow(
                                                channel = channel,
                                                isSelected = isSelected,
                                                unreadCount = unreadCount,
                                                colorScheme = colorScheme,
                                                onChannelClick = {
                                                    if (channel.startsWith("@")) {
                                                        val peerName = channel.removePrefix("@")
                                                        val peerID =
                                                            peerNicknames.entries.firstOrNull { it.value == peerName }?.key
                                                        if (peerID != null) {
                                                            viewModel.showPrivateChatSheet(peerID)
                                                            onDismiss()
                                                        }
                                                    } else {
                                                        viewModel.switchToChannel(channel)
                                                        onDismiss()
                                                    }
                                                },
                                                onLeaveChannel = {
                                                    viewModel.leaveChannel(channel)
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    // People / geohash participants
                    item(key = "people_section") {
                        when (selectedLocationChannel) {
                            is ChannelID.Location -> {
                                GeohashPeopleList(
                                    viewModel = viewModel,
                                    onTapPerson = onDismiss,
                                    excludedIdentityAliases = conversationIdentityAliases
                                )
                            }

                            else -> {
                                PeopleSection(
                                    connectedPeers = visibleConnectedPeers,
                                    peerNicknames = peerNicknames,
                                    peerRSSI = peerRSSI,
                                    nickname = nickname,
                                    colorScheme = colorScheme,
                                    selectedPrivatePeer = selectedPrivatePeer,
                                    wifiAwarePeerIDs = wifiAwarePeerIDs,
                                    peopleCount = peopleCount,
                                    excludedIdentityAliases = conversationIdentityAliases,
                                    viewModel = viewModel,
                                    onPrivateChatStart = { peerID ->
                                        viewModel.showPrivateChatSheet(peerID)
                                        onDismiss()
                                    }
                                )
                            }
                        }
                    }

                    if (selectedLocationChannel !is ChannelID.Location &&
                        bridgeUiState.participants.isNotEmpty()
                    ) {
                        item(key = "bridged_people_section") {
                            BridgedPeopleSection(
                                participants = bridgeUiState.participants
                            )
                        }
                    }

                    if (selectedLocationChannel !is ChannelID.Location) {
                        item(key = "groups_section") {
                            GroupSection(
                                modifier = Modifier.padding(top = 24.dp),
                                groups = groups,
                                myFingerprint = viewModel.getMyFingerprint(),
                                unreadConversationIDs = unreadPrivateMessages + unseenGroupIDs,
                                onGroupClick = { groupPeerID ->
                                    viewModel.showPrivateChatSheet(groupPeerID)
                                    onDismiss()
                                },
                                onNewGroup = { showNewGroupSheet = true }
                            )
                        }
                    }
                }

                // TopBar (animated)
                BitchatSheetTopBar(
                    title = {
                        BitchatSheetTitle(text = stringResource(id = R.string.your_network))
                    },
                    backgroundAlpha = topBarAlpha,
                    actions = {
                        if (selectedLocationChannel !is ChannelID.Location) {
                            CircleIconButton(
                                icon = Icons.Outlined.QrCode,
                                contentDescription = stringResource(R.string.verify_title),
                                onClick = onShowVerification,
                                size = 32.dp,
                                iconSize = 17.dp,
                                contentColor = MaterialTheme.colorScheme.primary
                            )
                        }
                    },
                    onClose = onDismiss,
                )

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(16.dp)
                )
            }
        }

        if (showNewGroupSheet) {
            NewGroupSheet(
                viewModel = viewModel,
                onDismiss = {
                    showNewGroupSheet = false
                    // A created group opens its own chat on top of the timeline.
                    if (viewModel.privateChatSheetPeer.value != null) onDismiss()
                }
            )
        }

        pendingConversationDelete?.let { conversation ->
            val deleteFailedMessage = stringResource(R.string.conversation_delete_failed)
            val deletedMessage = stringResource(
                R.string.conversation_deleted,
                conversation.displayName
            )
            val undoLabel = stringResource(R.string.undo)
            val restoreFailedMessage =
                stringResource(R.string.conversation_restore_failed)
            AlertDialog(
                onDismissRequest = { pendingConversationDelete = null },
                icon = {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = null
                    )
                },
                containerColor = LocalBitchatPalette.current.card,
                iconContentColor = MaterialTheme.colorScheme.error,
                shape = MaterialTheme.shapes.extraLarge,
                title = {
                    Text(
                        text = stringResource(R.string.delete_conversation_title),
                        style = MaterialTheme.typography.titleLarge
                    )
                },
                text = {
                    Text(
                        text = stringResource(
                            R.string.delete_conversation_message,
                            conversation.displayName
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                },
                confirmButton = {
                    BitchatTextButton(
                        text = stringResource(R.string.delete),
                        color = MaterialTheme.colorScheme.error,
                        onClick = {
                            pendingConversationDelete = null
                            sheetScope.launch {
                                val deletion = viewModel.deletePrivateConversation(
                                    conversation.conversationID
                                )
                                if (deletion == null) {
                                    snackbarHostState.showSnackbar(
                                        message = deleteFailedMessage
                                    )
                                    return@launch
                                }
                                val result = snackbarHostState.showSnackbar(
                                    message = deletedMessage,
                                    actionLabel = undoLabel,
                                    withDismissAction = true,
                                    duration = SnackbarDuration.Long
                                )
                                if (result == SnackbarResult.ActionPerformed) {
                                    if (!viewModel.restoreDeletedConversation(deletion)) {
                                        snackbarHostState.showSnackbar(
                                            restoreFailedMessage
                                        )
                                    }
                                }
                            }
                        }
                    )
                },
                dismissButton = {
                    BitchatTextButton(
                        text = stringResource(android.R.string.cancel),
                        color = MaterialTheme.colorScheme.onSurface,
                        onClick = { pendingConversationDelete = null }
                    )
                }
            )
        }
    }
}

/** Icon size for trailing actions on peer rows (matches settings glyph scale). */
private val PeerRowIconSize = 22.dp
private const val CONVERSATION_SEARCH_THRESHOLD = 8

@Composable
private fun ChannelRow(
    channel: String,
    isSelected: Boolean,
    unreadCount: Int,
    colorScheme: ColorScheme,
    onChannelClick: () -> Unit,
    onLeaveChannel: () -> Unit,
) {
    val palette = LocalBitchatPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onChannelClick)
            .heightIn(min = 56.dp)
            .padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconTile(
            icon = Icons.Filled.Tag,
            color = if (isSelected) colorScheme.primary else palette.textTertiary,
            iconTint = if (isSelected) colorScheme.onPrimary else Color.White
        )

        Spacer(modifier = Modifier.width(12.dp))

        Text(
            text = channel.removePrefix("#"),
            style = if (isSelected || unreadCount > 0) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodyLarge
            },
            color = if (isSelected) colorScheme.primary else colorScheme.onSurface,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        UnreadBadge(
            count = unreadCount,
            colorScheme = colorScheme,
            modifier = Modifier.padding(start = 8.dp)
        )

        if (isSelected) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(NetworkSelectedDot)
                    .background(colorScheme.primary, CircleShape)
            )
        }

        CircleIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(R.string.cd_leave_channel),
            onClick = onLeaveChannel,
            size = 28.dp,
            iconSize = 14.dp,
            contentColor = colorScheme.onSurfaceVariant
        )
    }
}

/** Leading avatar slot of conversation and people rows. Matches [PeerAvatar]'s footprint. */
private val NetworkAvatarSlot = 42.dp

/** Divider inset that aligns with the text column of avatar-led rows. */
internal val NetworkRowDividerInset = 16.dp + NetworkAvatarSlot + 12.dp

/** Divider inset for channel rows, aligned with the text after the 30 dp icon tile. */
private val ChannelRowDividerInset = 16.dp + 30.dp + 12.dp

/** Small "you are here" indicator on the selected channel or private chat. */
private val NetworkSelectedDot = 8.dp

/**
 * Rounded grouped card used by every list in the network sheet: separated from the sheet's
 * grouped background by fill, never by an outline.
 */
@Composable
internal fun NetworkCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding)
            .clip(MaterialTheme.shapes.medium)
            .background(LocalBitchatPalette.current.card),
        content = content
    )
}

/** Muted title above a card in the network sheet; [top] is the gap from the previous section. */
@Composable
internal fun NetworkGroupLabel(
    text: String,
    modifier: Modifier = Modifier,
    top: androidx.compose.ui.unit.Dp = 24.dp
) {
    SectionTitle(
        text = text,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding + 4.dp)
            .padding(top = top, bottom = 8.dp)
    )
}

/**
 * Name of a person in a list row, with the optional `#abcd` identity suffix set in mono so it
 * reads as data rather than as part of the name.
 */
@Composable
internal fun NetworkPersonName(
    name: String,
    suffix: String,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.onSurface,
    emphasized: Boolean = false,
    trailingLabel: String? = null
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = name,
            style = if (emphasized) {
                MaterialTheme.typography.titleSmall
            } else {
                MaterialTheme.typography.bodyLarge
            },
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f, fill = false)
        )
        if (suffix.isNotEmpty()) {
            Text(
                text = suffix,
                style = MaterialTheme.typography.bodySmall,
                fontFamily = BitchatMonoFontFamily,
                color = LocalBitchatPalette.current.textTertiary,
                maxLines = 1,
                modifier = Modifier.padding(start = 4.dp)
            )
        }
        if (trailingLabel != null) {
            Text(
                text = trailingLabel,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1
            )
        }
    }
}



@Composable
fun PeopleSection(
    modifier: Modifier  = Modifier,
    connectedPeers: List<String>,
    peerNicknames: Map<String, String>,
    peerRSSI: Map<String, Int>,
    nickname: String,
    colorScheme: ColorScheme,
    selectedPrivatePeer: String?,
    wifiAwarePeerIDs: Set<String> = emptySet(),
    peopleCount: Int = 0,
    excludedIdentityAliases: Set<String> = emptySet(),
    viewModel: ChatViewModel,
    onPrivateChatStart: (String) -> Unit
) {
    val context = LocalContext.current
    val identityStateManager = remember(context) {
        SecureIdentityStateManager(context.applicationContext)
    }

    val palette = LocalBitchatPalette.current

    Column(modifier = modifier) {
        NetworkGroupLabel(text = stringResource(R.string.people_count_title, peopleCount))

        NetworkCard() {
            Column {

        // Observe reactive state for favorites and fingerprints
        val hasUnreadPrivateMessages by viewModel.unreadPrivateMessages.collectAsStateWithLifecycle()
        val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
        val favoritePeers by viewModel.favoritePeers.collectAsStateWithLifecycle()
        val peerFavoritedUs by viewModel.peerFavoritedUs.collectAsStateWithLifecycle()
        val peerFingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
        val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()

        // Reactive favorite computation for all peers
        val peerFavoriteStates = remember(favoritePeers, peerFingerprints, connectedPeers) {
            connectedPeers.associateWith { peerID ->
                val fingerprint = peerFingerprints[peerID]
                if (fingerprint != null) favoritePeers.contains(fingerprint) else viewModel.isFavorite(peerID)
            }
        }

        // Same "they favorited us" signal the private-chat header uses for orange outline stars.
        val peerTheyFavoritedUsStates = remember(peerFavoritedUs, peerFingerprints, connectedPeers) {
            connectedPeers.associateWith { peerID ->
                val fingerprint = peerFingerprints[peerID]
                if (fingerprint != null && peerFavoritedUs.contains(fingerprint)) {
                    true
                } else {
                    try {
                        FavoritesPersistenceService.shared.getFavoriteStatus(peerID)?.theyFavoritedUs == true
                    } catch (_: Exception) {
                        false
                    }
                }
            }
        }

        val peerVerifiedStates = remember(verifiedFingerprints, peerFingerprints, connectedPeers) {
            connectedPeers.associateWith { peerID ->
                viewModel.isPeerVerified(peerID, verifiedFingerprints)
            }
        }

        // Build mapping of connected peerID -> Noise key hex to unify with offline favorites.
        val noiseHexByPeerID: Map<String, String> = connectedPeers.associateWith { pid ->
            try {
                viewModel.getMeshPeerInfo(pid)?.noisePublicKey?.hexEncodedString()
                    ?: identityStateManager.getCachedNoiseKey(pid)
            } catch (_: Exception) { null }
        }.filterValues { it != null }.mapValues { it.value!! }

        val nostrHexByPeerID: Map<String, String> = connectedPeers.associateWith { pid ->
            try {
                FavoritesPersistenceService.shared
                    .findNostrPubkeyForPeerID(pid)
                    ?.let { ContactIdentityResolver.nostrPubkeyHex(it) }
            } catch (_: Exception) { null }
        }.filterValues { it != null }.mapValues { it.value!! }

        val connectedNoiseHexes = noiseHexByPeerID.values.map { it.lowercase() }.toSet()
        val connectedNostrHexes = nostrHexByPeerID.values.map { it.lowercase() }.toSet()

        fun isFavoriteMappedToConnected(favorite: FavoriteRelationship): Boolean {
            val noiseHex = ContactIdentityResolver.noiseKeyHex(favorite.peerNoisePublicKey).lowercase()
            if (connectedNoiseHexes.contains(noiseHex)) return true

            val nostrHex = favorite.peerNostrPublicKey
                ?.let { ContactIdentityResolver.nostrPubkeyHex(it) }
                ?.lowercase()
            return nostrHex != null && connectedNostrHexes.contains(nostrHex)
        }

        Log.d("SidebarComponents", "Recomposing with ${favoritePeers.size} favorites, peer states: $peerFavoriteStates")

        // Smart sorting: unread DMs first, then by most recent DM, then favorites, then alphabetical
        val sortedPeers = connectedPeers.sortedWith(
            compareBy<String> { !hasUnreadPrivateMessages.contains(it) } // Unread DM senders first
            .thenByDescending { privateChats[it]?.maxByOrNull { msg -> msg.timestamp }?.timestamp?.time ?: 0L } // Most recent DM (convert Date to Long)
            .thenBy { !(peerFavoriteStates[it] ?: false) } // Favorites first
            .thenBy { (if (it == viewModel.myPeerID) "You" else (peerNicknames[it] ?: it)).lowercase() } // Alphabetical
        )
        
        // Build a map of base name counts across all people shown in the list (connected + offline + nostr)
        // Helper to compute display name used for a given key
        fun computeDisplayNameForPeerId(key: String): String {
            return if (key == viewModel.myPeerID) "You" else (peerNicknames[key] ?: (privateChats[key]?.lastOrNull()?.sender ?: key.take(12)))
        }

        val baseNameCounts = mutableMapOf<String, Int>()

        // Connected peers
        sortedPeers.forEach { pid ->
            val dn = computeDisplayNameForPeerId(pid)
            val b = canonicalNicknameBase(dn)
            baseNameCounts[b] = (baseNameCounts[b] ?: 0) + 1
        }

        // Offline favorites (exclude ones mapped to connected)
        val offlineFavorites = FavoritesPersistenceService.shared.getOurFavorites()
        offlineFavorites.forEach { fav ->
            val favPeerID = ContactIdentityResolver.noiseKeyHex(fav.peerNoisePublicKey)
            if (
                favPeerID.lowercase() !in excludedIdentityAliases &&
                !isFavoriteMappedToConnected(fav)
            ) {
                val dn = peerNicknames[favPeerID] ?: fav.peerNickname
                val b = canonicalNicknameBase(dn)
                baseNameCounts[b] = (baseNameCounts[b] ?: 0) + 1
            }
        }

        // Every row this card will show, in final order, so the animated list can key on identity
        // and animate reordering. Offline favourites are appended after the connected peers.
        // Collected once for the whole card rather than once per row.
        val directMap by viewModel.peerDirect.collectAsStateWithLifecycle()

        val offlineFavoriteRows = offlineFavorites.filterNot { favorite ->
            val favoriteNoiseKey = ContactIdentityResolver.noiseKeyHex(
                favorite.peerNoisePublicKey
            )
            favoriteNoiseKey.lowercase() in excludedIdentityAliases ||
                isFavoriteMappedToConnected(favorite)
        }
        val rowKeys: List<String> = sortedPeers +
            offlineFavoriteRows.map { ContactIdentityResolver.noiseKeyHex(it.peerNoisePublicKey) }

        if (connectedPeers.isEmpty()) {
            if (offlineFavoriteRows.isEmpty()) {
                EmptyState(
                    icon = Icons.Outlined.PeopleOutline,
                    title = stringResource(id = R.string.no_one_connected)
                )
            } else {
                // Offline favourites follow, so a compact line is enough to explain the gap.
                Text(
                    text = stringResource(id = R.string.no_one_connected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = palette.textTertiary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp)
                )
                GroupedDivider(startInset = 16.dp)
            }
        }

        AnimatedRowColumn(items = rowKeys, key = { it }) { rowIndex, rowKey ->
        Column {
        if (rowIndex > 0) GroupedDivider(startInset = NetworkRowDividerInset)
        val connectedPeerForRow = sortedPeers.firstOrNull { it == rowKey }
        if (connectedPeerForRow != null) {
            val peerID = connectedPeerForRow
            val conversationID = ContactDirectory.canonicalConversationId(peerID)
            val isFavorite = peerFavoriteStates[peerID] ?: false
            val theyFavoritedUs = peerTheyFavoritedUsStates[peerID] ?: false
            val isVerified = peerVerifiedStates[peerID] ?: false
            // fingerprint and favorite relationship resolution not needed here; UI will show Nostr globe for appended offline favorites below

            val noiseHex = noiseHexByPeerID[peerID]
            val meshUnread = hasUnreadPrivateMessages.contains(conversationID) || hasUnreadPrivateMessages.contains(peerID)
            val nostrUnread = if (noiseHex != null) hasUnreadPrivateMessages.contains(noiseHex) else false
            val combinedHasUnread = meshUnread || nostrUnread
            val combinedUnreadCount = (
                privateChats[conversationID]?.count { msg -> msg.sender != nickname && meshUnread } ?: 0
            ) + (
                if (noiseHex != null) privateChats[noiseHex]?.count { msg -> msg.sender != nickname && nostrUnread } ?: 0 else 0
            )

            val displayName = if (peerID == viewModel.myPeerID) "You" else (peerNicknames[peerID] ?: (privateChats[peerID]?.lastOrNull()?.sender ?: peerID.take(12)))
            val bName = canonicalNicknameBase(displayName)
            val showHash = (baseNameCounts[bName] ?: 0) > 1

            val isDirectLive = directMap[peerID] ?: try { viewModel.getMeshPeerInfo(peerID)?.isDirectConnection == true } catch (_: Exception) { false }
            PeerItem(
                peerID = peerID,
                displayName = displayName,
                isDirect = isDirectLive,
                isWifiAware = peerID in wifiAwarePeerIDs,
                isConnected = true,
                isSelected = conversationID == selectedPrivatePeer || peerID == selectedPrivatePeer,
                isFavorite = isFavorite,
                theyFavoritedUs = theyFavoritedUs,
                isVerified = isVerified,
                colorScheme = colorScheme,
                viewModel = viewModel,
                onItemClick = { onPrivateChatStart(peerID) },
                unreadCount = if (combinedUnreadCount > 0) combinedUnreadCount else if (combinedHasUnread) 1 else 0,
                showNostrGlobe = false,
                showHashSuffix = showHash
            )
        } else {
            // Offline favourite: still worth showing, reachable over Nostr.
            val fav = offlineFavoriteRows.first {
                ContactIdentityResolver.noiseKeyHex(it.peerNoisePublicKey) == rowKey
            }
            val favPeerID = rowKey

            val nostrConvKey: String? = try {
                FavoritesPersistenceService.shared.findNostrPubkey(fav.peerNoisePublicKey)
                    ?.let { ContactIdentityResolver.nostrAliasForPubkey(it) }
            } catch (_: Exception) { null }

            val conversationID = ContactDirectory.canonicalConversationId(favPeerID)
            val hasUnread = hasUnreadPrivateMessages.contains(conversationID) ||
                hasUnreadPrivateMessages.contains(favPeerID) ||
                (nostrConvKey != null && hasUnreadPrivateMessages.contains(nostrConvKey))

            val mappedConnectedPeerID = noiseHexByPeerID.entries.firstOrNull { it.value.equals(favPeerID, ignoreCase = true) }?.key
            val dn = peerNicknames[favPeerID] ?: fav.peerNickname
            val bName = canonicalNicknameBase(dn)
            val showHash = (baseNameCounts[bName] ?: 0) > 1

            val isVerified = viewModel.isNoisePublicKeyVerified(fav.peerNoisePublicKey, verifiedFingerprints)

            val unreadCount = (
                privateChats[conversationID]?.count { msg -> msg.sender != nickname && hasUnreadPrivateMessages.contains(conversationID) } ?: 0
            ) + (
                if (nostrConvKey != null) privateChats[nostrConvKey]?.count { msg -> msg.sender != nickname && hasUnreadPrivateMessages.contains(nostrConvKey) } ?: 0 else 0
            )

            PeerItem(
                peerID = favPeerID,
                displayName = dn,
                isDirect = false,
                isConnected = false,
                isSelected = conversationID == selectedPrivatePeer || (mappedConnectedPeerID ?: favPeerID) == selectedPrivatePeer,
                isFavorite = true,
                theyFavoritedUs = fav.theyFavoritedUs,
                isVerified = isVerified,
                colorScheme = colorScheme,
                viewModel = viewModel,
                onItemClick = { onPrivateChatStart(mappedConnectedPeerID ?: favPeerID) },
                unreadCount = if (unreadCount > 0) unreadCount else if (hasUnread) 1 else 0,
                showNostrGlobe = (fav.isMutual && fav.peerNostrPublicKey != null),
                showHashSuffix = showHash
            )
        }
        }
        }
            }
        }

    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ConversationSwipeItem(
    conversation: ConversationSummary,
    directPeerIdentityIDs: Set<String>,
    wifiAwareIdentityIDs: Set<String>,
    viewModel: ChatViewModel,
    isFirst: Boolean,
    isLast: Boolean,
    onPrivateChatStart: (String) -> Unit,
    onDeleteRequested: (ConversationSummary) -> Unit,
    onReadStateRequested: (ConversationSummary, Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val hapticFeedback = LocalHapticFeedback.current
    val deleteDescription = stringResource(R.string.delete_conversation_action)
    val favoritePeers by viewModel.favoritePeers.collectAsStateWithLifecycle()
    val peerFavoritedUs by viewModel.peerFavoritedUs.collectAsStateWithLifecycle()
    val peerFingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val favoriteTargetID = conversation.connectedPeerID ?: conversation.conversationID
    val favoriteRelationship = remember(
        conversation.identityAliases,
        favoritePeers,
        peerFavoritedUs
    ) {
        conversation.identityAliases
            .asSequence()
            .mapNotNull { alias ->
                runCatching {
                    FavoritesPersistenceService.shared.getFavoriteStatus(alias)
                }.getOrNull()
            }
            .firstOrNull()
    }
    val fingerprint = conversation.connectedPeerID
        ?.let(peerFingerprints::get)
        ?: conversation.identityAliases
            .asSequence()
            .mapNotNull(peerFingerprints::get)
            .firstOrNull()
        ?: ContactIdentityResolver.fingerprintFromContactConversationId(
            conversation.conversationID
        )
        ?: favoriteRelationship?.peerNoisePublicKey?.let {
            ContactIdentityResolver.fingerprintHex(it)
        }
    val isFavorite = if (fingerprint != null) {
        fingerprint in favoritePeers
    } else {
        viewModel.isFavorite(favoriteTargetID)
    }
    val theyFavoritedUs =
        (fingerprint != null && fingerprint in peerFavoritedUs) ||
            favoriteRelationship?.theyFavoritedUs == true
    val isVerified = fingerprint != null && fingerprint in verifiedFingerprints
    val dismissState = rememberSwipeToDismissBoxState()
    val swipeScope = rememberCoroutineScope()
    val cardCorner = 16.dp
    val shape = RoundedCornerShape(
        topStart = if (isFirst) cardCorner else 0.dp,
        topEnd = if (isFirst) cardCorner else 0.dp,
        bottomStart = if (isLast) cardCorner else 0.dp,
        bottomEnd = if (isLast) cardCorner else 0.dp
    )

    // Act only once the swipe has settled at a dismissed anchor (finger lifted, fling done),
    // then spring the row back. Keying an effect on `currentValue` instead fires mid-drag as
    // soon as the row passes the halfway point; the reset animation then loses to the still
    // active drag and the row stays stuck in the dismissed position.
    val onSwipeDismissed: (SwipeToDismissBoxValue) -> Unit = { direction ->
        when (direction) {
            SwipeToDismissBoxValue.StartToEnd -> {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                onReadStateRequested(conversation, conversation.unreadCount > 0)
            }

            SwipeToDismissBoxValue.EndToStart -> {
                hapticFeedback.performHapticFeedback(HapticFeedbackType.LongPress)
                onDeleteRequested(conversation)
            }

            SwipeToDismissBoxValue.Settled -> Unit
        }
        swipeScope.launch { dismissState.reset() }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = AboutHorizontalPadding)
            .clip(shape),
        color = LocalBitchatPalette.current.card,
        shape = shape
    ) {
        Column {
            if (!isFirst) GroupedDivider(startInset = NetworkRowDividerInset)
            SwipeToDismissBox(
                state = dismissState,
                enableDismissFromStartToEnd = true,
                enableDismissFromEndToStart = true,
                onDismiss = onSwipeDismissed,
                backgroundContent = {
                    val markRead = conversation.unreadCount > 0
                    val startToEnd =
                        dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
                    val swipeContentColor = if (startToEnd) {
                        colorScheme.onPrimary
                    } else {
                        colorScheme.onError
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                if (startToEnd) {
                                    colorScheme.primary
                                } else {
                                    colorScheme.error
                                }
                            )
                            .padding(horizontal = 24.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = if (startToEnd) {
                            Arrangement.Start
                        } else {
                            Arrangement.End
                        }
                    ) {
                        Icon(
                            imageVector = if (startToEnd) {
                                if (markRead) Icons.Outlined.MarkEmailRead
                                else Icons.Outlined.MarkEmailUnread
                            } else {
                                Icons.Outlined.Delete
                            },
                            contentDescription = null,
                            tint = swipeContentColor
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (startToEnd) {
                                stringResource(
                                    if (markRead) R.string.mark_read else R.string.mark_unread
                                )
                            } else {
                                stringResource(R.string.delete)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = swipeContentColor
                        )
                    }
                }
            ) {
                ConversationRow(
                    conversation = conversation,
                    directPeerIdentityIDs = directPeerIdentityIDs,
                    wifiAwareIdentityIDs = wifiAwareIdentityIDs,
                    viewModel = viewModel,
                    isFavorite = isFavorite,
                    theyFavoritedUs = theyFavoritedUs,
                    isVerified = isVerified,
                    deleteDescription = deleteDescription,
                    onClick = { onPrivateChatStart(conversation.conversationID) },
                    onTogglePinned = {
                        viewModel.toggleConversationPinned(conversation.conversationID)
                    },
                    onToggleMuted = {
                        viewModel.toggleConversationMuted(conversation.conversationID)
                    },
                    onReadStateRequested = {
                        onReadStateRequested(conversation, conversation.unreadCount > 0)
                    },
                    onDeleteRequested = { onDeleteRequested(conversation) }
                )
            }
        }
    }
}

@Composable
private fun ConversationRow(
    conversation: ConversationSummary,
    directPeerIdentityIDs: Set<String>,
    wifiAwareIdentityIDs: Set<String>,
    viewModel: ChatViewModel,
    isFavorite: Boolean,
    theyFavoritedUs: Boolean,
    isVerified: Boolean,
    deleteDescription: String,
    onClick: () -> Unit,
    onTogglePinned: () -> Unit,
    onToggleMuted: () -> Unit,
    onReadStateRequested: () -> Unit,
    onDeleteRequested: () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val colorScheme = MaterialTheme.colorScheme
    var showActions by remember { mutableStateOf(false) }
    val liveIdentityIDs = conversation.identityAliases +
        listOfNotNull(conversation.connectedPeerID?.lowercase())
    val isWifiAware = liveIdentityIDs.any(wifiAwareIdentityIDs::contains)
    val isDirect = liveIdentityIDs.any(directPeerIdentityIDs::contains) ||
        conversation.connectedPeerID?.let { peerID ->
            runCatching {
                viewModel.getMeshPeerInfo(peerID)?.isDirectConnection == true
            }.getOrDefault(false)
        } == true
    val connectionDescription = meshConnectionDescription(
        isWifiAware = isWifiAware,
        isDirect = isDirect
    )
    val basePreview = when {
        !conversation.draft.isNullOrBlank() -> stringResource(
            R.string.conversation_draft_preview,
            conversation.draft
        )
        conversation.latestReaction != null ->
            stringResource(R.string.reaction_preview, conversation.latestReaction)
        conversation.latestMessageType == BitchatMessageType.Image ->
            stringResource(R.string.notification_sent_image)
        conversation.latestMessageType == BitchatMessageType.Audio ->
            stringResource(R.string.notification_sent_voice)
        conversation.latestMessageType == BitchatMessageType.File ->
            conversation.latestMessagePreview
                .takeIf(String::isNotBlank)
                ?.let { "📎 $it" }
                ?: stringResource(R.string.notification_sent_file)
        else -> conversation.latestMessagePreview.ifBlank { "…" }
    }
    val messagePreview = if (
        conversation.latestMessageIsOutgoing && conversation.draft.isNullOrBlank()
    ) {
        stringResource(R.string.conversation_you_preview, basePreview)
    } else {
        basePreview
    }
    val presenceDescription = when {
        conversation.isConnected -> connectionDescription
        conversation.transport == DirectMessageTransport.NOSTR ->
            stringResource(R.string.offline_reachable_via_nostr)
        else -> stringResource(R.string.offline_not_in_mesh)
    }
    val peerIdentity = conversation.nostrPubkey
        ?.let(viewModel::peerIdentityForNostrPubkey)
        ?: viewModel.peerIdentityForMeshPeer(conversation.conversationID)
    // Offline peers lose their identity colour so they read as inactive at a glance.
    val isOffline = !conversation.isConnected
    val assignedColor = if (isOffline) {
        palette.textTertiary
    } else {
        colorForPeer(peerIdentity, palette)
    }
    val (baseNameRaw, suffix) = splitSuffix(conversation.displayName)
    val relativeTime by produceState(
        initialValue = conversationRelativeTime(conversation.latestMessageAt),
        conversation.latestMessageAt
    ) {
        while (true) {
            value = conversationRelativeTime(conversation.latestMessageAt)
            delay(DateUtils.MINUTE_IN_MILLIS)
        }
    }
    val unreadDescription = if (conversation.unreadCount > 0) {
        stringResource(R.string.conversation_unread_count, conversation.unreadCount)
    } else {
        stringResource(R.string.conversation_read)
    }
    val pinDescription = stringResource(
        if (conversation.isPinned) R.string.unpin_conversation else R.string.pin_conversation
    )
    val muteDescription = stringResource(
        if (conversation.isMuted) R.string.unmute_conversation else R.string.mute_conversation
    )
    val readActionDescription = stringResource(
        if (conversation.unreadCount > 0) R.string.mark_read else R.string.mark_unread
    )

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(palette.card)
            .semantics(mergeDescendants = true) {
                contentDescription = listOf(
                    conversation.displayName,
                    unreadDescription,
                    messagePreview,
                    relativeTime,
                    presenceDescription
                ).joinToString(", ")
                stateDescription = presenceDescription
                customActions = listOf(
                    CustomAccessibilityAction(readActionDescription) {
                        onReadStateRequested()
                        true
                    },
                    CustomAccessibilityAction(pinDescription) {
                        onTogglePinned()
                        true
                    },
                    CustomAccessibilityAction(muteDescription) {
                        onToggleMuted()
                        true
                    },
                    CustomAccessibilityAction(deleteDescription) {
                        onDeleteRequested()
                        true
                    }
                )
            }
            .combinedClickable(
                onClick = onClick,
                onLongClick = { showActions = true }
            )
            .heightIn(min = 72.dp)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PeerAvatar(
            name = baseNameRaw,
            color = assignedColor,
            isFavorite = isFavorite,
            theyFavoritedUs = theyFavoritedUs,
            isVerified = isVerified,
            isOffline = isOffline,
            badge = {
                when {
                    conversation.isConnected -> Icon(
                        painter = painterResource(
                            conversationTransportIcon(
                                isReachedOverInternet = false,
                                isWifiAware = isWifiAware,
                                isDirect = isDirect
                            )
                        ),
                        contentDescription = connectionDescription,
                        modifier = Modifier.size(13.dp),
                        tint = colorScheme.primary
                    )

                    conversation.transport == DirectMessageTransport.NOSTR -> Icon(
                        painter = painterResource(R.drawable.ic_spec_globe),
                        contentDescription = stringResource(
                            R.string.offline_reachable_via_nostr
                        ),
                        modifier = Modifier.size(13.dp),
                        tint = palette.textTertiary
                    )

                    else -> Icon(
                        imageVector = Icons.Outlined.Circle,
                        contentDescription = stringResource(R.string.offline_not_in_mesh),
                        modifier = Modifier.size(11.dp),
                        tint = palette.textTertiary
                    )
                }
            }
        )

        Spacer(modifier = Modifier.width(12.dp))

        val hasUnread = conversation.unreadCount > 0
        val hasDraft = !conversation.draft.isNullOrBlank()
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    NetworkPersonName(
                        name = truncateNickname(baseNameRaw),
                        suffix = suffix,
                        emphasized = true,
                        color = if (isOffline) colorScheme.onSurfaceVariant else colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (conversation.isPinned) {
                        Icon(
                            Icons.Filled.PushPin,
                            contentDescription = pinDescription,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(14.dp),
                            tint = palette.textTertiary
                        )
                    }
                    if (conversation.isMuted) {
                        Icon(
                            Icons.Outlined.NotificationsOff,
                            contentDescription = muteDescription,
                            modifier = Modifier
                                .padding(start = 4.dp)
                                .size(14.dp),
                            tint = palette.textTertiary
                        )
                    }
                }
                Text(
                    modifier = Modifier.padding(start = 8.dp),
                    text = relativeTime,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (hasUnread && !conversation.isMuted) {
                        colorScheme.primary
                    } else {
                        palette.textTertiary
                    },
                    maxLines = 1
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = messagePreview,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (hasDraft) FontWeight.Medium else FontWeight.Normal,
                    color = when {
                        hasDraft -> palette.accentOrange
                        hasUnread -> colorScheme.onSurface
                        else -> colorScheme.onSurfaceVariant
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                UnreadBadge(
                    count = conversation.unreadCount,
                    colorScheme = colorScheme,
                    muted = conversation.isMuted,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }

        Box {
            IconButton(
                onClick = { showActions = true },
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.conversation_actions),
                    tint = palette.textTertiary,
                    modifier = Modifier.size(20.dp)
                )
            }
            DropdownMenu(
                expanded = showActions,
                onDismissRequest = { showActions = false },
                shape = MaterialTheme.shapes.medium,
                containerColor = colorScheme.surfaceContainerHigh,
                tonalElevation = 0.dp
            ) {
                DropdownMenuItem(
                    text = { Text(pinDescription) },
                    leadingIcon = { Icon(Icons.Filled.PushPin, contentDescription = null) },
                    onClick = {
                        showActions = false
                        onTogglePinned()
                    }
                )
                DropdownMenuItem(
                    text = { Text(muteDescription) },
                    leadingIcon = {
                        Icon(Icons.Outlined.NotificationsOff, contentDescription = null)
                    },
                    onClick = {
                        showActions = false
                        onToggleMuted()
                    }
                )
                DropdownMenuItem(
                    text = { Text(readActionDescription) },
                    leadingIcon = {
                        Icon(
                            if (conversation.unreadCount > 0) {
                                Icons.Outlined.MarkEmailRead
                            } else {
                                Icons.Outlined.MarkEmailUnread
                            },
                            contentDescription = null
                        )
                    },
                    onClick = {
                        showActions = false
                        onReadStateRequested()
                    }
                )
                DropdownMenuItem(
                    text = {
                        Text(
                            stringResource(R.string.delete),
                            color = colorScheme.error
                        )
                    },
                    leadingIcon = {
                        Icon(
                            Icons.Outlined.Delete,
                            contentDescription = null,
                            tint = colorScheme.error
                        )
                    },
                    onClick = {
                        showActions = false
                        onDeleteRequested()
                    }
                )
            }
        }
    }
}

private fun conversationRelativeTime(timestamp: Long): String =
    DateUtils.getRelativeTimeSpanString(
        timestamp,
        System.currentTimeMillis(),
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE
    ).toString()

@Composable
private fun PeerItem(
    peerID: String,
    displayName: String,
    isDirect: Boolean,
    isWifiAware: Boolean = false,
    isConnected: Boolean = true,
    isSelected: Boolean,
    isFavorite: Boolean,
    theyFavoritedUs: Boolean = false,
    isVerified: Boolean,
    colorScheme: ColorScheme,
    viewModel: ChatViewModel,
    onItemClick: () -> Unit,
    unreadCount: Int = 0,
    showNostrGlobe: Boolean = false,
    showHashSuffix: Boolean = true
) {
    val connectionDescription = meshConnectionDescription(
        isWifiAware = isWifiAware,
        isDirect = isDirect
    )
    // Split display name for hashtag suffix support (iOS-compatible)
    val (baseNameRaw, _) = splitSuffix(displayName)
    val baseName = truncateNickname(baseNameRaw)
    val suffix = meshIdentitySuffix(peerID, displayName, showHashSuffix)
    val isMe = peerID == viewModel.myPeerID

    // Get consistent peer color (iOS-compatible)
    val palette = LocalBitchatPalette.current
    val assignedColor = colorForPeer(
        viewModel.peerIdentityForMeshPeer(peerID),
        palette
    )
    // Offline peers lose their identity colour so they read as inactive at a glance.
    val isOffline = !isConnected && !isMe
    val baseColor = when {
        isMe -> palette.accentOrange
        isOffline -> palette.textTertiary
        else -> assignedColor
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onItemClick)
            .heightIn(min = 64.dp)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PeerAvatar(
            name = baseNameRaw,
            color = baseColor,
            isFavorite = isFavorite,
            theyFavoritedUs = theyFavoritedUs,
            isVerified = isVerified,
            isOffline = isOffline,
            badge = {
                when {
                    isConnected -> Icon(
                        painter = painterResource(
                            conversationTransportIcon(
                                isReachedOverInternet = false,
                                isWifiAware = isWifiAware,
                                isDirect = isDirect
                            )
                        ),
                        contentDescription = connectionDescription,
                        modifier = Modifier.size(13.dp),
                        tint = colorScheme.primary
                    )

                    showNostrGlobe -> Icon(
                        painter = painterResource(R.drawable.ic_spec_globe),
                        contentDescription = stringResource(R.string.cd_reachable_via_nostr),
                        modifier = Modifier.size(13.dp),
                        tint = palette.textTertiary
                    )

                    else -> Icon(
                        imageVector = Icons.Outlined.Circle,
                        contentDescription = stringResource(R.string.cd_offline_favorite),
                        modifier = Modifier.size(11.dp),
                        tint = palette.textTertiary
                    )
                }
            }
        )

        Spacer(modifier = Modifier.width(12.dp))

        val statusText = when {
            isMe -> null
            isConnected -> connectionDescription
            showNostrGlobe -> stringResource(R.string.cd_reachable_via_nostr)
            else -> stringResource(R.string.cd_offline_favorite)
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            NetworkPersonName(
                name = baseName,
                suffix = suffix,
                emphasized = isMe || unreadCount > 0,
                color = when {
                    isMe -> palette.accentOrange
                    isOffline -> colorScheme.onSurfaceVariant
                    else -> colorScheme.onSurface
                }
            )
            if (statusText != null) {
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = when {
                        isConnected -> colorScheme.onSurfaceVariant
                        showNostrGlobe -> palette.accentPurple
                        else -> palette.textTertiary
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        UnreadBadge(
            count = unreadCount,
            colorScheme = colorScheme,
            modifier = Modifier.padding(start = 8.dp)
        )

        if (isSelected) {
            Box(
                modifier = Modifier
                    .padding(start = 8.dp)
                    .size(NetworkSelectedDot)
                    .background(colorScheme.primary, CircleShape)
            )
        }
    }
}

@Composable
private fun meshConnectionDescription(
    isWifiAware: Boolean,
    isDirect: Boolean
): String = stringResource(
    when {
        isWifiAware -> R.string.cd_direct_wifi_aware
        isDirect -> R.string.cd_direct_bluetooth
        else -> R.string.cd_routed_mesh
    }
)

/**
 * Reusable unread badge component for both channels and private messages
 */
@Composable
private fun UnreadBadge(
    count: Int,
    colorScheme: ColorScheme,
    modifier: Modifier = Modifier,
    muted: Boolean = false
) {
    val palette = LocalBitchatPalette.current
    // Scale/fade in and out so a badge appearing while the sheet is open is noticed, and one
    // clearing does not just blink away.
    AnimatedVisibility(
        visible = count > 0,
        enter = fadeIn(tween(BitchatMotion.STANDARD_MS)) +
            scaleIn(
                initialScale = 0.5f,
                animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing)
            ),
        exit = fadeOut(tween(BitchatMotion.QUICK_MS)) +
            scaleOut(
                targetScale = 0.5f,
                animationSpec = tween(BitchatMotion.QUICK_MS, easing = FastOutSlowInEasing)
            ),
        modifier = modifier
    ) {
        // A muted conversation still counts, but in grey: it should not compete for attention.
        Box(
            modifier = Modifier
                .defaultMinSize(minWidth = 20.dp, minHeight = 20.dp)
                .background(
                    color = if (muted) colorScheme.surfaceContainerHighest else palette.accentOrange,
                    shape = CircleShape
                )
                .padding(horizontal = 6.dp),
            contentAlignment = Alignment.Center
        ) {
            AnimatedCountLabel(
                count = count,
                text = if (count > 99) "99+" else count.toString(),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = if (muted) colorScheme.onSurfaceVariant else Color.Black
            )
        }
    }
}

/**
 * Convert RSSI value (dBm) to signal strength percentage (0-100)
 * RSSI typically ranges from -30 (excellent) to -100 (very poor)
 * Maps to 0-100 scale where:
 * - 0-32: No signal (0 bars)
 * - 33-65: Weak (1 bar) 
 * - 66-98: Good (2 bars)
 * - 99-100: Excellent (3 bars)
 */
private fun convertRSSIToSignalStrength(rssi: Int?): Int {
    if (rssi == null) return 0
    
    return when {
        rssi >= -40 -> 100  // Excellent signal
        rssi >= -55 -> 85   // Very good signal  
        rssi >= -70 -> 70   // Good signal
        rssi >= -85 -> 50   // Fair signal
        rssi >= -100 -> 25  // Poor signal
        else -> 0           // Very poor or no signal
    }
}

/**
 * Nested Private Chat Sheet - iOS-style nested bottom sheet
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateChatSheet(
    isPresented: Boolean,
    peerID: String,
    viewModel: ChatViewModel,
    onDismiss: () -> Unit
) {
    val colorScheme = MaterialTheme.colorScheme
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val peerNicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val peerDirectMap by viewModel.peerDirect.collectAsStateWithLifecycle()
    val peerSessionStates by viewModel.peerSessionStates.collectAsStateWithLifecycle()
    val favoritePeers by viewModel.favoritePeers.collectAsStateWithLifecycle()
    val peerFavoritedUs by viewModel.peerFavoritedUs.collectAsStateWithLifecycle()
    val peerFingerprints by viewModel.peerFingerprints.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val group = remember(peerID, groups) { groups.firstOrNull { it.peerID == peerID } }
    val isGroupConversation = GroupIds.isGroup(peerID)
    var showGroupInfo by remember(peerID) { mutableStateOf(false) }
    if (isPresented && showGroupInfo && group != null) {
        GroupInfoSheet(group, viewModel, onDismiss = { showGroupInfo = false })
    }
    var showWalkieTalkie by remember(peerID) { mutableStateOf(false) }

    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val wifiAwareConnected by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers.collectAsStateWithLifecycle()
    val contactResolution = remember(peerID, connectedPeers, favoritePeers) {
        ContactDirectory.resolve(peerID)
    }
    val activeMeshPeerID = contactResolution.meshPeerID
    val isWifiAware = activeMeshPeerID in wifiAwareConnected.keys || peerID in wifiAwareConnected.keys

    // Start private chat when screen opens
    LaunchedEffect(peerID) {
        viewModel.startPrivateChat(peerID)
    }

    val isNostrPeer = peerID.startsWith("nostr_") || peerID.startsWith("nostr:")
    // Account-mailbox Nostr DMs share the `nostr_` prefix with geohash DMs but must never be
    // titled or handled as a location persona.
    val accountNostrPubkey = remember(peerID) {
        if (isNostrPeer) AccountNostrConversations.pubkeyHex(peerID) else null
    }
    val favoriteRelationship = remember(peerID, favoritePeers, peerFavoritedUs) {
        try {
            FavoritesPersistenceService.shared.getFavoriteStatus(peerID)
        } catch (_: Exception) {
            null
        }
    }
    val isDirect = activeMeshPeerID?.let { peerDirectMap[it] } == true || peerDirectMap[peerID] == true
    val isConnected = activeMeshPeerID?.let { connectedPeers.contains(it) } == true || connectedPeers.contains(peerID) || isDirect
    val isNostrReachableFavorite =
        !isConnected && favoriteRelationship?.isMutual == true && favoriteRelationship.peerNostrPublicKey != null
    val privateGroupLabel = stringResource(R.string.private_group)

    // Compute display name and title text reactively
    val displayName = remember(peerID, peerNicknames, favoriteRelationship) {
        peerNicknames[peerID]
            ?: activeMeshPeerID?.let { peerNicknames[it] }
            ?: contactResolution.displayName
            ?: favoriteRelationship?.peerNickname?.takeIf { it.isNotBlank() && !it.equals("Unknown", ignoreCase = true) }
            ?: viewModel.resolvePeerDisplayNameForFingerprint(peerID)
    }
    val titleText = remember(peerID, peerNicknames, favoriteRelationship, group) {
        if (isGroupConversation) {
            group?.let { "#${it.name} (${it.members.size})" } ?: privateGroupLabel
        } else if (accountNostrPubkey != null) {
            contactResolution.displayName
                ?: favoriteRelationship?.peerNickname?.takeIf {
                    it.isNotBlank() && !it.equals("Unknown", ignoreCase = true)
                }
                ?: AccountNostrConversations.shortNpub(accountNostrPubkey)
                ?: displayName
        } else if (isNostrPeer) {
            val gh = GeohashConversationRegistry.get(peerID) ?: "geohash"
            val fullPubkey = GeohashAliasRegistry.get(peerID) ?: ""
            val name = if (fullPubkey.isNotEmpty()) {
                viewModel.geohashViewModel.displayNameForGeohashConversation(fullPubkey, gh)
            } else {
                peerNicknames[peerID] ?: "Unknown"
            }
            "#$gh/@$name"
        } else {
            displayName
        }
    }

    val conversationID = if (isGroupConversation) peerID else contactResolution.conversationID
    val messages = privateChats[conversationID] ?: privateChats[peerID] ?: emptyList()
    // Plain NIP-17 clients have no Noise key, so BitChat favorites cannot reach them.
    val isStandardNostrContact = remember(peerID, messages.size) {
        isNostrPeer && AccountNostrConversations.isStandardNip17Plaintext(peerID)
    }
    val sessionState = resolveConversationSessionState(
        conversationID = peerID,
        activeMeshPeerID = activeMeshPeerID,
        peerSessionStates = peerSessionStates
    )
    val fingerprint = activeMeshPeerID?.let { peerFingerprints[it] }
        ?: peerFingerprints[peerID]
        ?: ContactIdentityResolver.fingerprintFromContactConversationId(peerID)
    val isFavorite = remember(
        favoritePeers,
        fingerprint,
        peerID,
        favoriteRelationship,
        isGroupConversation
    ) {
        !isGroupConversation &&
            if (fingerprint != null) favoritePeers.contains(fingerprint) else viewModel.isFavorite(peerID)
    }
    val theyFavoritedUs = remember(peerFavoritedUs, fingerprint, favoriteRelationship) {
        (fingerprint != null && peerFavoritedUs.contains(fingerprint)) ||
            favoriteRelationship?.theyFavoritedUs == true
    }

    // Celebrate being favorited: a springy wobble of the header star. Springs rather than
    // keyframed tweens, matching the app's press feedback, so the settle overshoots slightly.
    val starWobbleRotation = remember { Animatable(0f) }
    val starWobbleScale = remember { Animatable(1f) }
    var previousTheyFavoritedUs by remember { mutableStateOf<Boolean?>(null) }
    LaunchedEffect(theyFavoritedUs) {
        val wasFavoritedUs = previousTheyFavoritedUs
        previousTheyFavoritedUs = theyFavoritedUs
        if (theyFavoritedUs && wasFavoritedUs == false) {
            starWobbleRotation.snapTo(-16f)
            starWobbleScale.snapTo(1.35f)
            launch {
                starWobbleRotation.animateTo(
                    targetValue = 0f,
                    animationSpec = spring(dampingRatio = 0.3f, stiffness = Spring.StiffnessMedium)
                )
            }
            launch {
                starWobbleScale.animateTo(
                    targetValue = 1f,
                    animationSpec = spring(
                        dampingRatio = Spring.DampingRatioMediumBouncy,
                        stiffness = Spring.StiffnessHigh
                    )
                )
            }
        }
    }

    val isVerified = remember(peerID, verifiedFingerprints) {
        viewModel.isPeerVerified(peerID, verifiedFingerprints)
    }

    val palette = LocalBitchatPalette.current
    // Three-state star: grey outline (no relation), orange outline (they favorited us),
    // filled orange (we favorited them, mutual or not).
    val favoriteStarTint by animateColorAsState(
        targetValue = when {
            isFavorite || theyFavoritedUs -> palette.accentOrange
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "favoriteStarTint"
    )
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true
    )

    // Live voice runs over a Noise session on the Bluetooth mesh: one person, reached by mesh.
    val walkieTarget = if (!isGroupConversation && !isNostrPeer && !isNostrReachableFavorite) {
        com.bitchat.android.ui.walkie.WalkieTarget.Direct(
            peerID = peerID,
            meshPeerID = activeMeshPeerID ?: peerID,
            displayName = displayName
        )
    } else null
    val context = LocalContext.current
    val liveTalkers by remember(context) {
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(context).activeTalkers
    }.collectAsStateWithLifecycle()
    if (isPresented && showWalkieTalkie && walkieTarget != null) {
        com.bitchat.android.ui.walkie.WalkieTalkieSheet(
            target = walkieTarget,
            viewModel = viewModel,
            onDismiss = { showWalkieTalkie = false }
        )
    }

    if (isPresented) {
        BitchatBottomSheet(
            onDismissRequest = onDismiss,
            sheetState = sheetState,
        ) {
            val reactionPicker = rememberReactionPickerState()
            val replyLabels = com.bitchat.android.ui.replies.rememberReplyPreviewLabels()
            val composerKey = com.bitchat.android.ui.replies.privateComposerKey(peerID)
            val replyTargets by viewModel.replyTargets.collectAsStateWithLifecycle()
            val replyTarget = replyTargets[composerKey]
            Box(modifier = Modifier.fillMaxSize()) {
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    Spacer(modifier = Modifier.height(ChatHeaderHeight))

                    // Messages list
                    var forceScrollToBottom by remember { mutableStateOf(false) }
                    var isScrolledUp by remember { mutableStateOf(false) }

                    MessagesList(
                        timeline = messages,
                        currentUserNickname = nickname,
                        meshService = viewModel.meshServiceFacade,
                        modifier = Modifier.weight(1f),
                        conversationKey = "dm:$peerID",
                        isGroupConversation = isGroupConversation,
                        replyLabels = replyLabels,
                        forceScrollToBottom = forceScrollToBottom,
                        onScrolledUpChanged = { isUp -> isScrolledUp = isUp },
                        onNicknameClick = { /* handle mention */ },
                        reactionPicker = reactionPicker,
                        // Plain NIP-17 clients would get BitChat's reaction text as a message.
                        onToggleReaction = if (isStandardNostrContact) null else { message, emoji ->
                            viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
                        },
                        onCancelTransfer = { msg -> viewModel.cancelMediaSend(msg.id) },
                        onImageClick = { _, _, _ -> /* handle image click */ }
                    )

                    // Input section. No divider here: ChatInputSection draws its own fade and
                    // hairline.

                    var messageText by remember(peerID) {
                        mutableStateOf(
                            androidx.compose.ui.text.input.TextFieldValue(
                                viewModel.conversationDraft(peerID)
                            )
                        )
                    }

                    ChatInputSection(
                        messageText = messageText,
                        onMessageTextChange = { newText ->
                            messageText = newText
                            viewModel.setConversationDraft(peerID, newText.text)
                            // Do not update the shared suggestion state here: this sheet
                            // renders its own popups as hidden, so an update only leaves
                            // a stale popup behind for the main composer.
                        },
                        onSend = {
                            if (messageText.text.trim().isNotEmpty()) {
                                viewModel.sendPrivateChatSheetComposerMessage(peerID, messageText.text.trim()) { accepted ->
                                    if (accepted) {
                                        messageText =
                                            androidx.compose.ui.text.input.TextFieldValue("")
                                        viewModel.setConversationDraft(peerID, "")
                                        forceScrollToBottom = !forceScrollToBottom
                                    }
                                }
                            }
                        },
                        onSendVoiceNote = { peer, channel, path ->
                            viewModel.sendVoiceNote(peer, channel, path)
                        },
                        onSendImageNote = { peer, channel, path ->
                            viewModel.sendImageNote(peer, channel, path)
                        },
                        onSendFileNote = { peer, channel, path ->
                            viewModel.sendFileNote(peer, channel, path)
                        },
                        recorderFactory = viewModel::createVoiceRecorder,
                        showCommandSuggestions = false,
                        commandSuggestions = emptyList(),
                        showMentionSuggestions = false,
                        mentionSuggestions = emptyList(),
                        onCommandSuggestionClick = { },
                        onMentionSuggestionClick = { },
                        selectedPrivatePeer = peerID,
                        currentChannel = null,
                        nickname = nickname,
                        colorScheme = colorScheme,
                        // No media in groups, and none to a throwaway geohash identity
                        showMediaButtons = !isGroupConversation && !isNostrPeer,
                        replyTarget = replyTarget,
                        replyAccent = com.bitchat.android.ui.replies.quoteAccentColor(
                            quotedSender = replyTarget?.sender.orEmpty(),
                            quoted = replyTarget?.let { target ->
                                messages.lastOrNull { it.id == target.messageID }
                            },
                            isOwnName = replyTarget?.sender == nickname
                        ),
                        onCancelReply = { viewModel.cancelReply(composerKey) }
                    )
                }

                // Header. Built from the same tokens as the main chat header rather than a
                // TopAppBar, so moving between the timeline and a conversation does not shift the
                // bar's height, insets or type.
                Surface(
                    modifier = Modifier.align(Alignment.TopCenter),
                    color = colorScheme.background
                ) {
                    ConversationHeader(
                        leadingIconRes = if (isGroupConversation) {
                            R.drawable.ic_spec_people
                        } else {
                            conversationTransportIcon(
                                isReachedOverInternet = isNostrPeer || isNostrReachableFavorite,
                                isWifiAware = isWifiAware,
                                isDirect = isDirect
                            )
                        },
                        leadingIconTint = colorScheme.primary,
                        leadingContentDescription = when {
                            isGroupConversation -> stringResource(R.string.cd_group_chat)
                            isNostrPeer || isNostrReachableFavorite ->
                                stringResource(R.string.cd_nostr_reachable)
                            else -> null
                        },
                        title = titleText,
                        // Talking to this person, so it sits with their name rather than among
                        // the favorite/verification/session controls on the right.
                        titleTrailing = walkieTarget?.let { target ->
                            {
                                WalkieTalkieHeaderButton(
                                    onClick = { showWalkieTalkie = true },
                                    isSomeoneTalking = com.bitchat.android.ui.walkie.WalkieTalkieRules
                                        .talkerFor(target, liveTalkers) != null
                                )
                            }
                        }
                    ) {
                        if (group != null) {
                            ConversationHeaderAction(
                                onClick = { showGroupInfo = true },
                                contentDescription = stringResource(R.string.group_info)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Info,
                                    contentDescription = null,
                                    modifier = Modifier.size(HeaderIconSize),
                                    tint = colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        // Favorites, verification and the Noise session belong to one peer.
                        if (!isGroupConversation) {
                            if (!isStandardNostrContact) {
                                ConversationHeaderAction(
                                    onClick = { viewModel.toggleFavorite(peerID) },
                                    contentDescription = if (isFavorite) {
                                        stringResource(R.string.cd_remove_favorite)
                                    } else {
                                        stringResource(R.string.cd_add_favorite)
                                    }
                                ) {
                                    Icon(
                                        painter = painterResource(
                                            if (isFavorite) {
                                                R.drawable.ic_spec_star_filled
                                            } else {
                                                R.drawable.ic_spec_star
                                            }
                                        ),
                                        contentDescription = null,
                                        modifier = Modifier
                                            .size(HeaderIconSize)
                                            .graphicsLayer {
                                                rotationZ = starWobbleRotation.value
                                                scaleX = starWobbleScale.value
                                                scaleY = starWobbleScale.value
                                            },
                                        tint = favoriteStarTint
                                    )
                                }
                            }

                            if (isVerified) {
                                ConversationHeaderStatus {
                                    Icon(
                                        imageVector = Icons.Filled.Verified,
                                        contentDescription = stringResource(
                                            R.string.fingerprint_verified_label
                                        ),
                                        modifier = Modifier.size(HeaderIconSize),
                                        tint = colorScheme.primary
                                    )
                                }
                            }

                            // Keep the lock nearest the close action: from right to left the security
                            // cluster reads close, encryption, verification, then favorite.
                            if (!isNostrPeer && !isNostrReachableFavorite) {
                                ConversationHeaderAction(
                                    onClick = { viewModel.showSecurityVerificationSheet() },
                                    contentDescription = stringResource(R.string.verify_title)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        NoiseSessionIcon(
                                            sessionState = sessionState,
                                            modifier = Modifier.size(HeaderIconSize)
                                        )
                                    }
                                }
                            }
                        }

                        val dismiss = LocalSheetDismiss.current
                        CloseButton(onClick = { dismiss?.invoke() ?: onDismiss() })
                    }
                }

                ReactionPickerHost(
                    state = reactionPicker,
                    menuActions = { message ->
                        messageMenuActions(
                            message,
                            viewModel,
                            aboutAuthor = false,
                            onReply = { replied ->
                                com.bitchat.android.ui.replies.QuotedReplies
                                    .target(replied, replyLabels)
                                    ?.let { viewModel.startReply(composerKey, it) }
                            }
                        )
                    },
                    onReact = { message, emoji ->
                        viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
                    },
                    reactionsEnabled = !isStandardNostrContact
                )
            }
        }
    }
}

@Composable
private fun BridgedPeopleSection(
    participants: List<com.bitchat.android.bridge.BridgedParticipant>,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalBitchatPalette.current
    Column(modifier = modifier.fillMaxWidth()) {
        NetworkGroupLabel(
            text = stringResource(R.string.bridge_people_section_title).uppercase()
        )
        NetworkCard {
            participants.forEachIndexed { index, person ->
                if (index > 0) GroupedDivider(startInset = 16.dp + 30.dp + 12.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    IconTile(icon = Icons.Filled.Hub, color = palette.link)
                    Text(
                        text = person.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        color = colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
