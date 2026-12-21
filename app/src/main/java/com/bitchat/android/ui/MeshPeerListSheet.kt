package com.bitchat.android.ui

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import com.bitchat.android.ui.reactions.ReactionPickerHost
import com.bitchat.android.ui.reactions.rememberReactionPickerState
import com.bitchat.android.R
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.button.CloseButton
import com.bitchat.android.core.ui.component.sheet.LocalSheetDismiss
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.ui.theme.BitchatMotion
import com.bitchat.android.ui.theme.LocalBitchatPalette
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ContactIdentityResolver
import com.bitchat.android.services.ConversationStoreState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch


/**
 * Sheet components for ChatScreen
 * Extracted from ChatScreen.kt for better organization
 */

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
    var removing by remember { mutableStateOf<ConversationSummary?>(null) }
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    fun openConversation(conversationID: String) {
        viewModel.showPrivateChatSheet(conversationID)
        onDismiss()
    }
    val conversationActions = ConversationActions(
        onOpen = { openConversation(it.conversationID) },
        onTogglePinned = { viewModel.toggleConversationPinned(it.conversationID) },
        onToggleMuted = { viewModel.toggleConversationMuted(it.conversationID) },
        onSetRead = { conversation, isRead ->
            scope.launch { viewModel.setConversationRead(conversation.conversationID, isRead) }
        },
        onRemove = { removing = it }
    )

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

    BitchatScreenContainer(modifier = modifier) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            // Ends clear of the button that floats over the list.
            contentPadding = PaddingValues(top = 64.dp, bottom = 104.dp)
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
                            title = stringResource(R.string.loading_conversations),
                            icon = { CircularProgressIndicator(Modifier.size(28.dp)) }
                        )
                    }

                conversations.isEmpty() && storeState is ConversationStoreState.Error ->
                    item(key = "error") {
                        NetworkNotice(
                            title = stringResource(R.string.conversation_storage_error),
                            icon = {
                                NetworkNoticeIcon(
                                    Icons.Outlined.Warning,
                                    tint = MaterialTheme.colorScheme.error
                                )
                            }
                        )
                    }

                isSearching && shownCount == 0 ->
                    item(key = "no_results") {
                        NetworkNotice(
                            title = stringResource(R.string.network_no_results),
                            icon = { NetworkNoticeIcon(Icons.Outlined.SearchOff) }
                        )
                    }

                entryCount == 0 && people != null ->
                    item(key = "empty") {
                        NetworkNotice(
                            title = stringResource(R.string.no_one_connected),
                            text = stringResource(R.string.no_conversations_yet),
                            icon = { NetworkNoticeIcon(R.drawable.ic_spec_people) }
                        )
                    }
            }

            items(
                items = shownConversations,
                key = { "conversation:${it.conversationID}" },
                contentType = { "conversation" }
            ) { conversation ->
                ConversationItem(
                    conversation = conversation,
                    directPeerIDs = directPeerIDs,
                    wifiAwarePeerIDs = wifiAwarePeerIDs,
                    viewModel = viewModel,
                    myFingerprint = myFingerprint,
                    actions = conversationActions,
                    modifier = Modifier.animateItem()
                )
            }
            items(
                items = shownFavorites,
                key = { "favorite:${it.peerID}" },
                contentType = { "favorite" }
            ) { person ->
                NetworkPersonRow(
                    person = person,
                    onClick = { openConversation(person.peerID) },
                    modifier = Modifier.animateItem(),
                    showsReachability = true
                )
            }

            if (shownChannels.isNotEmpty()) {
                item(key = "channels_label", contentType = "label") {
                    NetworkSectionLabel(stringResource(R.string.channels))
                }
                items(
                    items = shownChannels,
                    key = { "channel:$it" },
                    contentType = { "channel" }
                ) { channel ->
                    ChannelRow(
                        channel = channel,
                        isSelected = channel == currentChannel,
                        unreadCount = unreadChannelMessages[channel] ?: 0,
                        onClick = {
                            if (channel.startsWith("@")) {
                                val name = channel.removePrefix("@")
                                peerNicknames.entries.firstOrNull { it.value == name }
                                    ?.let { openConversation(it.key) }
                            } else {
                                viewModel.switchToChannel(channel)
                                onDismiss()
                            }
                        },
                        onLeave = { viewModel.leaveChannel(channel) },
                        modifier = Modifier.animateItem()
                    )
                }
            }

            if (shownGeohashPeople != null) {
                geohashPeopleItems(
                    people = shownGeohashPeople,
                    viewModel = viewModel,
                    onOpen = { person ->
                        viewModel.startGeohashDM(person.id)
                        onDismiss()
                    }
                )
            }
            if (shownOthers.isNotEmpty()) {
                item(key = "people_label", contentType = "label") {
                    NetworkSectionLabel(
                        stringResource(R.string.people_count_title, shownOthers.size)
                    )
                }
                items(
                    items = shownOthers,
                    key = { "person:${it.peerID}" },
                    contentType = { "person" }
                ) { person ->
                    NetworkPersonRow(
                        person = person,
                        onClick = { openConversation(person.peerID) },
                        modifier = Modifier.animateItem()
                    )
                }
            }
            if (shownBridged.isNotEmpty()) {
                item(key = "bridged_label", contentType = "label") {
                    NetworkSectionLabel(stringResource(R.string.bridge_people_section_title))
                }
                items(items = shownBridged, contentType = { "bridged" }) { participant ->
                    BridgedPersonRow(participant)
                }
            }
        }

        BitchatSheetTopBar(
            title = { BitchatSheetTitle(text = stringResource(id = R.string.your_network)) },
            backgroundAlpha = topBarAlpha,
            actions = {
                if (!isLocationChannel) {
                    IconButton(onClick = onShowVerification, modifier = Modifier.size(44.dp)) {
                        Icon(
                            imageVector = Icons.Outlined.QrCode,
                            contentDescription = stringResource(R.string.verify_title),
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(HeaderIconSize)
                        )
                    }
                }
            },
            onClose = onDismiss,
        )

        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(16.dp),
            horizontalAlignment = Alignment.End,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!isSearching) {
                NewGroupButton(isExpanded = !isScrolled, onClick = { showsNewGroup = true })
            }
            SnackbarHost(hostState = snackbarHostState)
        }
    }

    if (showsNewGroup) {
        NewGroupSheet(
            viewModel = viewModel,
            onDismiss = {
                showsNewGroup = false
                // A created group opens its own chat on top of the timeline.
                if (viewModel.privateChatSheetPeer.value != null) onDismiss()
            }
        )
    }
    removing?.let { conversation ->
        if (conversation.group != null) {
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
                onDismiss = { removing = null }
            )
        } else {
            DeleteConversationDialog(
                conversation = conversation,
                viewModel = viewModel,
                scope = scope,
                snackbarHostState = snackbarHostState,
                onDismiss = { removing = null }
            )
        }
    }
}

