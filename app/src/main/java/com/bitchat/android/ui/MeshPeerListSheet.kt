package com.bitchat.android.ui

import com.bitchat.android.model.BitchatMessage
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.pluralStringResource
import com.bitchat.android.core.ui.component.paper.PaperDot
import com.bitchat.android.core.ui.component.sheet.PageHeaderHeight
import com.bitchat.android.ui.session.MessageSender
import com.bitchat.android.ui.session.ConversationDeletionNotice
import android.content.Context
import com.bitchat.android.ui.theme.colorForPeer
import com.bitchat.android.util.RtlBidiHelper
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.withStrokeScale
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.R
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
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
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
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
        // A chat can be brought back, so it goes at once. Leaving a group cannot be undone.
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
                    NetworkSearchField(query = query, onQueryChange = { query = it })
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
                    NetworkPersonRow(person = person, onClick = { openConversation(person.peerID, person.displayName) })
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
                            onLeave = { viewModel.leaveChannel(channel) }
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
                        NetworkPersonRow(person = person, onClick = { openConversation(person.peerID, person.displayName) })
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

    // Someone in the group asking for help shows here too, not only on the radar.
    val crewAlerts = if (isPresented && group != null) {
        rememberCrewAlerts(group, remember(group) { viewModel.getMyFingerprint().lowercase() })
    } else {
        emptyList()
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
            group?.name ?: privateGroupLabel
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
    val loadedConversationID by viewModel.loadedConversationID.collectAsStateWithLifecycle()
    val selectedConversationID by viewModel.selectedPrivateChatPeer.collectAsStateWithLifecycle()
    val openTimeline = remember(peerID) { OpenTimeline() }
    val timeline = openTimeline.update(
        live = privateChats[conversationID] ?: privateChats[peerID] ?: emptyList(),
        isLoaded = loadedConversationID?.let { viewModel.isSameConversation(it, peerID) } == true,
        isSelected = selectedConversationID != null
    )
    val messages = timeline.orEmpty()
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

    val isVerified = remember(peerID, verifiedFingerprints) {
        viewModel.isPeerVerified(peerID, verifiedFingerprints)
    }

    val palette = LocalPaperPalette.current
    val isReachedOverNostr = isNostrPeer || isNostrReachableFavorite
    val hasFailedSession = !isReachedOverNostr && isFailedSession(sessionState)
    val personColor = colorForPeer(
        (accountNostrPubkey ?: GeohashAliasRegistry.get(peerID)?.takeIf { isNostrPeer })
            ?.let(viewModel::peerIdentityForNostrPubkey)
            ?: viewModel.peerIdentityForMeshPeer(peerID),
        palette
    )
    val personAvatar: @Composable () -> Unit = {
        PeerAvatar(
            name = if (isNostrPeer) titleText.substringAfterLast('@') else displayName,
            color = personColor,
            isFavorite = isFavorite,
            theyFavoritedUs = theyFavoritedUs,
            isVerified = isVerified,
            isOffline = !isConnected && !isReachedOverNostr,
            badge = if (!isConnected && !isReachedOverNostr) null else {
                { ReachabilityBadge(isConnected = !isReachedOverNostr, isWifiAware = isWifiAware, isDirect = isDirect) }
            }
        )
    }
    val myFingerprint = remember { viewModel.getMyFingerprint().lowercase() }
    val conversationAvatar: @Composable () -> Unit = {
        if (group != null) {
            GroupAvatar(
                name = group.name,
                color = personColor,
                members = groupAvatarMembers(group.members, myFingerprint, palette),
                size = 40.dp
            )
        } else {
            personAvatar()
        }
    }
    var showPersonProfile by remember(peerID) { mutableStateOf(false) }
    if (isPresented && showPersonProfile && !isGroupConversation) {
        PersonProfileSheet(
            peerID = peerID,
            name = if (isNostrPeer) titleText else displayName,
            viewModel = viewModel,
            canFavorite = !isStandardNostrContact && viewModel.canFavorite(peerID),
            canBlock = viewModel.canBlock(peerID),
            isFavorite = isFavorite,
            isVerified = isVerified,
            // As in the header, a mesh session does not matter while Nostr carries the chat.
            sessionState = sessionState.takeUnless { isReachedOverNostr },
            avatar = personAvatar,
            onVerify = if (isNostrPeer) null else ({ onShowSecurityVerification(peerID) }),
            onDismiss = { showPersonProfile = false }
        )
    }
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

                // Measured, since the header and the alert bar grow with the text size.
                var headerHeight by remember {
                    mutableStateOf(ChatHeaderHeight + if (crewAlerts.isNotEmpty()) CrewAlertBarHeight else 0.dp)
                }
                val density = LocalDensity.current
                ConversationScaffold(
                    topContentPadding = headerHeight + ConversationHeaderFadeHeight,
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
                            onSendPickedImages = { peer, channel, uris ->
                                viewModel.sendPickedImages(peer, channel, uris)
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
                        if (timeline != null && !timeline.hasVisibleMessages()) {
                            EmptyConversation(
                                title = group?.name ?: titleText,
                                text = stringResource(R.string.chat_empty_private),
                                contentPadding = listPadding,
                                leading = conversationAvatar
                            )
                        }
                        if (timeline != null) {
                            MessagesList(
                                timeline = timeline,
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
                                onRetryFailed = { msg ->
                                    // A check-in has to go out as one, with a fresh position.
                                    if (MessageSender.isCrewCheckIn(msg, peerID)) showCrewRadar = true
                                    else viewModel.retryFailedMessage(msg, peerID)
                                },
                                onImageClick = { _, paths, index ->
                                    viewedImage = paths to index
                                }
                            )
                        }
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
                    Column(Modifier.onSizeChanged { headerHeight = with(density) { it.height.toDp() } }) {
                        Surface(color = palette.paper) {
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
                                subtitle = group?.let {
                                    pluralStringResource(R.plurals.group_member_count, it.members.size, it.members.size)
                                },
                                onTitleClick = {
                                    focusManager.clearFocus()
                                    if (group != null) showGroupInfo = true else showPersonProfile = true
                                },
                                onTitleClickLabel = stringResource(
                                    if (group != null) R.string.group_info else R.string.profile_title
                                )
                            ) {
                                if (group != null) {
                                    ConversationHeaderAction(
                                        onClick = { showCrewRadar = true },
                                        contentDescription = stringResource(R.string.cd_crew_radar)
                                    ) {
                                        // Red with a dot while someone asks for help.
                                        val alerting = crewAlerts.isNotEmpty()
                                        Box {
                                            Icon(
                                                imageVector = PaperIcons.Radar,
                                                contentDescription = null,
                                                modifier = Modifier.size(HeaderIconSize),
                                                tint = if (alerting) palette.accentRed else palette.ink
                                            )
                                            if (alerting) {
                                                PaperDot(
                                                    color = palette.accentRed,
                                                    size = 7.dp,
                                                    modifier = Modifier
                                                        .align(Alignment.TopEnd)
                                                        .offset(x = 3.dp, y = (-3).dp)
                                                )
                                            }
                                        }
                                    }
                                }
                                // A chat is encrypted unless this says otherwise.
                                if (!isGroupConversation && hasFailedSession) {
                                    ConversationHeaderAction(
                                        onClick = { onShowSecurityVerification(peerID) },
                                        contentDescription = stringResource(R.string.cd_handshake_failed)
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
