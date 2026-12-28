package com.bitchat.android.ui.games

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperAlertDialog
import com.bitchat.android.core.ui.component.paper.PaperBadge
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCallout
import com.bitchat.android.core.ui.component.paper.PaperChip
import com.bitchat.android.core.ui.component.paper.PaperDialogAction
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperDropdownMenu
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperGroup
import com.bitchat.android.core.ui.component.paper.PaperIconButton
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperIsland
import com.bitchat.android.core.ui.component.paper.PaperIslandAction
import com.bitchat.android.core.ui.component.paper.PaperMenuAction
import com.bitchat.android.core.ui.component.paper.PaperReveal
import com.bitchat.android.core.ui.component.paper.PaperRevealRows
import com.bitchat.android.core.ui.component.paper.PaperRow
import com.bitchat.android.core.ui.component.paper.PaperRowIcon
import com.bitchat.android.core.ui.component.paper.PaperRowIconInset
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperShapes
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwap
import com.bitchat.android.core.ui.component.paper.PaperToggleRow
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.rememberTopBarAlpha
import com.bitchat.android.games.ActiveMatch
import com.bitchat.android.games.BeaconState
import com.bitchat.android.games.DiscoveredGame
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.IncomingScriptBeam
import com.bitchat.android.games.InstalledGame
import com.bitchat.android.games.MatchStatus
import com.bitchat.android.games.NearbyGamePeer
import com.bitchat.android.games.PendingChallenge
import com.bitchat.android.games.ScriptTrustAssessment
import com.bitchat.android.games.ScriptTrustTier
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.PeerAvatar
import com.bitchat.android.ui.PeerAvatarSize
import com.bitchat.android.ui.PeerIdentity
import com.bitchat.android.ui.RowChevron
import com.bitchat.android.ui.theme.LocalPaperPalette
import com.bitchat.android.ui.theme.colorForPeer
import kotlinx.coroutines.delay

/**
 * Soft Paper Games Hub (`GamesRoute`): Installed games, Nearby Bluetooth MPM players & beacon,
 * and Nostr script discovery with mandatory pre-install risk review.
 */