/** Asks before deleting [conversation], then offers to undo it for a while. */
@Composable
private fun DeleteConversationDialog(
    conversation: ConversationSummary,
    viewModel: ChatViewModel,
    scope: CoroutineScope,
    snackbarHostState: SnackbarHostState,
    onDismiss: () -> Unit
) {
    val deleteFailed = stringResource(R.string.conversation_delete_failed)
    val deleted = stringResource(R.string.conversation_deleted, conversation.displayName)
    val undo = stringResource(R.string.undo)
    val restoreFailed = stringResource(R.string.conversation_restore_failed)
    ConfirmationDialog(
        title = stringResource(R.string.delete_conversation_title),
        text = stringResource(R.string.delete_conversation_message, conversation.displayName),
        confirm = R.string.delete,
        onConfirm = {
            scope.launch {
                val deletion = viewModel.deletePrivateConversation(conversation.conversationID)
                if (deletion == null) {
                    snackbarHostState.showSnackbar(deleteFailed)
                    return@launch
                }
                val result = snackbarHostState.showSnackbar(
                    message = deleted,
                    actionLabel = undo,
                    withDismissAction = true,
                    duration = SnackbarDuration.Long
                )
                if (result == SnackbarResult.ActionPerformed &&
                    !viewModel.restoreDeletedConversation(deletion)
                ) {
                    snackbarHostState.showSnackbar(restoreFailed)
                }
            }
        },
        onDismiss = onDismiss
    )
}

@Composable
private fun ChannelRow(
    channel: String,
    isSelected: Boolean,
    unreadCount: Int,
    onClick: () -> Unit,
    onLeave: () -> Unit,
    modifier: Modifier = Modifier
) {
    val primary = MaterialTheme.colorScheme.primary
    NetworkRow(
        avatar = {
            GroupAvatar(
                name = "#",
                color = if (isSelected) primary else LocalBitchatPalette.current.textTertiary,
                size = PersonAvatarSize
            )
        },
        modifier = modifier,
        verticalPadding = 6.dp,
        onClick = onClick
    ) {
        Box(modifier = Modifier.weight(1f)) {
            Row {
                NetworkName(
                    name = channel.removePrefix("#"),
                    isEmphasized = isSelected || unreadCount > 0,
                    color = if (isSelected) primary else MaterialTheme.colorScheme.onSurface
                )
            }
        }
        UnreadBadge(count = unreadCount)
        CloseButton(onClick = onLeave)
    }
}

/** Someone on another mesh island. They take part in the public chat only, so no tap. */
@Composable
private fun BridgedPersonRow(person: com.bitchat.android.bridge.BridgedParticipant) {
    val color = LocalBitchatPalette.current.accentPurple
    NetworkRow(
        avatar = {
            PeerAvatar(
                name = person.displayName,
                color = color,
                badge = {
                    Icon(
                        imageVector = Icons.Filled.Hub,
                        contentDescription = null,
                        tint = color,
                        modifier = Modifier.size(13.dp)
                    )
                }
            )
        }
    ) {
        NetworkName(name = person.displayName)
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
            else -> colorScheme.onSurfaceVariant
        },
        animationSpec = tween(BitchatMotion.STANDARD_MS, easing = FastOutSlowInEasing),
        label = "favoriteStarTint"
    )
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true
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
                Column(
                    modifier = Modifier.fillMaxSize()
                ) {
                    Spacer(modifier = Modifier.height(ChatHeaderHeight))

                    HorizontalDivider(thickness = 1.dp, color = colorScheme.outlineVariant)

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
                        title = titleText
                    ) {
                        if (group != null) {
                            ConversationHeaderAction(
                                onClick = { showCrewRadar = true },
                                contentDescription = stringResource(R.string.cd_crew_radar)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Radar,
                                    contentDescription = null,
                                    modifier = Modifier.size(HeaderIconSize),
                                    tint = colorScheme.onSurfaceVariant
                                )
                            }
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
