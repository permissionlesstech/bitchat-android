package com.bitchat.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.R
import android.text.format.DateUtils
import android.util.Log
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.BitchatBottomSheet
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.favorites.FavoriteRelationship
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.ui.theme.BitchatFontFamily
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.ui.theme.PaperType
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


    val palette = LocalBitchatPalette.current

    if (isPresented) {
        BitchatScreenContainer(
            modifier = modifier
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
                        PaperSectionHeader(
                            text = stringResource(R.string.conversations),
                            modifier = Modifier
                                .padding(horizontal = PaperSpacing.Screen)
                                .padding(top = 8.dp)
                        )
                    }

                    if (conversations.size >= CONVERSATION_SEARCH_THRESHOLD) {
                        item(key = "private_conversations_search") {
                            OutlinedTextField(
                                value = conversationQuery,
                                onValueChange = { conversationQuery = it },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = PaperSpacing.Screen)
                                    .padding(bottom = 12.dp),
                                singleLine = true,
                                textStyle = MaterialTheme.typography.bodyLarge,
                                placeholder = {
                                    Text(
                                        stringResource(R.string.search_conversations),
                                        style = MaterialTheme.typography.bodyLarge
                                    )
                                },
                                leadingIcon = {
                                    Icon(Icons.Outlined.Search, contentDescription = null)
                                },
                                trailingIcon = if (conversationQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { conversationQuery = "" }) {
                                            Icon(
                                                Icons.Outlined.Close,
                                                contentDescription = stringResource(R.string.clear)
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                                colors = paperTextFieldColors(),
                                shape = PaperShapes.Pill
                            )
                        }
                    }

                    when {
                        conversationStoreState is
                            com.bitchat.android.services.ConversationStoreState.Loading &&
                            conversations.isEmpty() -> {
                            item(key = "private_conversations_loading") {
                                ConversationSectionStatus(
                                    icon = {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(18.dp),
                                            color = palette.inkMuted,
                                            trackColor = palette.sunken,
                                            strokeWidth = 2.dp
                                        )
                                    },
                                    text = stringResource(R.string.loading_conversations)
                                )
                            }
                        }

                        conversationStoreState is
                            com.bitchat.android.services.ConversationStoreState.Error &&
                            conversations.isEmpty() -> {
                            item(key = "private_conversations_error") {
                                ConversationSectionStatus(
                                    icon = {
                                        PaperRowIcon(
                                            icon = Icons.Outlined.Warning,
                                            tint = palette.accentRed,
                                            container = palette.accentRed.copy(alpha = 0.12f)
                                        )
                                    },
                                    text = stringResource(R.string.conversation_storage_error)
                                )
                            }
                        }

                        conversations.isEmpty() -> {
                            item(key = "private_conversations_empty") {
                                ConversationEmptyCard(
                                    icon = ImageVector.vectorResource(R.drawable.ic_spec_envelope),
                                    text = stringResource(R.string.no_conversations_yet)
                                )
                            }
                        }

                        filteredConversations.isEmpty() -> {
                            item(key = "private_conversations_no_results") {
                                ConversationEmptyCard(
                                    icon = Icons.Outlined.SearchOff,
                                    text = stringResource(R.string.no_conversation_results)
                                )
                            }
                        }
                    }

                    if (onlineConversations.isNotEmpty()) {
                        item(key = "private_conversations_online_label") {
                            PeerSubgroupLabel(
                                text = stringResource(R.string.online_conversations),
                                dotColor = palette.accentGreen,
                                modifier = Modifier.padding(horizontal = PaperSpacing.Screen)
                            )
                        }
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
                        item(key = "private_conversations_offline_label") {
                            PeerSubgroupLabel(
                                text = stringResource(R.string.offline_conversations),
                                dotColor = palette.inkFaint,
                                modifier = Modifier
                                    .padding(horizontal = PaperSpacing.Screen)
                                    .padding(top = if (onlineConversations.isNotEmpty()) 16.dp else 0.dp)
                            )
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
                            PeerSheetSection(
                                title = stringResource(R.string.channels),
                                modifier = Modifier.padding(
                                    top = if (conversations.isNotEmpty()) PaperSpacing.Group else 8.dp
                                )
                            ) {
                                PaperCard(modifier = Modifier.fillMaxWidth()) {
                                    joinedChannels.toList().forEachIndexed { index, channel ->
                                        if (index > 0) PaperDivider(startInset = ChannelRowDividerInset)
                                        val isSelected = channel == currentChannel
                                        val unreadCount = unreadChannelMessages[channel] ?: 0
                                        ChannelRow(
                                            channel = channel,
                                            isSelected = isSelected,
                                            unreadCount = unreadCount,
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

                    // People / geohash participants
                    item(key = "people_section") {
                        val sectionTop = if (
                            joinedChannels.isNotEmpty() ||
                            conversations.isNotEmpty()
                        ) PaperSpacing.Group else 8.dp
                        when (selectedLocationChannel) {
                            is ChannelID.Location -> {
                                GeohashPeopleList(
                                    viewModel = viewModel,
                                    onTapPerson = onDismiss,
                                    excludedIdentityAliases = conversationIdentityAliases,
                                    modifier = Modifier.padding(top = sectionTop)
                                )
                            }

                            else -> {
                                PeopleSection(
                                    modifier = Modifier.padding(top = sectionTop),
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
                                participants = bridgeUiState.participants,
                                modifier = Modifier.padding(top = PaperSpacing.Group)
                            )
                        }
                    }

                    if (selectedLocationChannel !is ChannelID.Location) {
                        item(key = "groups_section") {
                            GroupSection(
                                modifier = Modifier.padding(top = PaperSpacing.Group),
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
                            PaperIconButton(
                                icon = Icons.Outlined.QrCode,
                                contentDescription = stringResource(R.string.verify_title),
                                onClick = onShowVerification,
                                size = 36.dp,
                                iconSize = 18.dp,
                                modifier = Modifier.padding(end = 6.dp)
                            )
                        }
                    },
                    onClose = onDismiss,
                )

                SnackbarHost(
                    hostState = snackbarHostState,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(PaperSpacing.Screen)
                ) { data ->
                    Snackbar(
                        snackbarData = data,
                        shape = PaperShapes.CardSmall,
                        containerColor = palette.ink,
                        contentColor = palette.onInk,
                        actionColor = palette.onInk,
                        actionContentColor = palette.onInk,
                        dismissActionContentColor = palette.onInk.copy(alpha = 0.7f)
                    )
                }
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
            PaperAlertDialog(
                onDismissRequest = { pendingConversationDelete = null },
                icon = Icons.Outlined.Delete,
                title = stringResource(R.string.delete_conversation_title),
                text = stringResource(
                    R.string.delete_conversation_message,
                    conversation.displayName
                ),
                confirm = PaperDialogAction(
                    text = stringResource(R.string.delete),
                    style = PaperButtonStyle.Destructive,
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
                ),
                dismiss = PaperDialogAction(
                    text = stringResource(android.R.string.cancel),
                    style = PaperButtonStyle.Text,
                    onClick = { pendingConversationDelete = null }
                )
            )
        }
    }
}

private const val CONVERSATION_SEARCH_THRESHOLD = 8

/** Minimum height of a person or conversation row: a 44dp avatar with 8dp above and below. */
internal val PeerRowMinHeight = 60.dp

/** Rules between avatar-led rows start under the name, past the avatar. */
internal val PeerRowDividerInset = PaperSpacing.Card + 44.dp + 12.dp

/** Rules between channel rows start under the channel name, past the `#` tile. */
private val ChannelRowDividerInset = PaperSpacing.Card + 36.dp + 14.dp

@Composable
private fun ChannelRow(
    channel: String,
    isSelected: Boolean,
    unreadCount: Int,
    onChannelClick: () -> Unit,
    onLeaveChannel: () -> Unit,
) {
    val palette = LocalBitchatPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PeerRowMinHeight)
            .clickable(onClick = onChannelClick)
            .padding(start = PaperSpacing.Card, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // The current channel's tile turns to solid ink, the way the user's own content does.
        Box(
            modifier = Modifier
                .size(36.dp)
                .background(
                    if (isSelected) palette.ink else palette.sunken,
                    RoundedCornerShape(11.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "#",
                fontFamily = BitchatFontFamily,
                style = MaterialTheme.typography.titleMedium,
                color = if (isSelected) palette.onInk else palette.inkMuted
            )
        }

        Text(
            text = channel,
            style = MaterialTheme.typography.bodyLarge.copy(
                fontWeight = if (isSelected || unreadCount > 0) FontWeight.SemiBold else FontWeight.Medium
            ),
            color = palette.ink,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )

        PeerUnreadBadge(count = unreadCount)

        PaperIconButton(
            icon = Icons.Filled.Close,
            contentDescription = stringResource(R.string.close_plain),
            onClick = onLeaveChannel,
            size = 32.dp,
            iconSize = 16.dp,
            elevated = false,
            container = palette.sunken,
            tint = palette.inkMuted
        )
    }
}

/**
 * A titled block of the network sheet on the 16dp screen margin: a mono section label, an
 * optional rolling count beside it, then the section's cards.
 */
@Composable
internal fun PeerSheetSection(
    title: String,
    modifier: Modifier = Modifier,
    count: Int? = null,
    countDescription: String? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalBitchatPalette.current
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
    ) {
        if (count == null) {
            PaperSectionHeader(text = title)
        } else {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 6.dp, end = 4.dp, bottom = PaperSpacing.Label)
                    .semantics(mergeDescendants = true) {
                        heading()
                        if (countDescription != null) contentDescription = countDescription
                    },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MonoLabel(text = title, style = PaperType.monoSection)
                AnimatedCount(
                    count = count,
                    style = PaperType.monoSection,
                    color = palette.inkMuted,
                    modifier = Modifier
                        .background(palette.sunken, PaperShapes.Pill)
                        .padding(horizontal = 7.dp)
                )
            }
        }
        content()
    }
}

/** A small presence label above a run of rows: `● ONLINE`, `● TELEPORTED IN`. */
@Composable
internal fun PeerSubgroupLabel(
    text: String,
    dotColor: Color,
    modifier: Modifier = Modifier
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 6.dp, bottom = PaperSpacing.Label)
            .semantics(mergeDescendants = true) { heading() },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        PaperDot(color = dotColor, size = 6.dp)
        MonoLabel(text = text)
    }
}