@Composable
fun GamesHubScreen(
    viewModel: GamesViewModel,
    challengePeerID: String? = null,
    challengePeerName: String? = null,
    onOpenMatch: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val installed by viewModel.installedGames.collectAsStateWithLifecycle()
    val activeMatches by viewModel.activeMatches.collectAsStateWithLifecycle()
    val challenges by viewModel.pendingChallenges.collectAsStateWithLifecycle()
    val nearbyPeers by viewModel.nearbyPeers.collectAsStateWithLifecycle()
    val beacon by viewModel.beaconState.collectAsStateWithLifecycle()
    val beams by viewModel.incomingBeams.collectAsStateWithLifecycle()
    val discovered by viewModel.discoveredGames.collectAsStateWithLifecycle()
    val isDiscoverLoading by viewModel.isDiscoverLoading.collectAsStateWithLifecycle()
    val discoverError by viewModel.discoverError.collectAsStateWithLifecycle()
    val selectedTab by viewModel.selectedTab.collectAsStateWithLifecycle()
    val filter by viewModel.filter.collectAsStateWithLifecycle()
    val statusToast by viewModel.statusToast.collectAsStateWithLifecycle()

    val palette = LocalPaperPalette.current
    val listState = rememberLazyListState()
    val snackbarHostState = remember { SnackbarHostState() }
    val navigationBarBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    var reviewInstall by remember { mutableStateOf<Pair<GamePackage, ScriptTrustAssessment>?>(null) }
    var pickOpponentForSlug by remember { mutableStateOf<String?>(null) }
    var showImportDialog by remember { mutableStateOf(false) }
    var importInput by remember { mutableStateOf("") }

    DisposableEffect(Unit) {
        viewModel.onHubVisibilityChanged(true)
        onDispose { viewModel.onHubVisibilityChanged(false) }
    }

    LaunchedEffect(challengePeerID) {
        if (challengePeerID != null) {
            viewModel.selectTab(GamesHubTab.INSTALLED)
            viewModel.selectFilter(GameLibraryFilter.MPM_ONLY)
        }
    }

    LaunchedEffect(statusToast) {
        statusToast?.let {
            snackbarHostState.showSnackbar(it)
            viewModel.clearToast()
        }
    }

    val filteredInstalled = remember(installed, filter) {
        when (filter) {
            GameLibraryFilter.ALL -> installed
            GameLibraryFilter.MPM_ONLY -> installed.filter { it.pkg.manifest.isMpm }
            GameLibraryFilter.SOLO_ONLY -> installed.filter { !it.pkg.manifest.isMpm }
        }
    }
    val connectedMpmCount = remember(nearbyPeers) {
        nearbyPeers.count { it.isConnected }
    }

    BitchatScreenContainer(extendsBehindNavigationBar = true) {
        Box(modifier = Modifier.fillMaxSize()) {
            Column(modifier = Modifier.fillMaxSize()) {
                BitchatSheetTopBar(
                    onClose = onDismiss,
                    backgroundAlpha = rememberTopBarAlpha(listState),
                    modifier = Modifier.zIndex(1f),
                    title = {
                        BitchatSheetTitle(
                            if (challengePeerName != null) "Challenge $challengePeerName"
                            else "Games"
                        )
                    },
                    actions = {
                        PaperSwap(selectedTab, alignment = Alignment.CenterEnd) { tab ->
                            when (tab) {
                                GamesHubTab.NEARBY -> {
                                    PaperIconButton(
                                        icon = PaperIcons.RefreshCw,
                                        contentDescription = "Refresh nearby players",
                                        onClick = viewModel::queryNearbyPeers
                                    )
                                }
                                GamesHubTab.DISCOVER -> {
                                    PaperIsland {
                                        PaperIslandAction(
                                            icon = PaperIcons.Link,
                                            contentDescription = "Import script",
                                            onClick = { showImportDialog = true }
                                        )
                                        PaperIslandAction(
                                            icon = PaperIcons.RefreshCw,
                                            contentDescription = "Refresh relays",
                                            onClick = viewModel::refreshNostrDiscovery
                                        )
                                    }
                                }
                                GamesHubTab.INSTALLED -> Unit
                            }
                        }
                    }
                )

                PaperSegmented(
                    options = GamesHubTab.entries,
                    selected = selectedTab,
                    onSelect = viewModel::selectTab,
                    label = { tab ->
                        if (tab == GamesHubTab.NEARBY && challenges.isNotEmpty()) {
                            "${tab.label} · ${challenges.size}"
                        } else {
                            tab.label
                        }
                    },
                    modifier = Modifier.padding(
                        start = PaperSpacing.Screen,
                        end = PaperSpacing.Screen,
                        top = 4.dp,
                        bottom = 8.dp
                    )
                )

                LazyColumn(
                    state = listState,
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(
                        start = PaperSpacing.Screen,
                        end = PaperSpacing.Screen,
                        top = 8.dp,
                        bottom = 28.dp + navigationBarBottom
                    ),
                    verticalArrangement = Arrangement.spacedBy(PaperSpacing.Group)
                ) {
                    if (challenges.isNotEmpty() && selectedTab != GamesHubTab.DISCOVER) {
                        item(key = "challenges_group") {
                            ChallengesGroup(
                                challenges = challenges,
                                onAccept = { ch ->
                                    viewModel.acceptChallenge(ch.matchIdHex)?.let { onOpenMatch(it.matchIdHex) }
                                },
                                onDecline = { ch -> viewModel.declineChallenge(ch.matchIdHex) },
                                modifier = Modifier.animateItem()
                            )
                        }
                    }

                    if (beams.isNotEmpty() && selectedTab != GamesHubTab.NEARBY) {
                        item(key = "beams_group") {
                            IncomingBeamsGroup(
                                beams = beams,
                                onDownload = viewModel::acceptScriptBeam,
                                onReviewInstall = { pkg -> reviewInstall = pkg to viewModel.evaluateTrust(pkg) },
                                onDismiss = viewModel::dismissScriptBeam,
                                modifier = Modifier.animateItem()
                            )
                        }
                    }

                    when (selectedTab) {
                        GamesHubTab.INSTALLED -> {
                            if (activeMatches.isNotEmpty()) {
                                item(key = "active_group") {
                                    ActiveMatchesGroup(
                                        matches = activeMatches,
                                        onResume = onOpenMatch,
                                        onLeave = viewModel::leaveOrDeleteMatch,
                                        modifier = Modifier.animateItem()
                                    )
                                }
                            }

                            if (challengePeerID == null && installed.size > 1) {
                                item(key = "filter_chips") {
                                    Row(
                                        modifier = Modifier.animateItem().fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        GameLibraryFilter.entries.forEach { option ->
                                            PaperChip(
                                                text = option.label,
                                                selected = filter == option,
                                                onClick = { viewModel.selectFilter(option) }
                                            )
                                        }
                                    }
                                }
                            }

                            item(key = "installed_group") {
                                if (filteredInstalled.isEmpty()) {
                                    PaperEmptyState(
                                        icon = PaperIcons.Gamepad,
                                        title = "No matching games",
                                        body = "Try another filter or check Discover.",
                                        modifier = Modifier.animateItem()
                                    )
                                } else {
                                    PaperGroup(
                                        title = if (challengePeerID != null) "Choose an MPM game" else "Installed",
                                        modifier = Modifier.animateItem()
                                    ) {
                                        PaperRevealRows(
                                            items = filteredInstalled,
                                            itemKey = { it.pkg.manifest.pinKey },
                                            dividerInset = PaperRowIconInset
                                        ) { item ->
                                            InstalledGameRow(
                                                item = item,
                                                targetChallengePeer = if (challengePeerID != null) {
                                                    challengePeerID to (challengePeerName ?: challengePeerID.take(8))
                                                } else null,
                                                connectedMpmCount = connectedMpmCount,
                                                onPlayLocal = { mode ->
                                                    viewModel.startLocalMatch(item.pkg.manifest.slug, mode)
                                                        ?.let { onOpenMatch(it.matchIdHex) }
                                                },
                                                onChallengePeerDirect = { peerId, peerName ->
                                                    viewModel.challengePeer(peerId, peerName, item.pkg.manifest.slug)
                                                        ?.let { onOpenMatch(it.matchIdHex) }
                                                },
                                                onPickNearbyOpponent = {
                                                    pickOpponentForSlug = item.pkg.manifest.slug
                                                },
                                                onUninstall = if (!item.pkg.isBuiltIn) {
                                                    { viewModel.uninstallGame(item.pkg.manifest.slug) }
                                                } else null
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        GamesHubTab.NEARBY -> {
                            item(key = "beacon_group") {
                                OpenToPlayBeaconGroup(
                                    beacon = beacon,
                                    mpmGames = installed.filter { it.pkg.manifest.isMpm },
                                    onStart = viewModel::startOpenToPlayBeacon,
                                    onStop = viewModel::stopOpenToPlayBeacon,
                                    modifier = Modifier.animateItem()
                                )
                            }

                            item(key = "nearby_peers_section") {
                                if (nearbyPeers.isEmpty()) {
                                    PaperEmptyState(
                                        icon = PaperIcons.Gamepad,
                                        title = "No players nearby",
                                        body = "Turn on Open to play so people around you can challenge you.",
                                        modifier = Modifier.animateItem()
                                    )
                                } else {
                                    val installedMpm = remember(installed) {
                                        installed
                                            .filter { it.pkg.manifest.isMpm }
                                            .associate { it.pkg.manifest.slug to it.pkg.manifest.name }
                                    }
                                    PaperGroup(title = "Nearby", modifier = Modifier.animateItem()) {
                                        PaperRevealRows(
                                            items = nearbyPeers,
                                            itemKey = { it.peerID },
                                            dividerInset = PaperSpacing.Card + PeerAvatarSize + 14.dp
                                        ) { peer ->
                                            NearbyGamePeerRow(
                                                peer = peer,
                                                installedMpmSlugs = installedMpm,
                                                onChallengeGame = { slug ->
                                                    viewModel.challengePeer(peer.peerID, peer.nickname, slug)
                                                        ?.let { onOpenMatch(it.matchIdHex) }
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }

                        GamesHubTab.DISCOVER -> {
                            discoverError?.let { err ->
                                item(key = "discover_err") {
                                    PaperCallout(
                                        body = err,
                                        icon = PaperIcons.CircleAlert,
                                        iconTint = palette.accentOrange,
                                        modifier = Modifier.animateItem()
                                    )
                                }
                            }

                            item(key = "discover_list") {
                                if (discovered.isEmpty()) {
                                    PaperEmptyState(
                                        icon = PaperIcons.CloudDownload,
                                        title = if (isDiscoverLoading) "Searching relays" else "No scripts yet",
                                        body = if (isDiscoverLoading) null else "Import an naddr or signed Nostr event JSON.",
                                        loading = isDiscoverLoading,
                                        modifier = Modifier.animateItem(),
                                        action = if (!isDiscoverLoading) {
                                            {
                                                PaperButton(
                                                    text = "Import script",
                                                    style = PaperButtonStyle.Tonal,
                                                    compact = true,
                                                    onClick = { showImportDialog = true }
                                                )
                                            }
                                        } else null
                                    )
                                } else {
                                    PaperGroup(
                                        title = "Community",
                                        footer = "Scripts run in a sandbox with no access to your keys, messages, or network.",
                                        modifier = Modifier.animateItem()
                                    ) {
                                        PaperRevealRows(
                                            items = discovered,
                                            itemKey = { it.pkg.manifest.pinKey },
                                            dividerInset = PaperRowIconInset
                                        ) { item ->
                                            DiscoveredGameRow(
                                                item = item,
                                                isInstalledExact = installed.any {
                                                    it.pkg.manifest.sha256Hex == item.pkg.manifest.sha256Hex
                                                },
                                                onReview = { reviewInstall = item.pkg to item.trust }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = navigationBarBottom)
            )
        }
    }

    reviewInstall?.let { (pkg, trust) ->
        GameSecurityInstallDialog(
            pkg = pkg,
            trust = trust,
            onConfirmInstall = { acknowledged ->
                if (viewModel.installGame(pkg, acknowledged)) {
                    reviewInstall = null
                }
            },
            onDismiss = { reviewInstall = null }
        )
    }

    if (showImportDialog) {
        PaperAlertDialog(
            onDismissRequest = { showImportDialog = false },
            title = "Import script",
            confirm = PaperDialogAction(
                text = "Review",
                style = PaperButtonStyle.Primary,
                enabled = importInput.isNotBlank(),
                onClick = {
                    val imported = viewModel.importNaddrOrJson(importInput)
                    showImportDialog = false
                    importInput = ""
                    if (imported != null) {
                        reviewInstall = imported.pkg to imported.trust
                    }
                }
            ),
            dismiss = PaperDialogAction(
                text = "Cancel",
                style = PaperButtonStyle.Text,
                onClick = { showImportDialog = false }
            ),
            content = {
                OutlinedTextField(
                    value = importInput,
                    onValueChange = { importInput = it },
                    placeholder = { Text("Paste naddr1… or kind 31995 JSON") },
                    shape = PaperShapes.CardSmall,
                    colors = paperTextFieldColors(),
                    modifier = Modifier.fillMaxWidth(),
                    maxLines = 4
                )
            }
        )
    }

    pickOpponentForSlug?.let { slug ->
        val mpmPeers = nearbyPeers.filter { it.isConnected }
        if (mpmPeers.isEmpty()) {
            PaperAlertDialog(
                onDismissRequest = { pickOpponentForSlug = null },
                title = "No players nearby",
                text = "Turn on Open to play in Nearby so people around you can see you.",
                confirm = PaperDialogAction(
                    text = "Open Nearby",
                    style = PaperButtonStyle.Primary,
                    onClick = {
                        pickOpponentForSlug = null
                        viewModel.selectTab(GamesHubTab.NEARBY)
                    }
                ),
                dismiss = PaperDialogAction(
                    text = "Cancel",
                    style = PaperButtonStyle.Text,
                    onClick = { pickOpponentForSlug = null }
                )
            )
        } else {
            PaperAlertDialog(
                onDismissRequest = { pickOpponentForSlug = null },
                title = "Challenge nearby",
                confirm = PaperDialogAction(
                    text = "Cancel",
                    style = PaperButtonStyle.Text,
                    onClick = { pickOpponentForSlug = null }
                ),
                content = {
                    Column(modifier = Modifier.fillMaxWidth()) {
                        mpmPeers.forEachIndexed { index, peer ->
                            if (index > 0) {
                                PaperDivider(startInset = PaperSpacing.Card + PeerAvatarSize + 14.dp)
                            }
                            val isOpen = peer.openToPlayGames.any { it.slug == slug }
                            PaperRow(
                                title = peer.nickname,
                                subtitle = if (isOpen) "Open to play" else "Nearby",
                                subtitleDot = if (isOpen) palette.accentGreen else null,
                                leading = {
                                    PeerAvatar(
                                        name = peer.nickname,
                                        color = colorForPeer(PeerIdentity.mesh(peer.peerID), palette),
                                        isFavorite = peer.isTrustedContact
                                    )
                                },
                                trailing = { RowChevron() },
                                onClick = {
                                    pickOpponentForSlug = null
                                    viewModel.challengePeer(peer.peerID, peer.nickname, slug)
                                        ?.let { onOpenMatch(it.matchIdHex) }
                                }
                            )
                        }
                    }
                }
            )
        }
    }
}

@Composable
private fun InstalledGameRow(
    item: InstalledGame,
    targetChallengePeer: Pair<String, String>?,
    connectedMpmCount: Int,
    onPlayLocal: (GameMode) -> Unit,
    onChallengePeerDirect: (String, String) -> Unit,
    onPickNearbyOpponent: () -> Unit,
    onUninstall: (() -> Unit)?
) {
    val palette = LocalPaperPalette.current
    val m = item.pkg.manifest
    var menuOpen by remember { mutableStateOf(false) }

    val subtitle = if (item.advertisedInBeacon) {
        "Open to play"
    } else {
        m.modes.joinToString(" · ") { it.conciseLabel() }
    }

    val menuActions = remember(item, connectedMpmCount, onUninstall) {
        buildList {
            if (m.isMpm) {
                add(
                    PaperMenuAction(
                        title = "Challenge nearby",
                        description = if (connectedMpmCount > 0) "$connectedMpmCount connected" else "Over Bluetooth",
                        icon = PaperIcons.Mesh,
                        onClick = onPickNearbyOpponent
                    )
                )
            }
            if (GameMode.PASS_AND_PLAY in m.modes) {
                add(
                    PaperMenuAction(
                        title = "Pass & play",
                        description = "Take turns on this phone",
                        icon = PaperIcons.Users,
                        onClick = { onPlayLocal(GameMode.PASS_AND_PLAY) }
                    )
                )
            }
            if (GameMode.SOLO in m.modes) {
                add(
                    PaperMenuAction(
                        title = "Play solo",
                        icon = PaperIcons.User,
                        onClick = { onPlayLocal(GameMode.SOLO) }
                    )
                )
            }
            if (onUninstall != null) {
                add(
                    PaperMenuAction(
                        title = "Remove",
                        icon = PaperIcons.Trash,
                        isDestructive = true,
                        onClick = onUninstall
                    )
                )
            }
        }
    }

    Box {
        PaperRow(
            title = m.name,
            subtitle = subtitle,
            subtitleDot = if (item.advertisedInBeacon) palette.accentGreen else null,
            leading = {
                PaperRowIcon(
                    icon = PaperIcons.Gamepad,
                    tint = if (item.advertisedInBeacon) palette.accentGreen else palette.ink
                )
            },
            trailing = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    MpmModeBadge(isMpm = m.isMpm)
                    RowChevron()
                }
            },
            onClick = {
                when {
                    targetChallengePeer != null && m.isMpm ->
                        onChallengePeerDirect(targetChallengePeer.first, targetChallengePeer.second)
                    menuActions.size == 1 -> menuActions.first().onClick()
                    else -> menuOpen = true
                }
            }
        )

        PaperDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            actions = menuActions
        )
    }
}

@Composable
private fun ActiveMatchesGroup(
    matches: List<ActiveMatch>,
    onResume: (String) -> Unit,
    onLeave: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    PaperGroup(title = "Active", modifier = modifier) {
        PaperRevealRows(
            items = matches,
            itemKey = { it.matchIdHex },
            dividerInset = PaperRowIconInset
        ) { match ->
            var menuOpen by remember { mutableStateOf(false) }
            val dot = when (match.status) {
                MatchStatus.LIVE -> palette.accentGreen
                MatchStatus.PAUSED_RECONNECTING, MatchStatus.SYNCING, MatchStatus.WAITING_ACCEPT -> palette.accentOrange
                else -> null
            }
            val moves = match.events.size
            val statusPart = when (match.status) {
                MatchStatus.PAUSED_RECONNECTING -> "Reconnecting"
                MatchStatus.SYNCING -> "Syncing"
                MatchStatus.WAITING_ACCEPT -> "Waiting"
                MatchStatus.FINISHED -> "Finished"
                else -> match.mode.conciseLabel()
            }
            val subtitle = if (moves > 0) "$statusPart · $moves moves" else statusPart

            PaperRow(
                title = match.gameName,
                subtitle = subtitle,
                subtitleDot = dot,
                leading = {
                    PaperRowIcon(
                        icon = PaperIcons.Gamepad,
                        tint = if (match.status == MatchStatus.LIVE) palette.accentGreen else palette.ink
                    )
                },
                trailing = {
                    Box {
                        PaperIconButton(
                            icon = PaperIcons.Ellipsis,
                            contentDescription = "Match options",
                            flat = true,
                            onClick = { menuOpen = true }
                        )
                        PaperDropdownMenu(
                            expanded = menuOpen,
                            onDismissRequest = { menuOpen = false },
                            actions = listOf(
                                PaperMenuAction(
                                    title = "Resume",
                                    icon = PaperIcons.Gamepad,
                                    onClick = { onResume(match.matchIdHex) }
                                ),
                                PaperMenuAction(
                                    title = "Leave match",
                                    icon = PaperIcons.LogOut,
                                    isDestructive = true,
                                    onClick = { onLeave(match.matchIdHex) }
                                )
                            )
                        )
                    }
                },
                onClick = { onResume(match.matchIdHex) }
            )
        }
    }
}

@Composable
private fun ChallengesGroup(
    challenges: List<PendingChallenge>,
    onAccept: (PendingChallenge) -> Unit,
    onDecline: (PendingChallenge) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    PaperGroup(title = "Challenges", modifier = modifier) {
        PaperRevealRows(
            items = challenges,
            itemKey = { it.matchIdHex },
            dividerInset = PaperSpacing.Card + PeerAvatarSize + 14.dp
        ) { ch ->
            val issue = when {
                ch.versionMismatch -> "Different version"
                ch.missingScript -> "Script not installed"
                else -> null
            }
            val subtitle = if (issue != null) "${ch.fromNickname} · $issue" else "From ${ch.fromNickname}"
            val dot = when {
                issue != null -> palette.accentOrange
                ch.isFromTrustedContact -> palette.accentGreen
                else -> palette.accentOrange
            }
            PaperRow(
                title = ch.gameName,
                subtitle = subtitle,
                subtitleDot = dot,
                leading = {
                    PeerAvatar(
                        name = ch.fromNickname,
                        color = colorForPeer(PeerIdentity.mesh(ch.fromPeerID), palette),
                        isFavorite = ch.isFromTrustedContact
                    )
                },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (issue == null) {
                            PaperButton(
                                text = "Accept",
                                style = PaperButtonStyle.Primary,
                                compact = true,
                                onClick = { onAccept(ch) }
                            )
                        }
                        PaperIconButton(
                            icon = PaperIcons.Close,
                            contentDescription = "Decline challenge",
                            flat = true,
                            onClick = { onDecline(ch) }
                        )
                    }
                }
            )
        }
    }
}

@Composable
private fun IncomingBeamsGroup(
    beams: List<IncomingScriptBeam>,
    onDownload: (String) -> Unit,
    onReviewInstall: (GamePackage) -> Unit,
    onDismiss: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    PaperGroup(title = "Shared nearby", modifier = modifier) {
        PaperRevealRows(
            items = beams,
            itemKey = { it.beamIdHex },
            dividerInset = PaperRowIconInset
        ) { beam ->
            val pkg = beam.completedPackage
            val subtitle = when {
                pkg != null -> "From ${beam.fromNickname} · Ready"
                beam.accepted -> "Receiving ${beam.receivedChunks}/${beam.totalChunks}"
                else -> "From ${beam.fromNickname} · ${beam.totalBytes / 1024 + 1} KB"
            }
            PaperRow(
                title = beam.gameSlug,
                subtitle = subtitle,
                subtitleDot = if (pkg != null || beam.accepted) palette.accentGreen else null,
                leading = { PaperRowIcon(icon = PaperIcons.Download) },
                trailing = {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (pkg != null) {
                            PaperButton(
                                text = "Review",
                                style = PaperButtonStyle.Primary,
                                compact = true,
                                onClick = { onReviewInstall(pkg) }
                            )
                        } else if (!beam.accepted) {
                            PaperButton(
                                text = "Get",
                                style = PaperButtonStyle.Tonal,
                                compact = true,
                                onClick = { onDownload(beam.beamIdHex) }
                            )
                        }
                        PaperIconButton(
                            icon = PaperIcons.Close,
                            contentDescription = "Dismiss",
                            flat = true,
                            onClick = { onDismiss(beam.beamIdHex) }
                        )
                    }
                }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenToPlayBeaconGroup(
    beacon: BeaconState,
    mpmGames: List<InstalledGame>,
    onStart: (Set<String>, Int, Boolean) -> Unit,
    onStop: () -> Unit,
    modifier: Modifier = Modifier
) {
    val palette = LocalPaperPalette.current
    var selectedSlugs by remember(beacon.advertisedSlugs, mpmGames) {
        mutableStateOf(
            beacon.advertisedSlugs.ifEmpty {
                mpmGames.map { it.pkg.manifest.slug }.toSet()
            }
        )
    }
    var durationMin by remember(beacon.durationMinutes) { mutableIntStateOf(beacon.durationMinutes) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(beacon.isActive) {
        while (beacon.isActive) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val remainingSec = ((beacon.expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L)
    val subtitle = if (beacon.isActive) {
        val mins = remainingSec / 60
        val secs = remainingSec % 60
        if (mins > 0) "${mins}m left" else "${secs}s left"
    } else {
        "Off"
    }

    PaperGroup(
        footer = "Installed games stay private until you turn this on.",
        modifier = modifier
    ) {
        PaperToggleRow(
            title = "Open to play",
            subtitle = subtitle,
            icon = PaperIcons.RadioTower,
            checked = beacon.isActive,
            enabled = mpmGames.isNotEmpty(),
            onCheckedChange = { checked ->
                if (checked) {
                    val slugs = selectedSlugs.ifEmpty { mpmGames.map { it.pkg.manifest.slug }.toSet() }
                    selectedSlugs = slugs
                    onStart(slugs, durationMin, beacon.onlyWhileInGames)
                } else {
                    onStop()
                }
            }
        )

        PaperReveal(beacon.isActive) {
            Column {
                PaperDivider(startInset = PaperRowIconInset)
                Column(
                    modifier = Modifier.padding(PaperSpacing.Card),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (mpmGames.size > 1) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            mpmGames.forEach { g ->
                                val slug = g.pkg.manifest.slug
                                val picked = slug in selectedSlugs
                                PaperChip(
                                    text = g.pkg.manifest.name,
                                    selected = picked,
                                    onClick = {
                                        val next = if (picked) selectedSlugs - slug else selectedSlugs + slug
                                        selectedSlugs = next
                                        if (next.isEmpty()) onStop() else onStart(next, durationMin, beacon.onlyWhileInGames)
                                    }
                                )
                            }
                        }
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        MonoLabel(text = "Expires after", color = palette.inkFaint)
                        PaperSegmented(
                            options = listOf(30, 60, 120),
                            selected = durationMin,
                            onSelect = { mins ->
                                durationMin = mins
                                onStart(selectedSlugs, mins, beacon.onlyWhileInGames)
                            },
                            label = { mins -> if (mins < 60) "${mins}m" else "${mins / 60}h" }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NearbyGamePeerRow(
    peer: NearbyGamePeer,
    installedMpmSlugs: Map<String, String>,
    onChallengeGame: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    var menuOpen by remember { mutableStateOf(false) }

    val playableChoices = remember(peer.openToPlayGames, installedMpmSlugs) {
        val advertisedPlayable = peer.openToPlayGames.mapNotNull { ad ->
            installedMpmSlugs[ad.slug]?.let { name -> ad.slug to name }
        }
        if (advertisedPlayable.isNotEmpty()) advertisedPlayable
        else installedMpmSlugs.entries.map { it.key to it.value }
    }

    val subtitle = when {
        peer.openToPlayGames.isNotEmpty() -> {
            val names = peer.openToPlayGames.joinToString(", ") { ad ->
                installedMpmSlugs[ad.slug] ?: ad.slug
            }
            "Open to play · $names"
        }
        peer.supportsMpmGames -> "Mesh games ready"
        else -> "Nearby"
    }
    val dot = when {
        !peer.isConnected -> null
        peer.openToPlayGames.isNotEmpty() || peer.supportsMpmGames -> palette.accentGreen
        else -> null
    }

    Box {
        PaperRow(
            title = peer.nickname,
            subtitle = subtitle,
            subtitleDot = dot,
            enabled = peer.isConnected && playableChoices.isNotEmpty(),
            leading = {
                PeerAvatar(
                    name = peer.nickname,
                    color = colorForPeer(PeerIdentity.mesh(peer.peerID), palette),
                    isFavorite = peer.isTrustedContact,
                    isOffline = !peer.isConnected
                )
            },
            trailing = { RowChevron() },
            onClick = {
                if (playableChoices.size == 1) {
                    onChallengeGame(playableChoices.first().first)
                } else if (playableChoices.size > 1) {
                    menuOpen = true
                }
            }
        )

        PaperDropdownMenu(
            expanded = menuOpen,
            onDismissRequest = { menuOpen = false },
            actions = playableChoices.map { (slug, name) ->
                PaperMenuAction(
                    title = "Challenge to $name",
                    icon = PaperIcons.Gamepad,
                    onClick = { onChallengeGame(slug) }
                )
            }
        )
    }
}

@Composable
private fun DiscoveredGameRow(
    item: DiscoveredGame,
    isInstalledExact: Boolean,
    onReview: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val m = item.pkg.manifest
    val (trustLabel, trustDot) = when (item.trust.tier) {
        ScriptTrustTier.BUILT_IN -> "Built-in" to palette.accentGreen
        ScriptTrustTier.REPUTABLE -> "Reputable" to palette.accentGreen
        ScriptTrustTier.UNKNOWN -> "Unverified" to palette.accentOrange
        ScriptTrustTier.BLOCKED_OR_REVOKED -> "Blocked" to palette.accentRed
    }
    PaperRow(
        title = m.name,
        subtitle = "$trustLabel · v${m.version}",
        subtitleDot = trustDot,
        enabled = !item.trust.isBlocked,
        leading = { PaperRowIcon(icon = PaperIcons.Gamepad) },
        trailing = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MpmModeBadge(isMpm = m.isMpm)
                if (isInstalledExact) {
                    PaperBadge(text = "Installed")
                } else if (!item.trust.isBlocked) {
                    RowChevron()
                }
            }
        },
        onClick = if (!isInstalledExact && !item.trust.isBlocked) onReview else null
    )
}

@Composable
private fun MpmModeBadge(isMpm: Boolean) {
    val palette = LocalPaperPalette.current
    val tint = if (isMpm) palette.accentGreen else palette.inkMuted
    val container = if (isMpm) {
        palette.accentGreen.copy(alpha = if (palette.isDark) 0.14f else 0.08f)
    } else {
        palette.sunken
    }
    PaperBadge(
        text = if (isMpm) "MPM" else "Offline",
        color = tint,
        container = container
    )
}

private fun GameMode.conciseLabel(): String = when (this) {
    GameMode.MPM_1V1 -> "Bluetooth"
    GameMode.MPM_ROOM -> "Mesh room"
    GameMode.MPM_MESH_NATIVE -> "Mesh"
    GameMode.PASS_AND_PLAY -> "Pass & play"
    GameMode.SOLO -> "Solo"
}
