package com.bitchat.android.ui

import com.bitchat.android.bridge.BridgedParticipant
import com.bitchat.android.core.ui.component.sheet.HeaderFadeClearance
import com.bitchat.android.core.ui.component.sheet.headerFade
import com.bitchat.android.core.ui.component.paper.rememberArrangedItems
import com.bitchat.android.core.ui.component.paper.itemMotion
import com.bitchat.android.core.ui.component.paper.PaperRevealStyle
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.animatePaperColorAsState
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import com.bitchat.android.model.BitchatMessage
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.ui.session.MessageSender
import com.bitchat.android.ui.session.ConversationDeletionNotice
import android.content.Context
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.withStrokeScale
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.R
import com.bitchat.android.chess.ChessSessionManager
import com.bitchat.android.ui.chess.ChessDialog
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.groups.BitchatGroup
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.*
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.button.BackButton
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.sheet.LocalPresentation
import com.bitchat.android.core.ui.component.sheet.Presentation
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.GroupMember
import com.bitchat.android.ui.media.FullScreenPhotoViewer
import com.bitchat.android.ui.media.ViewerPhoto
import com.bitchat.android.ui.media.viewerPhotosOf
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.onboarding.AccessPrompt
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.services.ContactDirectory
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import com.bitchat.android.services.ConversationStoreState

internal enum class NetworkNoticeKind { LOADING, ERROR, NO_RESULTS, EMPTY }

/** How long the page may take to find the people it was opened for. */
private const val PEOPLE_WAIT_MS = 1_000L