/** Material dropdown menu dressed as a Soft Paper card. */
@Composable
internal fun PaperDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    val palette = LocalBitchatPalette.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        shape = PaperShapes.CardSmall,
        containerColor = palette.card,
        tonalElevation = 0.dp,
        shadowElevation = 12.dp,
        border = if (palette.isDark) BorderStroke(1.dp, palette.hairline) else null,
        content = content
    )
}

/**
 * One row-sized slice of a card made of several lazy-list items, so rows can still animate on
 * their own while reading as a single card.
 *
 * The soft shadow (day) or hairline (night) is drawn from a card shape stretched past the slice's
 * inner seams and then clipped back to the slice, so the edge runs unbroken from one slice to the
 * next with rounded corners only at the very top and bottom.
 */
@Composable
private fun PaperCardSlice(
    isFirst: Boolean,
    isLast: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val palette = LocalBitchatPalette.current
    val corner = 22.dp
    val sliceShape = RoundedCornerShape(
        topStart = if (isFirst) corner else 0.dp,
        topEnd = if (isFirst) corner else 0.dp,
        bottomStart = if (isLast) corner else 0.dp,
        bottomEnd = if (isLast) corner else 0.dp
    )
    val seamOverhangTop = if (isFirst) 0.dp else corner * 2
    val seamOverhangBottom = if (isLast) 0.dp else corner * 2
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
            .drawWithContent {
                val bleed = PaperSpacing.Screen.toPx()
                clipRect(
                    left = -bleed,
                    top = if (isFirst) -bleed else 0f,
                    right = size.width + bleed,
                    bottom = if (isLast) size.height + bleed else size.height
                ) {
                    this@drawWithContent.drawContent()
                }
            }
    ) {
        if (!palette.isDark) {
            Box(
                Modifier
                    .matchParentSize()
                    .overhang(seamOverhangTop, seamOverhangBottom)
                    .shadow(
                        elevation = 6.dp,
                        shape = PaperShapes.Card,
                        clip = false,
                        ambientColor = palette.shadow.copy(alpha = 0.05f),
                        spotColor = palette.shadow.copy(alpha = 0.12f)
                    )
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .clip(sliceShape)
                .background(palette.card)
        ) {
            content()
        }
        if (palette.isDark) {
            Box(
                Modifier
                    .matchParentSize()
                    .overhang(seamOverhangTop, seamOverhangBottom)
                    .border(1.dp, palette.hairline, PaperShapes.Card)
            )
        }
    }
}

