package com.bitchat.android.ui

import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Verified
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.withStrokeScale
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.R
import android.text.format.DateUtils
import android.util.Log
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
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
import com.bitchat.android.core.ui.component.paper.PaperCardSlice
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.favorites.FavoriteRelationship
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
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

    // Scroll state for animated top bar
    val listState = rememberLazyListState()
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        label = "topBarAlpha"
    )


    val palette = LocalPaperPalette.current

    if (isPresented) {
        BitchatScreenContainer(
            modifier = modifier,
            extendsBehindNavigationBar = true
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(
                        top = 72.dp,
                        bottom = 32.dp + WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    )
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
                                    Icon(PaperIcons.Search, contentDescription = null)
                                },
                                trailingIcon = if (conversationQuery.isNotEmpty()) {
                                    {
                                        IconButton(onClick = { conversationQuery = "" }) {
                                            Icon(
                                                PaperIcons.Close,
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
                                            icon = PaperIcons.TriangleAlert,
                                            tint = palette.accentRed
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
                                    icon = PaperIcons.SearchX,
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
                                    viewModel.showPrivateChatSheet(conversationID, onOpening = onDismiss)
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
                                    viewModel.showPrivateChatSheet(conversationID, onOpening = onDismiss)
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
                                                        viewModel.showPrivateChatSheet(peerID, onOpening = onDismiss)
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
                                        viewModel.showPrivateChatSheet(peerID, onOpening = onDismiss)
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
                                    viewModel.showPrivateChatSheet(groupPeerID, onOpening = onDismiss)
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
                                icon = PaperIcons.QrCode,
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
                        .navigationBarsPadding()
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
                icon = PaperIcons.Trash,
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
private val ChannelRowDividerInset = PaperRowIconInset

/** The `#` of the channel being read, in the heavier cut that goes with its bold name. */
private val SelectedHash by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Hash.withStrokeScale(1.5f) }

@Composable
private fun ChannelRow(
    channel: String,
    isSelected: Boolean,
    unreadCount: Int,
    onChannelClick: () -> Unit,
    onLeaveChannel: () -> Unit,
) {
    val palette = LocalPaperPalette.current

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = PeerRowMinHeight)
            .clickable(onClick = onChannelClick)
            .padding(start = PaperSpacing.Card, end = 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // The current channel's mark is solid ink at a heavier stroke; the others stay quiet.
        PaperRowIcon(
            icon = if (isSelected) SelectedHash else PaperIcons.Hash,
            tint = if (isSelected) palette.ink else palette.inkMuted
        )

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
            icon = PaperIcons.Close,
            contentDescription = stringResource(R.string.close_plain),
            onClick = onLeaveChannel,
            size = 32.dp,
            iconSize = 18.dp,
            flat = true,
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
    val palette = LocalPaperPalette.current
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
                MonoLabel(text = title, style = PaperType.monoSection, color = palette.sectionLabel)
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
        return if (key == viewModel.myPeerID) "You" else (peerNicknames[key] ?: viewModel.resolvePeerDisplayNameForFingerprint(key))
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
                    color = LocalPaperPalette.current.inkMuted,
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
        
                        val displayName = if (peerID == viewModel.myPeerID) "You" else (peerNicknames[peerID] ?: viewModel.resolvePeerDisplayNameForFingerprint(peerID))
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
            icon()
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = LocalPaperPalette.current.inkMuted
            )
        }
    }
}

/** Empty conversations, or a search with no matches: a bare glyph and one calm line. */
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
    val palette = LocalPaperPalette.current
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
                    // Delete is destructive: warm red paired with its accessible foreground.
                    val background = if (startToEnd) palette.sunken else palette.accentRed
                    val foreground = if (startToEnd) palette.ink else palette.onAccentRed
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
                                if (markRead) PaperIcons.MailOpen
                                else PaperIcons.Mail
                            } else {
                                PaperIcons.Trash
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
    val palette = LocalPaperPalette.current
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
    val peerIdentity = peerIdentityForConversation(conversation.conversationID, conversation.nostrPubkey)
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
                        imageVector = PaperIcons.Circle,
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
                            PaperIcons.Pin,
                            contentDescription = pinDescription,
                            modifier = Modifier
                                .padding(start = 6.dp)
                                .size(13.dp),
                            tint = palette.inkFaint
                        )
                    }
                    if (conversation.isMuted) {
                        Icon(
                            PaperIcons.BellOff,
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
                    PaperIcons.EllipsisVertical,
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
                    icon = PaperIcons.Pin,
                    onClick = {
                        showActions = false
                        onTogglePinned()
                    }
                )
                ConversationMenuItem(
                    text = muteDescription,
                    icon = PaperIcons.BellOff,
                    onClick = {
                        showActions = false
                        onToggleMuted()
                    }
                )
                ConversationMenuItem(
                    text = readActionDescription,
                    icon = if (isUnread) {
                        PaperIcons.MailOpen
                    } else {
                        PaperIcons.Mail
                    },
                    onClick = {
                        showActions = false
                        onReadStateRequested()
                    }
                )
                ConversationMenuItem(
                    text = stringResource(R.string.delete),
                    icon = PaperIcons.Trash,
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
    val palette = LocalPaperPalette.current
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
    val palette = LocalPaperPalette.current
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
                        imageVector = PaperIcons.Circle,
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
    onOpenWalkieTalkie: (com.bitchat.android.ui.walkie.WalkieTarget) -> Unit = {}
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
    var showCrewRadar by rememberSaveable(peerID) { mutableStateOf(false) }
    val pendingCrewRadarPeer by viewModel.pendingCrewRadarPeer.collectAsStateWithLifecycle()
    LaunchedEffect(peerID, pendingCrewRadarPeer) {
        if (viewModel.consumePendingCrewRadar(peerID)) {
            showCrewRadar = true
        }
    }
    if (isPresented && showCrewRadar && group != null) {
        CrewRadarSheet(
            group = group,
            myFingerprint = remember(group) { viewModel.getMyFingerprint().lowercase() },
            onDismiss = { showCrewRadar = false }
        )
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
            group?.let { RtlBidiHelper.isolateLtr("#${it.name} (${it.members.size})") } ?: privateGroupLabel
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
            RtlBidiHelper.isolateLtr("#$gh/@$name")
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

    val palette = LocalPaperPalette.current
    // Three-state star: grey outline (no relation), orange outline (they favorited us),
    // filled orange (we favorited them, mutual or not).
    val favoriteStarTint by animatePaperColorAsState(
        targetValue = when {
            isFavorite || theyFavoritedUs -> palette.accentOrange
            else -> palette.inkMuted
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "favoriteStarTint"
    )
    // Live voice runs over Noise sessions on the mesh: with one person, or each group member.
    val walkieTarget = when {
        isGroupConversation -> group?.let {
            com.bitchat.android.ui.walkie.WalkieTarget.Group(it.peerID, it.name)
        }
        isNostrPeer || isNostrReachableFavorite -> null
        else -> com.bitchat.android.ui.walkie.WalkieTarget.Direct(
            peerID = peerID,
            meshPeerID = activeMeshPeerID ?: peerID,
            displayName = displayName
        )
    }
    if (isPresented && group != null) {
        LaunchedEffect(group.peerID, group.members, connectedPeers) {
            viewModel.prepareGroupLiveVoice(group.peerID)
        }
    }
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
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
                var forceScrollToBottom by remember { mutableStateOf(false) }
                var isScrolledUp by remember { mutableStateOf(false) }
                var viewedImage by remember { mutableStateOf<Pair<List<String>, Int>?>(null) }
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

                ConversationScaffold(
                    topContentPadding = ChatHeaderHeight + ConversationHeaderFadeHeight,
                    modifier = Modifier.fillMaxSize(),
                    composer = {
                        ChatInputSection(
                            messageText = messageText,
                            onMessageTextChange = { newText ->
                                messageText = newText
                                viewModel.setConversationDraft(peerID, newText.text)
                                // Do not update the shared suggestion state here: this screen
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
                            // Groups carry voice but no photos. A throwaway geohash identity gets
                            // no media at all.
                            showMediaButtons = if (isGroupConversation) group != null else !isNostrPeer,
                            showImageButton = !isGroupConversation,
                            onOpenWalkieTalkie = walkieTarget?.let { target ->
                                {
                                    focusManager.clearFocus()
                                    onOpenWalkieTalkie(target)
                                }
                            },
                            isPrivatePeerTalking = walkieTarget != null &&
                                com.bitchat.android.ui.walkie.WalkieTalkieRules
                                    .talkerFor(walkieTarget, liveTalkers) != null,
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
                    },
                    messages = { listPadding ->
                        MessagesList(
                            timeline = messages,
                            currentUserNickname = nickname,
                            meshService = viewModel.meshServiceFacade,
                            modifier = Modifier.fillMaxSize(),
                            conversationKey = "dm:$peerID",
                            isGroupConversation = isGroupConversation,
                            replyLabels = replyLabels,
                            contentPadding = listPadding,
                            forceScrollToBottom = forceScrollToBottom,
                            onScrolledUpChanged = { isUp -> isScrolledUp = isUp },
                            onNicknameClick = { /* handle mention */ },
                            reactionPicker = reactionPicker,
                            // Plain NIP-17 clients would get BitChat's reaction text as a message.
                            onToggleReaction = if (isStandardNostrContact) null else { message, emoji ->
                                viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
                            },
                            onCancelTransfer = { msg -> viewModel.cancelMediaSend(msg.id) },
                            onRetryFailed = { msg -> viewModel.retryFailedMessage(msg, peerID) },
                            onImageClick = { _, paths, index ->
                                viewedImage = paths to index
                            }
                        )
                    },
                    scrollToBottom = {
                        AnimatedVisibility(
                            visible = isScrolledUp,
                            enter = fadeIn(tween(BitchatMotion.STANDARD_MS)),
                            exit = fadeOut(tween(BitchatMotion.QUICK_MS)),
                        ) {
                            PaperIconButton(
                                icon = PaperIcons.ArrowDown,
                                contentDescription = stringResource(R.string.cd_scroll_to_bottom),
                                onClick = { forceScrollToBottom = !forceScrollToBottom },
                                size = 44.dp,
                                iconSize = 20.dp,
                            )
                        }
                    },
                )

                // Header. Built from the same tokens as the main chat header rather than a
                // TopAppBar, so moving between the timeline and a conversation does not shift the
                // bar's height, insets or type.
                Column(modifier = Modifier.align(Alignment.TopCenter)) {
                    Surface(color = palette.paper) {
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
                            title = titleText
                        ) {
                            if (group != null) {
                                ConversationHeaderAction(
                                    onClick = { showCrewRadar = true },
                                    contentDescription = stringResource(R.string.cd_crew_radar)
                                ) {
                                    Icon(
                                        imageVector = PaperIcons.Radar,
                                        contentDescription = null,
                                        modifier = Modifier.size(HeaderIconSize),
                                        tint = palette.inkMuted
                                    )
                                }
                                ConversationHeaderAction(
                                    onClick = { showGroupInfo = true },
                                    contentDescription = stringResource(R.string.group_info)
                                ) {
                                    Icon(
                                        imageVector = PaperIcons.Info,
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
                    ConversationHeaderFade()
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

                viewedImage?.let { (paths, index) ->
                    com.bitchat.android.ui.media.FullScreenImageViewer(
                        imagePaths = paths,
                        initialIndex = index.coerceAtLeast(0),
                        onClose = { viewedImage = null }
                    )
                }
            }
        }
    }
}

@Composable
private fun BridgedPeopleSection(
    participants: List<com.bitchat.android.bridge.BridgedParticipant>,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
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
                    PaperRowIcon(icon = PaperIcons.Mesh, tint = palette.inkMuted)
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