/** What [MeshPeerListSheet] lists. */
internal data class NetworkEntries(
    /** False while some of the lists below are still empty only because they are being read. */
    val isLoaded: Boolean,
    val hasNearbyCard: Boolean,
    val notice: NetworkNoticeKind?,
    val conversations: List<ConversationSummary>,
    val favorites: List<NetworkPerson>,
    val channels: List<String>,
    val geohashPeople: GeohashPeople?,
    val others: List<NetworkPerson>,
    val bridged: List<BridgedParticipant>
) {
    /**
     * Where the crowd begins: the heading above everyone we have neither a conversation with nor
     * marked as a favorite. Null while nobody else is there, or while that is not known yet.
     */
    fun peopleIndex(): Int? {
        val hasPeople = others.isNotEmpty() || bridged.isNotEmpty() ||
            geohashPeople?.sections?.let { it.onLocation.isNotEmpty() || it.teleportedIn.isNotEmpty() } == true
        if (!isLoaded || !hasPeople) return null
        val search = 1
        val nearbyCard = if (hasNearbyCard) 1 else 0
        val noticeRow = if (notice != null) 1 else 0
        val channelRows = if (channels.isEmpty()) 0 else channels.size + 1
        return search + nearbyCard + noticeRow + conversations.size + favorites.size + channelRows
    }

    /** Which items there are and in what order, whatever they show. */
    fun arrangement(): List<Any?> = buildList {
        add(hasNearbyCard)
        add(notice)
        add(conversations.map { it.conversationID })
        add(favorites.map { it.peerID })
        add(channels)
        add(geohashPeople?.sections?.onLocation?.map { it.id })
        add(geohashPeople?.sections?.teleportedIn?.map { it.id })
        add(others.map { it.peerID })
        add(bridged.map { it.pubkey })
    }
}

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
    val arranged = rememberArrangedItems(
        NetworkEntries(
            isLoaded = people != null && storeState !is ConversationStoreState.Loading,
            hasNearbyCard = !isLocationChannel,
            notice = when {
                conversations.isEmpty() && storeState is ConversationStoreState.Loading -> NetworkNoticeKind.LOADING
                conversations.isEmpty() && storeState is ConversationStoreState.Error -> NetworkNoticeKind.ERROR
                isSearching && shownCount == 0 -> NetworkNoticeKind.NO_RESULTS
                entryCount == 0 && people != null -> NetworkNoticeKind.EMPTY
                else -> null
            },
            conversations = shownConversations,
            favorites = shownFavorites,
            channels = shownChannels,
            geohashPeople = shownGeohashPeople,
            others = shownOthers,
            bridged = shownBridged
        ),
        NetworkEntries::arrangement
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
            item(key = "search", contentType = "search") {
                PaperReveal(visible = entryCount > 0 || isSearching) {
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

            val shown = arranged.current
            if (shown.hasNearbyCard) {
                item(key = "nearby_off") {
                    NearbyOffCard(
                        accessPrompts,
                        Modifier.padding(start = PaperSpacing.Screen, end = PaperSpacing.Screen, bottom = 12.dp),
                        isWanted = !isSearching
                    )
                }
            }

            when (shown.notice) {
                null -> Unit

                NetworkNoticeKind.LOADING ->
                    item(key = "loading") {
                        NetworkNotice(
                            icon = PaperIcons.MessageCircle,
                            title = stringResource(R.string.loading_conversations),
                            modifier = itemMotion(arranged),
                            isLoading = true
                        )
                    }

                NetworkNoticeKind.ERROR ->
                    item(key = "error") {
                        NetworkNotice(
                            icon = PaperIcons.TriangleAlert,
                            title = stringResource(R.string.conversation_storage_error),
                            modifier = itemMotion(arranged)
                        )
                    }

                NetworkNoticeKind.NO_RESULTS ->
                    item(key = "no_results") {
                        NetworkNotice(
                            icon = PaperIcons.SearchX,
                            title = stringResource(R.string.network_no_results),
                            modifier = itemMotion(arranged)
                        )
                    }

                NetworkNoticeKind.EMPTY ->
                    item(key = "empty") {
                        NetworkNotice(
                            icon = PaperIcons.MessagesSquare,
                            title = stringResource(R.string.no_one_connected),
                            modifier = itemMotion(arranged),
                            text = stringResource(R.string.no_conversations_yet)
                        )
                    }
            }

            // Conversations and favorites share one card.
            val firstCardRows = shown.conversations.size + shown.favorites.size
            itemsIndexed(
                items = shown.conversations,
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
                    modifier = itemMotion(arranged)
                )
            }
            itemsIndexed(
                items = shown.favorites,
                key = { _, person -> "favorite:${person.peerID}" },
                contentType = { _, _ -> "person" }
            ) { index, person ->
                val row = shown.conversations.size + index
                NetworkCardRow(
                    isFirst = row == 0,
                    isLast = row == firstCardRows - 1,
                    modifier = itemMotion(arranged)
                ) {
                    NetworkPersonRow(
                        person = person,
                        draft = rememberConversationDraft(viewModel, person.peerID),
                        onClick = { openConversation(person.peerID, person.displayName) }
                    )
                }
            }

            if (shown.channels.isNotEmpty()) {
                item(key = "channels_label", contentType = "label") {
                    NetworkSectionLabel(stringResource(R.string.channels), itemMotion(arranged))
                }
                itemsIndexed(
                    items = shown.channels,
                    key = { _, channel -> "channel:$channel" },
                    contentType = { _, _ -> "channel" }
                ) { index, channel ->
                    NetworkCardRow(
                        isFirst = index == 0,
                        isLast = index == shown.channels.lastIndex,
                        modifier = itemMotion(arranged)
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

            shown.geohashPeople?.let { geohashPeople ->
                geohashPeopleItems(
                    people = geohashPeople,
                    arranged = arranged,
                    viewModel = viewModel,
                    onOpen = { person -> viewModel.startGeohashDM(person.id) }
                )
            }
            if (shown.others.isNotEmpty()) {
                item(key = "people_label", contentType = "label") {
                    NetworkSectionLabel(
                        text = stringResource(R.string.section_nearby),
                        modifier = itemMotion(arranged),
                        count = shown.others.size,
                        countDescription = stringResource(R.string.people_count_title, shown.others.size)
                    )
                }
                itemsIndexed(
                    items = shown.others,
                    key = { _, person -> "person:${person.peerID}" },
                    contentType = { _, _ -> "person" }
                ) { index, person ->
                    NetworkCardRow(
                        isFirst = index == 0,
                        isLast = index == shown.others.lastIndex,
                        modifier = itemMotion(arranged)
                    ) {
                        NetworkPersonRow(
                            person = person,
                            draft = rememberConversationDraft(viewModel, person.peerID),
                            onClick = { openConversation(person.peerID, person.displayName) }
                        )
                    }
                }
            }
            if (shown.bridged.isNotEmpty()) {
                item(key = "bridged_label", contentType = "label") {
                    NetworkSectionLabel(
                        text = stringResource(R.string.bridge_people_section_title),
                        modifier = itemMotion(arranged),
                        count = shown.bridged.size,
                        dotColor = palette.accentPurple
                    )
                }
                itemsIndexed(
                    items = shown.bridged,
                    key = { _, participant -> "bridged:${participant.pubkey}" },
                    contentType = { _, _ -> "bridged" }
                ) { index, participant ->
                    NetworkCardRow(
                        isFirst = index == 0,
                        isLast = index == shown.bridged.lastIndex,
                        modifier = itemMotion(arranged)
                    ) {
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
            PaperReveal(visible = !isSearching, style = PaperRevealStyle.Overlay) {
                NewGroupButton(isExpanded = !isScrolled, onClick = { showsNewGroup = true })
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
        Row(modifier = Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            Row(modifier = Modifier.weight(1f)) {
                NetworkName(
                    name = channel.removePrefix("#"),
                    isEmphasized = isSelected || unreadCount > 0
                )
            }
            PeerUnreadBadge(count = unreadCount, gap = 6.dp)
        }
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

/**
 * What an open chat shows. Only the latest message of a chat is kept in memory while it is closed,
 * so its screen shows nothing until the history is read, and keeps the last full list while it
 * slides away. Without this, the messages jump around on the way in and out.
 */
internal class OpenTimeline {
    private var shown: List<BitchatMessage>? = null
    private var wasSelected = false

    /** The messages to draw, or null while the history is still being read. */
    fun update(live: List<BitchatMessage>, isLoaded: Boolean, isSelected: Boolean): List<BitchatMessage>? {
        if (isSelected) wasSelected = true
        val isLeaving = wasSelected && !isSelected
        if (!isLeaving && (isLoaded || shown != null)) shown = live
        return shown
    }
}

/** Who reads what is written in a private chat, and the way it goes there. */
@Composable
private fun privateReach(
    peerID: String,
    isGroup: Boolean,
    group: BitchatGroup?,
    person: ConversationPerson,
    isNostrConnected: Boolean
): ComposerReach {
    if (isGroup) {
        return ComposerReach(
            kind = ReachKind.Group,
            title = group?.name ?: stringResource(R.string.private_group),
            detail = group?.let {
                pluralStringResource(R.plurals.group_member_count, it.members.size, it.members.size)
            }
        )
    }
    val kind = personReach(
        isConnected = person.isConnected,
        isReachedOverNostr = person.isReachedOverNostr,
        sessionState = person.sessionState,
        canFallBackToNostr = person.hasNostrFallback && isNostrConnected
    )
    return rememberSteadyReach(
        conversation = peerID,
        reach = ComposerReach(
            kind = kind,
            title = person.title,
            detail = when (kind) {
                ReachKind.PersonUnprotected -> stringResource(R.string.cd_handshake_failed)
                ReachKind.PersonAway -> stringResource(R.string.composer_reach_waiting)
                ReachKind.PersonOverInternet -> stringResource(R.string.offline_reachable_via_nostr)
                else -> person.reachability
            }
        )
    )
}

/** A chat with one person or a private group. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PrivateChatSheet(
    isPresented: Boolean,
    peerID: String,
    viewModel: ChatViewModel,
    accessPrompts: AccessPromptsViewModel,
    onDismiss: () -> Unit,
    /** Called once this page has gone, whichever way. */
    onLeft: () -> Unit,
    /** Opens the overview of the group or the person. */
    onOpenInfo: () -> Unit,
    /** Opens the profile of a group member. */
    onOpenMember: (GroupMember) -> Unit = {},
    onShowSecurityVerification: (String) -> Unit = { viewModel.showSecurityVerificationSheet() },
    onOpenWalkieTalkie: (com.bitchat.android.ui.walkie.WalkieTarget) -> Unit = {}
) {
    val colorScheme = MaterialTheme.colorScheme
    val palette = LocalPaperPalette.current
    val privateChats by viewModel.privateChats.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val connectedPeers by viewModel.connectedPeers.collectAsStateWithLifecycle()
    val groups by viewModel.groups.collectAsStateWithLifecycle()
    val group = remember(peerID, groups) { groups.firstOrNull { it.peerID == peerID } }
    val isGroupConversation = GroupIds.isGroup(peerID)
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    var showCrewRadar by rememberSaveable(peerID) { mutableStateOf(false) }
    val pendingCrewRadarPeer by viewModel.pendingCrewRadarPeer.collectAsStateWithLifecycle()
    LaunchedEffect(peerID, pendingCrewRadarPeer) {
        if (viewModel.consumePendingCrewRadar(peerID)) {
            showCrewRadar = true
        }
    }
    // Slides away with the group it was opened for, should that go.
    val radarGroup = key(peerID, showCrewRadar) { lastShown(group.takeIf { isPresented && showCrewRadar }) }
    if (radarGroup != null) {
        CrewRadarSheet(
            group = radarGroup,
            myFingerprint = myFingerprint,
            accessPrompts = accessPrompts,
            onDismiss = { showCrewRadar = false },
            isOpen = isPresented && group != null
        )
    }

    // Someone in the group asking for help shows here too, not only on the radar.
    val crewAlerts = if (isPresented && group != null) {
        rememberCrewAlerts(group, myFingerprint)
    } else {
        emptyList()
    }

    // Start private chat when screen opens and release ownership cleanly when popped.
    LaunchedEffect(peerID) {
        viewModel.startPrivateChat(peerID)
    }
    val currentOnLeft by rememberUpdatedState(onLeft)
    DisposableEffect(peerID) {
        onDispose { currentOnLeft() }
    }

    val person = rememberConversationPerson(peerID, viewModel)
    val isNostrConnected by viewModel.isNostrConnected.collectAsStateWithLifecycle()
    val titleText = when {
        group != null -> group.name
        isGroupConversation -> stringResource(R.string.private_group)
        else -> person.title
    }

    val loadedConversationID by viewModel.loadedConversationID.collectAsStateWithLifecycle()
    val selectedConversationID by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val openTimeline = remember(peerID) { OpenTimeline() }
    val timeline = openTimeline.update(
        live = privateChats[person.conversationID] ?: privateChats[peerID] ?: emptyList(),
        isLoaded = loadedConversationID?.let { viewModel.isSameConversation(it, peerID) } == true,
        isSelected = selectedConversationID != null
    )
    val messages = timeline.orEmpty()

    // A name in the text has the colour its owner has in this chat.
    val knownMentionPeers = remember(group, person.name, person.identity) {
        group?.members?.map { it.nickname to PeerIdentity.fingerprint(it.fingerprint) }
            ?: listOf(person.name to person.identity)
    }
    val mentionPeerIdentities = rememberMentionPeerIdentities(messages, knownMentionPeers, "dm:$peerID")

    val conversationAvatar: @Composable () -> Unit = {
        PaperSwap(group, alignment = Alignment.Center, contentKey = { it != null }) { shown ->
            if (shown != null) {
                GroupAvatar(
                    name = shown.name,
                    color = person.color,
                    members = groupAvatarMembers(shown.members, myFingerprint, palette),
                    size = 40.dp
                )
            } else {
                ConversationPersonAvatar(person)
            }
        }
    }
    // Live voice runs over Noise sessions on the mesh: with one person, or each group member.
    val walkieTarget = when {
        isGroupConversation -> group?.let {
            com.bitchat.android.ui.walkie.WalkieTarget.Group(it.peerID, it.name)
        }
        person.isReachedOverNostr -> null
        else -> com.bitchat.android.ui.walkie.WalkieTarget.Direct(
            peerID = peerID,
            meshPeerID = person.meshPeerID ?: peerID,
            displayName = person.name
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
            fun reply(message: BitchatMessage) {
                com.bitchat.android.ui.replies.QuotedReplies.target(message, replyLabels)
                    ?.let { viewModel.startReply(composerKey, it) }
            }
            Box(modifier = Modifier.fillMaxSize()) {
                // Saved, as the list remembers which value it has acted on.
                var forceScrollToBottom by rememberSaveable { mutableStateOf(false) }
                var isScrolledUp by remember { mutableStateOf(false) }
                var unseenCount by remember { mutableIntStateOf(0) }
                var viewedPhotos by remember { mutableStateOf<Pair<List<ViewerPhoto>, Int>?>(null) }
                val draft = remember {
                    PrivateDraftField(
                        peerID = peerID,
                        load = viewModel::conversationDraft,
                        save = viewModel::setConversationDraft,
                        canonicalize = ContactDirectory::canonicalConversationId
                    )
                }
                LaunchedEffect(peerID) {
                    draft.show(peerID)
                    viewModel.conversationDrafts.collect { draft.refresh() }
                }

                val acceptsMedia = if (isGroupConversation) group != null else person.acceptsMedia
                val attachments by viewModel.attachments.collectAsStateWithLifecycle()
                val attachment = attachments[remember(peerID, person) { attachmentChat(peerID, null) }]
                    .takeIf { acceptsMedia }
                val waitingMediaID by viewModel.waitingMediaConversationID.collectAsStateWithLifecycle()

                fun sendText() {
                    val text = draft.take().trim()
                    if (text.isEmpty()) return
                    viewModel.sendPrivateChatSheetComposerMessage(peerID, text) { accepted ->
                        if (accepted) forceScrollToBottom = !forceScrollToBottom
                    }
                }

                /** Sends the attachment and then the text typed with it, whoever is on screen then. */
                fun sendAttachmentAndText() {
                    val text = draft.take().trim()
                    val reply = if (text.isEmpty()) null else viewModel.takeReply(composerKey)
                    viewModel.sendAttachment(peerID, null) {
                        forceScrollToBottom = !forceScrollToBottom
                        if (text.isNotEmpty()) {
                            viewModel.sendPrivateChatSheetComposerMessage(peerID, text, reply)
                        }
                    }
                }

                // Measured, since the header and the alert bar grow with the text size.
                var headerHeight by remember {
                    mutableStateOf(ChatHeaderHeight + if (crewAlerts.isNotEmpty()) CrewAlertBarHeight else 0.dp)
                }
                val density = LocalDensity.current
                ConversationScaffold(
                    topContentPadding = headerHeight + HeaderFadeClearance,
                    modifier = Modifier.fillMaxSize(),
                    composer = {
                        Column {
                            val myPeerID = viewModel.meshServiceFacade.myPeerID
                            val isOwnMessage = remember(myPeerID) {
                                { message: BitchatMessage -> message.isFromSelf(myPeerID) }
                            }
                            val repliedTo = replyTarget?.let { target ->
                                messages.lastOrNull { it.id == target.messageID }
                            }
                            key(peerID) {
                                val busy = draft.value.text.isNotBlank() || attachment != null
                                if (isGroupConversation) {
                                    // Groups are joined by being added, so opening one is the first moment.
                                    NotificationPrompt(
                                        viewModel = accessPrompts,
                                        moment = AccessPrompt.GROUP_MESSAGES,
                                        text = stringResource(R.string.prompt_notifications_group, group?.name.orEmpty()),
                                        relevant = group != null,
                                        busy = busy
                                    )
                                } else {
                                    val awaitingReply = remember(messages, isOwnMessage) { messages.any(isOwnMessage) }
                                    val wroteToUs = remember(messages, isOwnMessage) {
                                        messages.any { it.isFromSomeoneElse(isOwnMessage) }
                                    }
                                    NotificationPrompt(
                                        viewModel = accessPrompts,
                                        moment = AccessPrompt.PRIVATE_MESSAGES,
                                        text = stringResource(
                                            if (awaitingReply) R.string.prompt_notifications
                                            else R.string.prompt_notifications_messages,
                                            person.name
                                        ),
                                        relevant = awaitingReply || wroteToUs,
                                        busy = busy
                                    )
                                }
                            }
                            ChatInputSection(
                                messageText = draft.value,
                                onMessageTextChange = draft::edit,
                                onSend = {
                                    if (attachment == null) sendText() else sendAttachmentAndText()
                                },
                                onSendVoiceNote = { peer, channel, path ->
                                    viewModel.sendVoiceNote(peer, channel, path) {
                                        forceScrollToBottom = !forceScrollToBottom
                                    }
                                },
                                onStreamEnded = { peer, channel, path ->
                                    viewModel.sendStreamRecording(peer, channel, path) {
                                        forceScrollToBottom = !forceScrollToBottom
                                    }
                                },
                                attachment = attachment,
                                onAttach = viewModel::attach,
                                onRemoveAttachment = { viewModel.removeAttachment(peerID, null) },
                                recipientName = group?.name ?: person.name,
                                // Groups and people out of range get media from a server, which takes
                                // photos and voice notes only.
                                canSendFiles = group == null && person.isConnected,
                                isMediaWaiting = waitingMediaID
                                    ?.let { viewModel.isSameConversation(it, peerID) } == true,
                                recorderFactory = viewModel::createVoiceRecorder,
                                videoActions = viewModel.videoComposerActions,
                                commandContext = CommandContext(
                                    isPrivate = true,
                                    isLocation = person.isNostrPeer
                                ),
                                mentionCandidates = {
                                    viewModel.privateMentionCandidates(
                                        peerID = peerID,
                                        partnerName = splitSuffix(person.name).first,
                                        isLocationContact = person.isLocationContact
                                    )
                                },
                                mentionPeerIdentities = mentionPeerIdentities,
                                selectedPrivatePeer = peerID,
                                currentChannel = null,
                                nickname = nickname,
                                colorScheme = colorScheme,
                                showMediaButtons = acceptsMedia,
                                reach = privateReach(peerID, isGroupConversation, group, person, isNostrConnected),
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
                                    quoted = repliedTo,
                                    isOwn = repliedTo?.let(isOwnMessage) == true
                                ),
                                onCancelReply = { viewModel.cancelReply(composerKey) }
                            )
                        }
                    },
                    messages = { listPadding ->
                        EmptyConversation(
                            isVisible = timeline != null && !timeline.hasVisibleMessages(),
                            title = titleText,
                            text = stringResource(R.string.chat_empty_private),
                            contentPadding = listPadding,
                            leading = conversationAvatar
                        )
                        // Here at once, unless the page opened before the history was read.
                        AnimatedVisibility(
                            visible = timeline != null,
                            enter = fadeIn(tween(BitchatMotion.STANDARD_MS))
                        ) {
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
                                onUnseenCountChanged = { unseenCount = it },
                                mentionPeerIdentities = mentionPeerIdentities,
                                onNicknameClick = { sender ->
                                    draft.edit(appendMention(draft.value, splitSuffix(sender).first))
                                },
                                onReply = ::reply,
                                reactionPicker = reactionPicker,
                                // Plain NIP-17 clients would get BitChat's reaction text as a message.
                                onToggleReaction = if (person.isStandardNostrContact) null else { message, emoji ->
                                    viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
                                },
                                onCancelTransfer = { msg -> viewModel.cancelMediaSend(msg.id) },
                                onRetryFailed = { msg ->
                                    // A check-in has to go out as one, with a fresh position.
                                    if (MessageSender.isCrewCheckIn(msg, peerID)) showCrewRadar = true
                                    else viewModel.retryFailedMessage(msg, peerID)
                                },
                                onImageClick = { _, paths, index ->
                                    viewedPhotos =
                                        viewerPhotosOf(messages, paths, viewModel::isOwnMessage) to index
                                }
                            )
                        }
                    },
                    scrollToBottom = {
                        ScrollToLatestButton(
                            isVisible = isScrolledUp,
                            unseenCount = unseenCount,
                            onClick = { forceScrollToBottom = !forceScrollToBottom }
                        )
                    },
                )

                // Header. Built from the same tokens as the main chat header rather than a
                // TopAppBar, so moving between the timeline and a conversation does not shift the
                // bar's height, insets or type.
                Column(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .headerFade(palette.paper)
                        .onSizeChanged { headerHeight = with(density) { it.height.toDp() } }
                ) {
                    // Still a surface: a tap beside the buttons must not reach a message behind them.
                    Surface(color = Color.Transparent) {
                        val isPage = LocalPresentation.current == Presentation.Page
                        val dismiss = LocalSheetDismiss.current
                        ConversationHeader(
                            navigation = if (isPage) {
                                { BackButton(onClick = onDismiss, modifier = Modifier.padding(end = 2.dp)) }
                            } else {
                                null
                            },
                            leading = conversationAvatar,
                            title = titleText,
                            subtitle = when {
                                group != null -> pluralStringResource(
                                    R.plurals.group_member_count, group.members.size, group.members.size
                                )
                                isGroupConversation -> null
                                // The same words as on their profile.
                                else -> person.reachability
                            },
                            onTitleClick = {
                                focusManager.clearFocus()
                                onOpenInfo()
                            },
                            onTitleClickLabel = stringResource(
                                if (isGroupConversation) R.string.group_info else R.string.profile_title
                            )
                        ) {
                            // The close button of a sheet follows.
                            val gap = Modifier.padding(end = if (isPage) 0.dp else 2.dp)
                            var showChessDialog by remember { mutableStateOf(false) }
                            if (!isGroupConversation) {
                                ConversationHeaderAction(
                                    onClick = {
                                        focusManager.clearFocus()
                                        ChessSessionManager.shared.onSendWireMessage = { payload, targetPeerKey ->
                                            viewModel.sendPrivateMessageToPeer(targetPeerKey, payload)
                                        }
                                        showChessDialog = true
                                    },
                                    contentDescription = stringResource(R.string.chess_play),
                                    modifier = gap
                                ) {
                                    Text(
                                        text = "♟",
                                        color = palette.ink,
                                        fontSize = 19.sp
                                    )
                                }
                            }
                            if (showChessDialog && !isGroupConversation) {
                                ChessDialog(
                                    peerKey = peerID,
                                    opponentName = titleText,
                                    localNickname = nickname,
                                    onDismiss = { showChessDialog = false }
                                )
                            }
                            PaperReveal(visible = group != null, style = PaperRevealStyle.Inline) {
                                ConversationHeaderAction(
                                    onClick = { showCrewRadar = true },
                                    contentDescription = stringResource(R.string.cd_crew_radar),
                                    modifier = gap
                                ) {
                                    // Red with a dot while someone asks for help.
                                    val alerting = crewAlerts.isNotEmpty()
                                    val tint by animatePaperColorAsState(
                                        if (alerting) palette.accentRed else palette.ink,
                                        tween(BitchatMotion.STANDARD_MS),
                                        "crewRadarTint"
                                    )
                                    Box {
                                        Icon(
                                            imageVector = PaperIcons.Radar,
                                            contentDescription = null,
                                            modifier = Modifier.size(HeaderIconSize),
                                            tint = tint
                                        )
                                        PaperReveal(
                                            visible = alerting,
                                            modifier = Modifier
                                                .align(Alignment.TopEnd)
                                                .offset(x = 3.dp, y = (-3).dp),
                                            style = PaperRevealStyle.Overlay
                                        ) {
                                            PaperDot(color = palette.accentRed, size = 7.dp)
                                        }
                                    }
                                }
                            }
                            // A chat is encrypted unless this says otherwise.
                            PaperReveal(
                                visible = !isGroupConversation && person.hasFailedSession,
                                style = PaperRevealStyle.Inline
                            ) {
                                ConversationHeaderAction(
                                    onClick = { onShowSecurityVerification(peerID) },
                                    contentDescription = stringResource(R.string.cd_handshake_failed),
                                    modifier = gap
                                ) {
                                    Icon(
                                        imageVector = PaperIcons.LockOpen,
                                        contentDescription = null,
                                        modifier = Modifier.size(HeaderIconSize),
                                        tint = palette.accentRed
                                    )
                                }
                            }

                            if (!isPage) {
                                CloseButton(onClick = { dismiss?.invoke() ?: onDismiss() })
                            }
                        }
                    }
                    CrewAlertBar(alerts = crewAlerts, onOpen = { showCrewRadar = true })
                }

                ReactionPickerHost(
                    state = reactionPicker,
                    menuActions = { message ->
                        messageMenuActions(
                            message,
                            viewModel,
                            onBlock = null,
                            onReply = ::reply,
                            // The header leads to the one person of a private chat.
                            profileOf = { sent ->
                                group?.memberWhoSent(sent)?.let { member -> { onOpenMember(member) } }
                            }
                        )
                    },
                    onReact = { message, emoji ->
                        viewModel.toggleReaction(message, emoji, conversationPeerID = peerID)
                    },
                    reactionsEnabled = !person.isStandardNostrContact
                )

                viewedPhotos?.let { (photos, index) ->
                    FullScreenPhotoViewer(
                        photos = photos,
                        initialIndex = index.coerceAtLeast(0),
                        onClose = { viewedPhotos = null }
                    )
                }
            }
        }
    }
}