/** Lays the element out taller than its slot, by [top] above and [bottom] below. */
private fun Modifier.overhang(top: Dp, bottom: Dp): Modifier = layout { measurable, constraints ->
    val topPx = top.roundToPx()
    val bottomPx = bottom.roundToPx()
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val placeable = measurable.measure(
        Constraints.fixed(width, height + topPx + bottomPx)
    )
    layout(width, height) { placeable.place(0, -topPx) }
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


    PeerSheetSection(
        title = stringResource(R.string.people),
        count = peopleCount,
        countDescription = stringResource(R.string.people_count_title, peopleCount),
        modifier = modifier
    ) {
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            if (rowKeys.isEmpty()) {
                PaperEmptyState(
                    icon = ImageVector.vectorResource(R.drawable.ic_spec_people),
                    title = stringResource(id = R.string.no_one_connected)
                )
            } else if (connectedPeers.isEmpty()) {
                // Nobody is on the mesh, but offline favourites below are still reachable.
                Text(
                    text = stringResource(id = R.string.no_one_connected),
                    style = MaterialTheme.typography.bodyMedium,
                    color = LocalBitchatPalette.current.inkMuted,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = PaperSpacing.Card, vertical = 14.dp)
                )
                PaperDivider()
            }

            AnimatedRowColumn(items = rowKeys, key = { it }) { rowIndex, rowKey ->
                Column {
                    if (rowIndex > 0) PaperDivider(startInset = PeerRowDividerInset)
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

/** A calm one-line status card for the conversations section (loading, failed to load). */
@Composable
private fun ConversationSectionStatus(
    icon: @Composable () -> Unit,
    text: String
) {
    PaperCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = PeerRowMinHeight)
                .padding(horizontal = PaperSpacing.Card, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(modifier = Modifier.size(36.dp), contentAlignment = Alignment.Center) {
                icon()
            }
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalBitchatPalette.current.inkMuted
            )
        }
    }
}

