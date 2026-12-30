package com.bitchat.android.ui.people

import android.content.Context
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.R
import com.bitchat.android.chat.ConversationSummary
import com.bitchat.android.chat.session.ConversationDeletionNotice
import com.bitchat.android.conversations.ConversationStoreState
import com.bitchat.android.core.ui.BitchatScreenContainer
import com.bitchat.android.core.ui.ConfirmationDialog
import com.bitchat.android.core.ui.SearchField
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.core.ui.easedHeight
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.chat.NearbyOffCard
import com.bitchat.android.ui.groups.NewGroupSheet
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.util.RtlBidiHelper
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** How long the page may take to find the people it was opened for. */
private const val PEOPLE_WAIT_MS = 1_000L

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
    modifier: Modifier = Modifier,
    onShowAddFriend: () -> Unit = {},
    /** Opens at the people around instead of at the newest conversation. */
    startsAtPeople: Boolean = false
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
    val entries = MeshPeerListEntries(
        conversations = conversations,
        favorites = people?.favorites.orEmpty(),
        channels = joinedChannels.toList(),
        geohashPeople = geohashPeople,
        others = if (isLocationChannel) emptyList() else people?.others.orEmpty(),
        bridgedPeople = bridgedPeople
    )
    val matching = entries.matching(search)
    val arranged = rememberArrangedItems(
        MeshPeerListContent(
            isLoaded = people != null && storeState !is ConversationStoreState.Loading,
            hasNearbyCard = !isLocationChannel,
            notice = when {
                conversations.isEmpty() && storeState is ConversationStoreState.Loading -> NetworkNoticeKind.LOADING
                conversations.isEmpty() && storeState is ConversationStoreState.Error -> NetworkNoticeKind.ERROR
                isSearching && matching.count == 0 -> NetworkNoticeKind.NO_RESULTS
                entries.count == 0 && people != null -> NetworkNoticeKind.EMPTY
                else -> null
            },
            entries = matching
        ),
        MeshPeerListContent::arrangement
    )

    var showsNewGroup by rememberSaveable { mutableStateOf(false) }
    // Not saved: this page may be gone, under the chat of the new group, before the sheet is.
    var isNewGroupClosing by remember { mutableStateOf(false) }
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
    // Made out here, where they are remembered: inside the list they would be new each time it is
    // built, and every row with them.
    val openPerson: (NetworkPerson) -> Unit = { openConversation(it.peerID, it.displayName) }
    val openChannel: (String) -> Unit = { channel ->
        if (channel.startsWith("@")) {
            val name = channel.removePrefix("@")
            peerNicknames.entries.firstOrNull { it.value == name }
                ?.let { openConversation(it.key, name) }
        } else {
            viewModel.cancelPendingChatOpen()
            viewModel.switchToChannel(channel)
            onDismiss()
        }
    }
    val leaveChannel: (String) -> Unit = { leavingChannel = it }
    val isCurrentChannel: (String) -> Boolean = { it == currentChannel }
    val unreadCountOf: (String) -> Int = { unreadChannelMessages[it] ?: 0 }

    val deletionNotice by viewModel.deletionNotice.collectAsStateWithLifecycle()
    LaunchedEffect(deletionNotice) {
        deletionNotice?.let { showDeletionNotice(it, viewModel, snackbarHostState, context) }
    }

    val listState = rememberLazyListState()
    var hasFoundPeople by rememberSaveable { mutableStateOf(!startsAtPeople) }
    LaunchedEffect(Unit) {
        if (hasFoundPeople) return@LaunchedEffect
        // They are loaded with the page. Whoever turns up later must not move what is being read.
        withTimeoutOrNull(PEOPLE_WAIT_MS) {
            snapshotFlow { arranged.current.peopleIndex() }
                .filterNotNull()
                .first()
        }?.let { listState.scrollToItem(it) }
        hasFoundPeople = true
    }
    val isScrolled by remember {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0
        }
    }
    val topBarAlpha by animateFloatAsState(
        targetValue = if (isScrolled) 1f else 0f,
        label = "topBarAlpha"
    )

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
            item(key = "search", contentType = "search") {
                PaperReveal(visible = entries.count > 0 || isSearching) {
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

            val content = arranged.current
            val shown = content.entries
            if (content.hasNearbyCard) {
                item(key = "nearby_off") {
                    NearbyOffCard(
                        accessPrompts,
                        Modifier.padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, bottom = 12.dp),
                        isWanted = !isSearching
                    )
                }
            }

            peerListNoticeItem(content.notice, arranged)

            conversationCardItems(
                conversations = shown.conversations,
                favorites = shown.favorites,
                arranged = arranged,
                directPeerIDs = directPeerIDs,
                wifiAwarePeerIDs = wifiAwarePeerIDs,
                viewModel = viewModel,
                myFingerprint = myFingerprint,
                actions = conversationActions,
                onOpenPerson = openPerson
            )
            joinedChannelItems(
                channels = shown.channels,
                arranged = arranged,
                isSelected = isCurrentChannel,
                unreadCount = unreadCountOf,
                onOpen = openChannel,
                onLeave = leaveChannel
            )
            shown.geohashPeople?.let {
                geohashPeopleItems(
                    people = it,
                    arranged = arranged,
                    viewModel = viewModel,
                    onOpen = { person -> viewModel.startGeohashDM(person.id) }
                )
            }
            nearbyPeopleItems(
                people = shown.others,
                arranged = arranged,
                viewModel = viewModel,
                onOpen = openPerson
            )
            bridgedPeopleItems(shown.bridgedPeople, arranged)
        }

        MeshPeerListTopBar(
            backgroundAlpha = topBarAlpha,
            onShowAddFriend = onShowAddFriend,
            onShowVerification = onShowVerification.takeIf { !isLocationChannel },
            onClose = {
                viewModel.cancelPendingChatOpen()
                onDismiss()
            }
        )

        MeshPeerListFooter(
            showsNewGroupButton = !isSearching,
            isExpanded = !isScrolled,
            onNewGroup = { showsNewGroup = true },
            snackbarHostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(bottomInsets)
                .padding(PaperSpacing.Screen)
        )
    }

    if (showsNewGroup || isNewGroupClosing) {
        NewGroupSheet(
            viewModel = viewModel,
            accessPrompts = accessPrompts,
            // A created group opens its own chat on top of this page.
            onCreated = {
                isNewGroupClosing = true
                showsNewGroup = false
            },
            onDismiss = {
                isNewGroupClosing = false
                showsNewGroup = false
            }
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

/** The title, the way out, and the way to a code to scan where [onShowVerification] offers one. */
@Composable
private fun MeshPeerListTopBar(
    backgroundAlpha: Float,
    onShowAddFriend: () -> Unit,
    onShowVerification: (() -> Unit)?,
    onClose: () -> Unit
) {
    BitchatSheetTopBar(
        title = { BitchatSheetTitle(text = stringResource(id = R.string.messages_title)) },
        backgroundAlpha = backgroundAlpha,
        actions = {
            PaperIsland {
                PaperIslandAction(
                    icon = PaperIcons.UserPlus,
                    contentDescription = stringResource(R.string.friend_invite_title),
                    onClick = onShowAddFriend
                )
                if (onShowVerification != null) {
                    PaperIslandAction(
                        icon = PaperIcons.QrCode,
                        contentDescription = stringResource(R.string.verify_title),
                        onClick = onShowVerification
                    )
                }
            }
        },
        onClose = onClose,
    )
}

/** What floats over the end of the list: the button for a new group, and notices below it. */
@Composable
private fun MeshPeerListFooter(
    showsNewGroupButton: Boolean,
    isExpanded: Boolean,
    onNewGroup: () -> Unit,
    snackbarHostState: SnackbarHostState,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.End,
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        PaperReveal(visible = showsNewGroupButton, style = PaperRevealStyle.Overlay) {
            NewGroupButton(isExpanded = isExpanded, onClick = onNewGroup)
        }
        // The bar itself only fades, at the bottom of the room that opens for it.
        Box(
            Modifier.easedHeight(
                tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
                Alignment.Bottom
            )
        ) {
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
