package com.bitchat.android.ui

import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.chat.session.ConversationDeletionNotice
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import android.content.Context
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.withStrokeScale
import com.bitchat.android.R
import com.bitchat.android.util.RtlBidiHelper
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.onboarding.AccessPromptsViewModel
import kotlinx.coroutines.launch
import com.bitchat.android.services.ConversationStoreState

/**
 * Everyone we can talk to: conversations and favorites in one list, then the rest of the mesh or
 * of the selected location channel. The crowd comes last, because it can be any size.
 */
@Composable
fun MeshPeerListSheet(
    isPresented: Boolean,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    onShowVerification: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (!isPresented) return
    val conversations by viewModel.conversations.collectAsStateWithLifecycle()
    val storeState by viewModel.conversationStoreState.collectAsStateWithLifecycle()
    val joinedChannels by viewModel.joinedChannels.collectAsStateWithLifecycle()
    val currentChannel by viewModel.currentChannel.collectAsStateWithLifecycle()
    val unreadChannelMessages by viewModel.unreadChannelMessages.collectAsStateWithLifecycle()
    val peerNicknames by viewModel.peerNicknames.collectAsStateWithLifecycle()
    val selectedLocationChannel by viewModel.selectedLocationChannel.collectAsStateWithLifecycle()
    val bridgeUiState by viewModel.bridgeUiState.collectAsStateWithLifecycle()
    val peerDirect by viewModel.peerDirect.collectAsStateWithLifecycle()
    val wifiAwareConnected by com.bitchat.android.wifiaware.WifiAwareController.connectedPeers
        .collectAsStateWithLifecycle()
    val directPeerIDs = remember(peerDirect) {
        peerDirect.filterValues { it }.keys.mapTo(mutableSetOf()) { it.lowercase() }
    }
    val wifiAwarePeerIDs = remember(wifiAwareConnected) {
        wifiAwareConnected.keys.mapTo(mutableSetOf()) { it.lowercase() }
    }
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    val conversationAliases = remember(conversations) {
        conversations.flatMapTo(mutableSetOf()) { it.identityAliases }
    }
    val people = rememberNetworkPeople(viewModel, conversationAliases)
    val isLocationChannel = selectedLocationChannel is ChannelID.Location
    val geohashPeople = if (isLocationChannel) {
        rememberGeohashPeople(viewModel, conversationAliases)
    } else {
        null
    }
    val bridgedPeople = if (isLocationChannel) emptyList() else bridgeUiState.participants

    var query by rememberSaveable { mutableStateOf("") }
    val search = query.trim()
    val isSearching = search.isNotEmpty()
    fun matches(vararg texts: String?) =
        !isSearching || texts.any { it?.contains(search, ignoreCase = true) == true }

    val shownConversations = conversations.filter {
        matches(it.displayName, it.latestMessagePreview, it.latestSenderName, it.draft)
    }
    val shownFavorites = people?.favorites.orEmpty().filter { matches(it.displayName) }
    val shownChannels = joinedChannels.filter { matches(it) }
    val shownOthers = if (isLocationChannel) emptyList()
    else people?.others.orEmpty().filter { matches(it.displayName) }
    val shownGeohashPeople = geohashPeople?.filtered { matches(it.displayName) }
    val shownBridged = bridgedPeople.filter { matches(it.displayName) }

    val entryCount = conversations.size + (people?.favorites?.size ?: 0) + joinedChannels.size +
        bridgedPeople.size + (geohashPeople?.count ?: people?.others?.size ?: 0)
    val shownCount = shownConversations.size + shownFavorites.size + shownChannels.size +
        shownOthers.size + shownBridged.size + (shownGeohashPeople?.count ?: 0)

    var showsNewGroup by rememberSaveable { mutableStateOf(false) }
    var leaving by remember { mutableStateOf<ConversationSummary?>(null) }
    var leavingChannel by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    // A blocked person has no chat to open, so their row offers to unblock them.
    var unblocking by remember { mutableStateOf<Pair<String, String>?>(null) }
    fun openConversation(conversationID: String, name: String) {
        if (viewModel.privateChatManager.isPeerBlocked(conversationID)) {
            unblocking = conversationID to name
        } else {
            // Opens on top of this page, so leaving the chat comes back here.
            viewModel.showPrivateChatSheet(conversationID)
        }
    }
    val conversationActions = ConversationActions(
        onOpen = { openConversation(it.conversationID, it.displayName) },
        onTogglePinned = { viewModel.toggleConversationPinned(it.conversationID) },
        onToggleMuted = { viewModel.toggleConversationMuted(it.conversationID) },
        onSetRead = { conversation, isRead ->
            scope.launch { viewModel.setConversationRead(conversation.conversationID, isRead) }
        },
        // A chat can be brought back, so it goes at once. Leaving a group or channel cannot be undone.
        onRemove = { conversation ->
            if (conversation.group != null) {
                leaving = conversation
            } else {
                viewModel.deleteConversationWithUndo(
                    conversation.conversationID,
                    conversation.displayName
                )
            }
        }
    )

    val deletionNotice by viewModel.deletionNotice.collectAsStateWithLifecycle()
    LaunchedEffect(deletionNotice) {
        deletionNotice?.let { showDeletionNotice(it, viewModel, snackbarHostState, context) }
    }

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
    val bottomInsets = WindowInsets.navigationBars.union(WindowInsets.ime)
    val navigationBar = bottomInsets.asPaddingValues().calculateBottomPadding()
    BitchatScreenContainer(modifier = modifier, extendsBehindNavigationBar = true) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // Ends clear of the button that floats over the list.
            contentPadding = PaddingValues(top = PageHeaderHeight + 12.dp, bottom = 100.dp + navigationBar)
        ) {
            // Also in a short list: as a fixed first item it keeps the list at the top when a
            // conversation moves up or people are added.
            if (entryCount > 0 || isSearching) {
                item(key = "search", contentType = "search") {
                    SearchField(
                        query = query,
                        onQueryChange = { query = it },
                        placeholder = stringResource(R.string.network_search),
                        modifier = Modifier
                            .padding(horizontal = PaperSpacing.Screen)
                            .padding(bottom = 12.dp)
                    )
                }
            }

            if (!isLocationChannel && !isSearching) {
                item(key = "nearby_off") {
                    NearbyOffCard(
                        accessPrompts,
                        Modifier.padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, bottom = 12.dp)
                    )
                }
            }

            when {
                conversations.isEmpty() && storeState is ConversationStoreState.Loading ->
                    item(key = "loading") {
                        NetworkNotice(
                            icon = PaperIcons.MessageCircle,
                            title = stringResource(R.string.loading_conversations),
                            isLoading = true
                        )
                    }

                conversations.isEmpty() && storeState is ConversationStoreState.Error ->
                    item(key = "error") {
                        NetworkNotice(
                            icon = PaperIcons.TriangleAlert,
                            title = stringResource(R.string.conversation_storage_error)
                        )
                    }

                isSearching && shownCount == 0 ->
                    item(key = "no_results") {
                        NetworkNotice(
                            icon = PaperIcons.SearchX,
                            title = stringResource(R.string.network_no_results)
                        )
                    }

                entryCount == 0 && people != null ->
                    item(key = "empty") {
                        NetworkNotice(
                            icon = PaperIcons.MessagesSquare,
                            title = stringResource(R.string.no_one_connected),
                            text = stringResource(R.string.no_conversations_yet)
                        )
                    }
            }

            // Conversations and favorites share one card.
            val firstCardRows = shownConversations.size + shownFavorites.size
            itemsIndexed(
                items = shownConversations,
                key = { _, conversation -> "conversation:${conversation.conversationID}" },
                contentType = { _, _ -> "conversation" }
            ) { index, conversation ->
                ConversationItem(
                    conversation = conversation,
                    directPeerIDs = directPeerIDs,
                    wifiAwarePeerIDs = wifiAwarePeerIDs,
                    viewModel = viewModel,
                    myFingerprint = myFingerprint,
                    actions = conversationActions,
                    isFirst = index == 0,
                    isLast = index == firstCardRows - 1,
                    modifier = Modifier.animateItem()
                )
            }
            itemsIndexed(
                items = shownFavorites,
                key = { _, person -> "favorite:${person.peerID}" },
                contentType = { _, _ -> "person" }
            ) { index, person ->
                val row = shownConversations.size + index
                NetworkCardRow(
                    isFirst = row == 0,
                    isLast = row == firstCardRows - 1,
                    modifier = Modifier.animateItem()
                ) {
                    NetworkPersonRow(
                        person = person,
                        draft = rememberConversationDraft(viewModel, person.peerID),
                        onClick = { openConversation(person.peerID, person.displayName) }
                    )
                }
            }

            if (shownChannels.isNotEmpty()) {
                item(key = "channels_label", contentType = "label") {
                    NetworkSectionLabel(stringResource(R.string.channels))
                }
                itemsIndexed(
                    items = shownChannels,
                    key = { _, channel -> "channel:$channel" },
                    contentType = { _, _ -> "channel" }
                ) { index, channel ->
                    NetworkCardRow(
                        isFirst = index == 0,
                        isLast = index == shownChannels.lastIndex,
                        modifier = Modifier.animateItem()
                    ) {
                        ChannelRow(
                            channel = channel,
                            isSelected = channel == currentChannel,
                            unreadCount = unreadChannelMessages[channel] ?: 0,
                            onClick = {
                                if (channel.startsWith("@")) {
                                    val name = channel.removePrefix("@")
                                    peerNicknames.entries.firstOrNull { it.value == name }
                                        ?.let { openConversation(it.key, name) }
                                } else {
                                    viewModel.cancelPendingChatOpen()
                                    viewModel.switchToChannel(channel)
                                    onDismiss()
                                }
                            },
                            onLeave = { leavingChannel = channel }
                        )
                    }
                }
            }

            if (shownGeohashPeople != null) {
                geohashPeopleItems(
                    people = shownGeohashPeople,
                    viewModel = viewModel,
                    onOpen = { person -> viewModel.startGeohashDM(person.id) }
                )
            }
            if (shownOthers.isNotEmpty()) {
                item(key = "people_label", contentType = "label") {
                    NetworkSectionLabel(
                        text = stringResource(R.string.section_nearby),
                        count = shownOthers.size,
                        countDescription = stringResource(R.string.people_count_title, shownOthers.size)
                    )
                }
                itemsIndexed(
                    items = shownOthers,
                    key = { _, person -> "person:${person.peerID}" },
                    contentType = { _, _ -> "person" }
                ) { index, person ->
                    NetworkCardRow(
                        isFirst = index == 0,
                        isLast = index == shownOthers.lastIndex,
                        modifier = Modifier.animateItem()
                    ) {
                        NetworkPersonRow(
                            person = person,
                            draft = rememberConversationDraft(viewModel, person.peerID),
                            onClick = { openConversation(person.peerID, person.displayName) }
                        )
                    }
                }
            }
            if (shownBridged.isNotEmpty()) {
                item(key = "bridged_label", contentType = "label") {
                    NetworkSectionLabel(
                        text = stringResource(R.string.bridge_people_section_title),
                        count = shownBridged.size,
                        dotColor = palette.accentPurple
                    )
                }
                itemsIndexed(
                    items = shownBridged,
                    contentType = { _, _ -> "bridged" }
                ) { index, participant ->
                    NetworkCardRow(isFirst = index == 0, isLast = index == shownBridged.lastIndex) {
                        BridgedPersonRow(participant)
                    }
                }
            }
        }

        BitchatSheetTopBar(
            title = { BitchatSheetTitle(text = stringResource(id = R.string.messages_title)) },
            backgroundAlpha = topBarAlpha,
            actions = {
                if (!isLocationChannel) {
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
            onClose = {
                viewModel.cancelPendingChatOpen()
                onDismiss()
            },
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(bottomInsets)
                .padding(PaperSpacing.Screen),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!isSearching) {
                NewGroupButton(isExpanded = !isScrolled, onClick = { showsNewGroup = true })
            }
            SnackbarHost(hostState = snackbarHostState) { data ->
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

    if (showsNewGroup) {
        NewGroupSheet(
            viewModel = viewModel,
            accessPrompts = accessPrompts,
            // A created group opens its own chat on top of this page.
            onDismiss = { showsNewGroup = false }
        )
    }
    unblocking?.let { (conversationID, name) ->
        ConfirmationDialog(
            title = stringResource(R.string.person_unblock_title, name),
            text = stringResource(R.string.person_unblock_text),
            confirm = R.string.person_unblock,
            onConfirm = {
                viewModel.unblockConversation(conversationID)
                openConversation(conversationID, name)
            },
            onDismiss = { unblocking = null },
            confirmStyle = PaperButtonStyle.Primary
        )
    }
    leaving?.let { conversation ->
        ConfirmationDialog(
            title = stringResource(R.string.group_leave_title),
            text = stringResource(R.string.group_leave_explanation),
            confirm = R.string.group_leave,
            onConfirm = {
                viewModel.changeGroup({ leave(conversation.conversationID) }) { result ->
                    if (!result.success) {
                        scope.launch { snackbarHostState.showSnackbar(result.message) }
                    }
                }
            },
            onDismiss = { leaving = null }
        )
    }
    leavingChannel?.let { channel ->
        ConfirmationDialog(
            title = stringResource(R.string.channel_leave_title, RtlBidiHelper.isolateLtr(channel)),
            text = stringResource(R.string.channel_leave_text),
            confirm = R.string.cd_leave_channel,
            onConfirm = { viewModel.leaveChannel(channel) },
            onDismiss = { leavingChannel = null }
        )
    }
}

/**
 * Shows [notice] until it is acted on. The conversation directory ends it after a while, which
 * cancels this and takes the snackbar away.
 */
private suspend fun showDeletionNotice(
    notice: ConversationDeletionNotice,
    viewModel: ChatViewModel,
    snackbarHostState: SnackbarHostState,
    context: Context
) {
    if (notice is ConversationDeletionNotice.Deleted) {
        val result = snackbarHostState.showSnackbar(
            message = context.getString(R.string.conversation_deleted, notice.displayName),
            actionLabel = context.getString(R.string.undo),
            withDismissAction = true,
            duration = SnackbarDuration.Indefinite
        )
        if (result == SnackbarResult.ActionPerformed) {
            viewModel.undoConversationDeletion(notice)
            return
        }
    } else {
        snackbarHostState.showSnackbar(
            context.getString(
                if (notice == ConversationDeletionNotice.DeleteFailed) R.string.conversation_delete_failed
                else R.string.conversation_restore_failed
            )
        )
    }
    viewModel.dismissDeletionNotice(notice)
}

/** The `#` of the channel being read, in the heavier cut that goes with its bold name. */
private val SelectedHash by lazy(LazyThreadSafetyMode.NONE) { PaperIcons.Hash.withStrokeScale(1.5f) }

@Composable
private fun ChannelRow(
    channel: String,
    isSelected: Boolean,
    unreadCount: Int,
    onClick: () -> Unit,
    onLeave: () -> Unit
) {
    val palette = LocalPaperPalette.current
    NetworkRow(
        avatar = {
            // The current channel's mark is solid ink at a heavier stroke; the others stay quiet.
            PaperRowIcon(
                icon = if (isSelected) SelectedHash else PaperIcons.Hash,
                tint = if (isSelected) palette.ink else palette.inkMuted
            )
        },
        onClick = onClick
    ) {
        Row(modifier = Modifier.weight(1f)) {
            NetworkName(
                name = channel.removePrefix("#"),
                isEmphasized = isSelected || unreadCount > 0
            )
        }
        PeerUnreadBadge(count = unreadCount)
        PaperIconButton(
            icon = PaperIcons.Close,
            contentDescription = stringResource(R.string.cd_leave_channel),
            onClick = onLeave,
            size = 32.dp,
            iconSize = 18.dp,
            flat = true,
            tint = palette.inkMuted
        )
    }
}

/** Someone on another mesh island. They take part in the public chat only, so no tap. */
@Composable
private fun BridgedPersonRow(person: com.bitchat.android.bridge.BridgedParticipant) {
    val color = LocalPaperPalette.current.accentPurple
    NetworkRow(
        avatar = {
            PeerAvatar(
                name = person.displayName,
                color = color,
                badge = {
                    Icon(
                        imageVector = PaperIcons.Mesh,
                        contentDescription = null,
                        modifier = Modifier.size(12.dp),
                        tint = color
                    )
                }
            )
        }
    ) {
        NetworkName(name = person.displayName)
    }
}