/** Empty conversations, or a search with no matches: a glyph in a well and one calm line. */
@Composable
private fun ConversationEmptyCard(
    icon: ImageVector,
    text: String
) {
    PaperCard(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = PaperSpacing.Screen)
    ) {
        PaperEmptyState(icon = icon, title = text)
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
    val palette = LocalBitchatPalette.current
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

    PaperCardSlice(
        isFirst = isFirst,
        isLast = isLast,
        modifier = modifier
    ) {
        Column {
            if (!isFirst) PaperDivider(startInset = PeerRowDividerInset)
            SwipeToDismissBox(
                state = dismissState,
                enableDismissFromStartToEnd = true,
                enableDismissFromEndToStart = true,
                onDismiss = onSwipeDismissed,
                backgroundContent = {
                    // Nothing behind the row at rest: a coloured layer there bleeds through the
                    // card's anti-aliased corners as a faint rim.
                    if (dismissState.dismissDirection == SwipeToDismissBoxValue.Settled) return@SwipeToDismissBox
                    val markRead = conversation.unreadCount > 0
                    val startToEnd =
                        dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
                    // Read state is an ordinary, reversible action: ink on the sunken well.
                    // Delete is destructive: the warm red, with white on it.
                    val background = if (startToEnd) palette.sunken else palette.accentRed
                    val foreground = if (startToEnd) palette.ink else Color.White
                    Row(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(background)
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
                            tint = foreground,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = if (startToEnd) {
                                stringResource(
                                    if (markRead) R.string.mark_read else R.string.mark_unread
                                )
                            } else {
                                stringResource(R.string.delete)
                            },
                            style = MaterialTheme.typography.labelLarge,
                            color = foreground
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
        palette.inkFaint
    } else {
        colorForPeer(peerIdentity, palette)
    }
    val (baseNameRaw, suffix) = splitSuffix(conversation.displayName)
    // Same translated "now" the place feed uses for its first minute.
    val justNow = stringResource(R.string.place_feed_time_now)
    val relativeTime by produceState(
        initialValue = conversationRelativeTime(conversation.latestMessageAt, justNow),
        conversation.latestMessageAt,
        justNow,
    ) {
        while (true) {
            value = conversationRelativeTime(conversation.latestMessageAt, justNow)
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
    val isUnread = conversation.unreadCount > 0
    val hasDraft = !conversation.draft.isNullOrBlank()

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
            .clickable(onClick = onClick)
            .heightIn(min = 68.dp)
            .padding(start = PaperSpacing.Card, end = 4.dp, top = 10.dp, bottom = 10.dp),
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
                        modifier = Modifier.size(12.dp),
                        tint = palette.accentGreen
                    )

                    conversation.transport == DirectMessageTransport.NOSTR -> Icon(
                        painter = painterResource(R.drawable.ic_spec_globe),
                        contentDescription = stringResource(
                            R.string.offline_reachable_via_nostr
                        ),
                        modifier = Modifier.size(12.dp),
                        tint = palette.accentPurple
                    )

                    else -> Icon(
                        imageVector = Icons.Outlined.Circle,
                        contentDescription = stringResource(R.string.offline_not_in_mesh),
                        modifier = Modifier.size(10.dp),
                        tint = palette.inkFaint
                    )
                }
            }
        )

        Spacer(modifier = Modifier.width(12.dp))

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            // Name, quiet state glyphs, and the time pushed to the end.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = truncateNickname(baseNameRaw),
                        style = MaterialTheme.typography.bodyLarge.copy(
                            fontWeight = if (isUnread) FontWeight.SemiBold else FontWeight.Medium
                        ),
                        color = if (isOffline) palette.inkMuted else palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (suffix.isNotEmpty()) {
                        Text(
                            text = suffix,
                            style = PaperType.monoValue,
                            color = palette.inkFaint,
                            maxLines = 1,
                            modifier = Modifier.padding(start = 2.dp)
                        )
                    }
                    if (conversation.isPinned) {
                        Icon(
                            Icons.Filled.PushPin,
                            contentDescription = pinDescription,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(13.dp),
                            tint = palette.inkFaint
                        )
                    }
                    if (conversation.isMuted) {
                        Icon(
                            Icons.Outlined.NotificationsOff,
                            contentDescription = muteDescription,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(13.dp),
                            tint = palette.inkFaint
                        )
                    }
                }
                MonoLabel(
                    modifier = Modifier.padding(start = 8.dp),
                    text = relativeTime,
                    color = if (isUnread && !conversation.isMuted) palette.accentOrange else palette.inkFaint
                )
            }
            // Latest message (or the unsent draft) and the unread count.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = messagePreview,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (hasDraft) FontWeight.Medium else FontWeight.Normal
                    ),
                    color = when {
                        hasDraft -> palette.accentOrange
                        isUnread -> palette.ink
                        else -> palette.inkMuted
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                PeerUnreadBadge(
                    count = conversation.unreadCount,
                    modifier = Modifier.padding(start = 8.dp)
                )
            }
        }

        Box {
            IconButton(
                onClick = { showActions = true },
                modifier = Modifier.size(44.dp)
            ) {
                Icon(
                    Icons.Default.MoreVert,
                    contentDescription = stringResource(R.string.conversation_actions),
                    tint = palette.inkFaint,
                    modifier = Modifier.size(20.dp)
                )
            }
            PaperDropdownMenu(
                expanded = showActions,
                onDismissRequest = { showActions = false }
            ) {
                ConversationMenuItem(
                    text = pinDescription,
                    icon = Icons.Filled.PushPin,
                    onClick = {
                        showActions = false
                        onTogglePinned()
                    }
                )
                ConversationMenuItem(
                    text = muteDescription,
                    icon = Icons.Outlined.NotificationsOff,
                    onClick = {
                        showActions = false
                        onToggleMuted()
                    }
                )
                ConversationMenuItem(
                    text = readActionDescription,
                    icon = if (isUnread) {
                        Icons.Outlined.MarkEmailRead
                    } else {
                        Icons.Outlined.MarkEmailUnread
                    },
                    onClick = {
                        showActions = false
                        onReadStateRequested()
                    }
                )
                ConversationMenuItem(
                    text = stringResource(R.string.delete),
                    icon = Icons.Outlined.Delete,
                    destructive = true,
                    onClick = {
                        showActions = false
                        onDeleteRequested()
                    }
                )
            }
        }
    }
}

@Composable
private fun ConversationMenuItem(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    destructive: Boolean = false
) {
    val palette = LocalBitchatPalette.current
    val tint = if (destructive) palette.accentRed else palette.ink
    DropdownMenuItem(
        text = {
            Text(text = text, style = MaterialTheme.typography.bodyMedium, color = tint)
        },
        leadingIcon = {
            Icon(icon, contentDescription = null, tint = if (destructive) tint else palette.inkMuted, modifier = Modifier.size(20.dp))
        },
        onClick = onClick
    )
}

/** "now" inside the first minute, where the platform would say "0 min. ago"; relative after that. */
private fun conversationRelativeTime(timestamp: Long, justNow: String): String {
    val now = System.currentTimeMillis()
    if (now - timestamp < DateUtils.MINUTE_IN_MILLIS) return justNow
    return DateUtils.getRelativeTimeSpanString(
        timestamp,
        now,
        DateUtils.MINUTE_IN_MILLIS,
        DateUtils.FORMAT_ABBREV_RELATIVE
    ).toString()
}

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
        isOffline -> palette.inkFaint
        else -> assignedColor
    }
    // The presence line under the name, mirroring the avatar badge in words.
    val presenceText = when {
        isConnected -> connectionDescription
        showNostrGlobe -> stringResource(R.string.cd_reachable_via_nostr)
        else -> stringResource(R.string.cd_offline_favorite)
    }
    val presenceDot = when {
        isConnected -> palette.accentGreen
        showNostrGlobe -> palette.accentPurple
        else -> palette.inkFaint
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PeerRowMinHeight)
            .clickable(onClick = onItemClick)
            .padding(horizontal = PaperSpacing.Card, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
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
                        modifier = Modifier.size(12.dp),
                        tint = palette.accentGreen
                    )

                    showNostrGlobe -> Icon(
                        painter = painterResource(R.drawable.ic_spec_globe),
                        contentDescription = stringResource(R.string.cd_reachable_via_nostr),
                        modifier = Modifier.size(12.dp),
                        tint = palette.accentPurple
                    )

                    else -> Icon(
                        imageVector = Icons.Outlined.Circle,
                        contentDescription = stringResource(R.string.cd_offline_favorite),
                        modifier = Modifier.size(10.dp),
                        tint = palette.inkFaint
                    )
                }
            }
        )

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = baseName,
                    style = MaterialTheme.typography.bodyLarge.copy(
                        fontWeight = if (isMe || unreadCount > 0) FontWeight.SemiBold else FontWeight.Medium
                    ),
                    color = when {
                        isMe -> palette.accentOrange
                        isOffline -> palette.inkMuted
                        else -> palette.ink
                    },
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f, fill = false)
                )

                if (suffix.isNotEmpty()) {
                    Text(
                        text = suffix,
                        style = PaperType.monoValue,
                        color = palette.inkFaint,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 2.dp)
                    )
                }
            }
            PeerPresenceLabel(text = presenceText, dotColor = presenceDot)
        }

        PeerUnreadBadge(count = unreadCount)

        if (isSelected) {
            // The conversation open behind this sheet: a small ink mark, like a bookmark.
            PaperDot(color = palette.ink, size = 8.dp)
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
    onDismiss: () -> Unit,
    onShowSecurityVerification: (String) -> Unit = { viewModel.showSecurityVerificationSheet() },
    onOpenWalkieTalkie: (com.bitchat.android.ui.walkie.WalkieTarget.Direct) -> Unit = {}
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

    val verifiedFingerprints by viewModel.verifiedFingerprints.collectAsStateWithLifecycle()
    val wifiAwareConnected by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers.collectAsStateWithLifecycle()
    val contactResolution = remember(peerID, connectedPeers, favoritePeers) {
        ContactDirectory.resolve(peerID)
    }
    val activeMeshPeerID = contactResolution.meshPeerID
    val isWifiAware = activeMeshPeerID in wifiAwareConnected.keys || peerID in wifiAwareConnected.keys

    // Start private chat when screen opens and release ownership cleanly when popped.
    LaunchedEffect(peerID) {
        viewModel.startPrivateChat(peerID)
    }
    DisposableEffect(peerID) {
        onDispose {
            viewModel.endPrivateChatIfShowing(peerID)
        }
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
                viewModel.displayNameForGeohashConversation(fullPubkey, gh)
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
            else -> palette.inkMuted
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

    if (isPresented) {
        BitchatScreenContainer(
            modifier = Modifier.imePadding()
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

                    PaperDivider()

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

                    var trackedDraftPeerID by remember { mutableStateOf<String?>(null) }
                    var messageText by remember {
                        val initial = viewModel.conversationDraft(peerID)
                        mutableStateOf(
                            androidx.compose.ui.text.input.TextFieldValue(
                                text = initial,
                                selection = androidx.compose.ui.text.TextRange(initial.length)
                            )
                        )
                    }
                    LaunchedEffect(peerID) {
                        val resolved = resolvePrivateChatDraftOnPeerChange(
                            previousPeerID = trackedDraftPeerID,
                            newPeerID = peerID,
                            currentValue = messageText,
                            canonicalize = ContactDirectory::canonicalConversationId,
                            loadDraft = viewModel::conversationDraft
                        )
                        trackedDraftPeerID = peerID
                        if (resolved != messageText) {
                            messageText = resolved
                        }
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
                    color = palette.paper
                ) {
                    val isPage = LocalPresentation.current == Presentation.Page
                    val dismiss = LocalSheetDismiss.current
                    ConversationHeader(
                        navigation = if (isPage) {
                            { BackButton(onClick = onDismiss, modifier = Modifier.padding(end = 2.dp)) }
                        } else {
                            null
                        },
                        leadingIconRes = if (isGroupConversation) {
                            R.drawable.ic_spec_people
                        } else {
                            conversationTransportIcon(
                                isReachedOverInternet = isNostrPeer || isNostrReachableFavorite,
                                isWifiAware = isWifiAware,
                                isDirect = isDirect
                            )
                        },
                        // Colour is information: purple when the peer is reached over Nostr,
                        // green while the mesh link is up, ink for a group.
                        leadingIconTint = when {
                            isGroupConversation -> palette.ink
                            isNostrPeer || isNostrReachableFavorite -> palette.accentPurple
                            isConnected -> palette.accentGreen
                            else -> palette.inkFaint
                        },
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
                                    onClick = { onOpenWalkieTalkie(target) },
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
                                    tint = palette.inkMuted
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
                                        tint = palette.accentGreen
                                    )
                                }
                            }

                            // Keep the lock outermost: from the trailing edge inward the security
                            // cluster reads (close, as a sheet) encryption, verification, favorite.
                            if (!isNostrPeer && !isNostrReachableFavorite) {
                                ConversationHeaderAction(
                                    onClick = { onShowSecurityVerification(peerID) },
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

                        if (!isPage) {
                            CloseButton(onClick = { dismiss?.invoke() ?: onDismiss() })
                        }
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
    val palette = LocalBitchatPalette.current
    PeerSheetSection(
        title = stringResource(R.string.bridge_people_section_title),
        count = participants.size,
        modifier = modifier
    ) {
        PaperCard(modifier = Modifier.fillMaxWidth()) {
            participants.forEachIndexed { index, person ->
                if (index > 0) PaperDivider(startInset = ChannelRowDividerInset)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .padding(horizontal = PaperSpacing.Card, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    PaperRowIcon(icon = Icons.Filled.Hub, tint = palette.inkMuted)
                    Text(
                        text = person.displayName,
                        style = MaterialTheme.typography.bodyLarge,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
