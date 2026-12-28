package com.bitchat.android.ui.games

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.bitchat.android.core.ui.component.paper.MonoLabel
import com.bitchat.android.core.ui.component.paper.PaperButton
import com.bitchat.android.core.ui.component.paper.PaperButtonStyle
import com.bitchat.android.core.ui.component.paper.PaperCard
import com.bitchat.android.core.ui.component.paper.PaperChip
import com.bitchat.android.core.ui.component.paper.PaperDivider
import com.bitchat.android.core.ui.component.paper.PaperEmptyState
import com.bitchat.android.core.ui.component.paper.PaperIcons
import com.bitchat.android.core.ui.component.paper.PaperSectionHeader
import com.bitchat.android.core.ui.component.paper.PaperSegmented
import com.bitchat.android.core.ui.component.paper.PaperSpacing
import com.bitchat.android.core.ui.component.paper.PaperSwitch
import com.bitchat.android.core.ui.component.paper.paperTextFieldColors
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTitle
import com.bitchat.android.core.ui.component.sheet.BitchatSheetTopBar
import com.bitchat.android.core.ui.component.sheet.pageTop
import com.bitchat.android.games.ActiveMatch
import com.bitchat.android.games.BeaconState
import com.bitchat.android.games.DiscoveredGame
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.IncomingScriptBeam
import com.bitchat.android.games.InstalledGame
import com.bitchat.android.games.NearbyGamePeer
import com.bitchat.android.games.PendingChallenge
import com.bitchat.android.games.ScriptTrustAssessment
import com.bitchat.android.games.ScriptTrustTier
import com.bitchat.android.ui.BitchatScreenContainer
import com.bitchat.android.ui.theme.LocalPaperPalette
import kotlinx.coroutines.delay

/**
 * Full Soft Paper Games Hub (`GamesRoute`):
 * - Installed games with clear MPM vs Non-MPM badges, filters, active matches & challenge quick-launch
 * - Nearby tab with opt-in auto-expiring "Open to Play" BLE beacon & nearby MPM-capable peers
 * - Discover tab with Tor-routed Nostr `kind 31995` scripts, `naddr`/JSON import, BLE Share & Play beams,
 *   and the mandatory pre-install security gate.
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

    val snackbarHostState = remember { SnackbarHostState() }
    var reviewInstall by remember { mutableStateOf<Pair<GamePackage, ScriptTrustAssessment>?>(null) }
    var pickOpponentForSlug by remember { mutableStateOf<String?>(null) }
    var showImportField by remember { mutableStateOf(false) }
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

    val palette = LocalPaperPalette.current
    val filteredInstalled = remember(installed, filter) {
        when (filter) {
            GameLibraryFilter.ALL -> installed
            GameLibraryFilter.MPM_ONLY -> installed.filter { it.pkg.manifest.isMpm }
            GameLibraryFilter.SOLO_ONLY -> installed.filter { !it.pkg.manifest.isMpm }
        }
    }

    BitchatScreenContainer(modifier = Modifier.fillMaxSize(), applySystemBarInsets = false) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .windowInsetsPadding(WindowInsets.pageTop)
                .windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                BitchatSheetTopBar(
                    onClose = onDismiss,
                    title = {
                        BitchatSheetTitle(
                            if (challengePeerName != null) "Challenge $challengePeerName"
                            else "Games"
                        )
                    }
                )

                PaperSegmented(
                    options = GamesHubTab.entries,
                    selected = selectedTab,
                    onSelect = viewModel::selectTab,
                    label = { tab ->
                        when (tab) {
                            GamesHubTab.NEARBY -> if (challenges.isNotEmpty()) "${tab.label} (${challenges.size})" else tab.label
                            else -> tab.label
                        }
                    },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
                )

                LazyColumn(
                    modifier = Modifier.weight(1f).fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    // Challenge-target banner when launched from a Peer Profile
                    if (challengePeerID != null) {
                        item(key = "challenge_banner") {
                            Box(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(12.dp))
                                    .background(palette.accentGreen.copy(alpha = 0.14f))
                                    .padding(12.dp)
                            ) {
                                Text(
                                    text = "Pick any MPM (Bluetooth mesh playable) game below to challenge ${challengePeerName ?: challengePeerID.take(8)}.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = palette.ink
                                )
                            }
                        }
                    }

                    // Incoming challenges always surface clearly
                    if (challenges.isNotEmpty() && selectedTab != GamesHubTab.DISCOVER) {
                        item(key = "challenges_hdr") { PaperSectionHeader("Incoming Challenges") }
                        items(challenges, key = { "ch_${it.matchIdHex}" }) { ch ->
                            IncomingChallengeCard(
                                challenge = ch,
                                onAccept = {
                                    viewModel.acceptChallenge(ch.matchIdHex)?.let { onOpenMatch(it.matchIdHex) }
                                },
                                onDecline = { viewModel.declineChallenge(ch.matchIdHex) }
                            )
                        }
                    }

                    // Incoming offline BLE "Share & Play" script beams
                    if (beams.isNotEmpty()) {
                        item(key = "beams_hdr") { PaperSectionHeader("Shared Over Bluetooth") }
                        items(beams, key = { "beam_${it.beamIdHex}" }) { beam ->
                            IncomingBeamCard(
                                beam = beam,
                                onDownload = { viewModel.acceptScriptBeam(beam.beamIdHex) },
                                onReviewInstall = { pkg ->
                                    reviewInstall = pkg to viewModel.evaluateTrust(pkg)
                                },
                                onDismiss = { viewModel.dismissScriptBeam(beam.beamIdHex) }
                            )
                        }
                    }

                    when (selectedTab) {
                        GamesHubTab.INSTALLED -> {
                            if (activeMatches.isNotEmpty()) {
                                item(key = "active_hdr") { PaperSectionHeader("Active & Resumable Matches") }
                                items(activeMatches, key = { "match_${it.matchIdHex}" }) { match ->
                                    ActiveMatchCard(
                                        match = match,
                                        onResume = { onOpenMatch(match.matchIdHex) },
                                        onLeave = { viewModel.leaveOrDeleteMatch(match.matchIdHex) }
                                    )
                                }
                            }

                            item(key = "filter_chips") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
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

                            item(key = "installed_hdr") {
                                PaperSectionHeader("Installed (${filteredInstalled.size})")
                            }

                            items(filteredInstalled, key = { it.pkg.manifest.pinKey }) { item ->
                                InstalledGameCard(
                                    item = item,
                                    targetChallengePeer = if (challengePeerID != null) {
                                        challengePeerID to (challengePeerName ?: challengePeerID.take(8))
                                    } else null,
                                    hasNearbyMpmPeers = nearbyPeers.any { it.supportsMpmGames && it.isConnected },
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

                        GamesHubTab.NEARBY -> {
                            item(key = "beacon_card") {
                                OpenToPlayBeaconCard(
                                    beacon = beacon,
                                    mpmGames = installed.filter { it.pkg.manifest.isMpm },
                                    onStart = viewModel::startOpenToPlayBeacon,
                                    onStop = viewModel::stopOpenToPlayBeacon
                                )
                            }

                            item(key = "nearby_hdr") {
                                PaperSectionHeader(
                                    text = "Nearby MPM Players (${nearbyPeers.size})",
                                    trailing = {
                                        Text(
                                            text = "Query",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = palette.link,
                                            modifier = Modifier
                                                .clickable { viewModel.queryNearbyPeers() }
                                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                )
                            }

                            if (nearbyPeers.isEmpty()) {
                                item(key = "nearby_empty") {
                                    PaperEmptyState(
                                        icon = PaperIcons.Gamepad,
                                        title = "No MPM players spotted yet",
                                        body = "Turn on 'Open to Play' above to advertise selected MPM games to nearby Bluetooth peers, or tap Query to check connected peers."
                                    )
                                }
                            } else {
                                items(nearbyPeers, key = { it.peerID }) { peer ->
                                    NearbyGamePeerCard(
                                        peer = peer,
                                        installedMpmSlugs = installed
                                            .filter { it.pkg.manifest.isMpm }
                                            .associate { it.pkg.manifest.slug to it.pkg.manifest.name },
                                        onChallengeGame = { slug ->
                                            viewModel.challengePeer(peer.peerID, peer.nickname, slug)
                                                ?.let { onOpenMatch(it.matchIdHex) }
                                        }
                                    )
                                }
                            }
                        }

                        GamesHubTab.DISCOVER -> {
                            item(key = "discover_security_note") {
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(palette.sunken)
                                        .padding(12.dp)
                                ) {
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        MonoLabel(text = "NOSTR SCRIPTS · TOR-ROUTED · HASH-PINNED", color = palette.sectionLabel)
                                        Text(
                                            text = "Community scripts are distributed as signed Nostr events (kind 31995), pinned to their exact SHA-256 hash, and run inside a deterministic sandbox with zero network or key access. Unverified authors always require a risk review before installing.",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = palette.inkMuted
                                        )
                                    }
                                }
                            }

                            item(key = "import_toggle") {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    PaperButton(
                                        text = if (showImportField) "Hide Import" else "Import naddr / JSON",
                                        style = PaperButtonStyle.Tonal,
                                        compact = true,
                                        onClick = { showImportField = !showImportField }
                                    )
                                    PaperButton(
                                        text = "Refresh Relays",
                                        style = PaperButtonStyle.Secondary,
                                        loading = isDiscoverLoading,
                                        compact = true,
                                        onClick = viewModel::refreshNostrDiscovery
                                    )
                                }
                            }

                            if (showImportField) {
                                item(key = "import_box") {
                                    PaperCard(modifier = Modifier.fillMaxWidth()) {
                                        Column(
                                            modifier = Modifier.padding(12.dp),
                                            verticalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            OutlinedTextField(
                                                value = importInput,
                                                onValueChange = { importInput = it },
                                                label = { Text("Paste naddr1... or signed kind 31995 JSON") },
                                                colors = paperTextFieldColors(),
                                                modifier = Modifier.fillMaxWidth(),
                                                maxLines = 4
                                            )
                                            PaperButton(
                                                text = "Verify & Review",
                                                style = PaperButtonStyle.Primary,
                                                compact = true,
                                                enabled = importInput.isNotBlank(),
                                                onClick = {
                                                    val imported = viewModel.importNaddrOrJson(importInput)
                                                    if (imported != null) {
                                                        reviewInstall = imported.pkg to imported.trust
                                                        importInput = ""
                                                    }
                                                }
                                            )
                                        }
                                    }
                                }
                            }

                            discoverError?.let { err ->
                                item(key = "discover_err") {
                                    Text(
                                        text = err,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = palette.accentOrange
                                    )
                                }
                            }

                            if (discovered.isEmpty()) {
                                item(key = "discover_empty") {
                                    PaperEmptyState(
                                        icon = PaperIcons.CloudDownload,
                                        title = if (isDiscoverLoading) "Searching Nostr relays..." else "No community scripts loaded yet",
                                        body = "Community games published as kind 31995 events appear here when Tor relays are reachable, or paste an naddr / signed event JSON above.",
                                        loading = isDiscoverLoading
                                    )
                                }
                            } else {
                                items(discovered, key = { it.pkg.manifest.pinKey }) { item ->
                                    DiscoveredGameCard(
                                        item = item,
                                        isInstalledExact = installed.any { it.pkg.manifest.sha256Hex == item.pkg.manifest.sha256Hex },
                                        onReview = { reviewInstall = item.pkg to item.trust }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    // Security Review Gate before installing any Nostr or BLE-beamed script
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

    // Simple opponent picker when tapping "Challenge Nearby" from Installed tab
    pickOpponentForSlug?.let { slug ->
        val mpmPeers = nearbyPeers.filter { it.isConnected }
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { pickOpponentForSlug = null },
            title = { Text("Challenge nearby peer") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (mpmPeers.isEmpty()) {
                        Text("No connected nearby BLE peers right now. Turn on 'Open to Play' in the Nearby tab so passengers can find you.")
                    } else {
                        mpmPeers.forEach { peer ->
                            PaperButton(
                                text = "${peer.nickname}${if (peer.openToPlayGames.any { it.slug == slug }) " · Open to Play" else ""}",
                                style = PaperButtonStyle.Tonal,
                                compact = true,
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    pickOpponentForSlug = null
                                    viewModel.challengePeer(peer.peerID, peer.nickname, slug)
                                        ?.let { onOpenMatch(it.matchIdHex) }
                                }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                PaperButton(
                    text = "Close",
                    style = PaperButtonStyle.Text,
                    compact = true,
                    onClick = { pickOpponentForSlug = null }
                )
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledGameCard(
    item: InstalledGame,
    targetChallengePeer: Pair<String, String>?,
    hasNearbyMpmPeers: Boolean,
    onPlayLocal: (GameMode) -> Unit,
    onChallengePeerDirect: (String, String) -> Unit,
    onPickNearbyOpponent: () -> Unit,
    onUninstall: (() -> Unit)?
) {
    val palette = LocalPaperPalette.current
    val m = item.pkg.manifest
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = m.name,
                        style = MaterialTheme.typography.titleMedium,
                        color = palette.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    MonoLabel(
                        text = "${if (item.pkg.isBuiltIn) "BUILT-IN" else item.trustTier.name} · v${m.version} · ${m.fairness.badgeLabel}",
                        color = palette.inkFaint
                    )
                }
                MpmModePill(isMpm = m.isMpm, label = m.primaryBadge)
            }

            if (m.summary.isNotEmpty()) {
                Text(
                    text = m.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.inkMuted
                )
            }

            if (item.advertisedInBeacon) {
                MonoLabel(text = "ADVERTISED IN OPEN-TO-PLAY BEACON", color = palette.accentGreen)
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (m.isMpm) {
                    if (targetChallengePeer != null) {
                        PaperButton(
                            text = "Challenge ${targetChallengePeer.second}",
                            style = PaperButtonStyle.Primary,
                            compact = true,
                            onClick = { onChallengePeerDirect(targetChallengePeer.first, targetChallengePeer.second) }
                        )
                    } else {
                        PaperButton(
                            text = if (hasNearbyMpmPeers) "Challenge Nearby (MPM)" else "Challenge (MPM)",
                            style = PaperButtonStyle.Primary,
                            compact = true,
                            onClick = onPickNearbyOpponent
                        )
                    }
                }
                m.modes.filter { !it.isMpm }.forEach { localMode ->
                    PaperButton(
                        text = if (localMode == GameMode.SOLO) "Play Solo" else "Pass & Play",
                        style = if (m.isMpm) PaperButtonStyle.Tonal else PaperButtonStyle.Primary,
                        compact = true,
                        onClick = { onPlayLocal(localMode) }
                    )
                }
                if (onUninstall != null) {
                    PaperButton(
                        text = "Remove",
                        style = PaperButtonStyle.Text,
                        compact = true,
                        onClick = onUninstall
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OpenToPlayBeaconCard(
    beacon: BeaconState,
    mpmGames: List<InstalledGame>,
    onStart: (Set<String>, Int, Boolean) -> Unit,
    onStop: () -> Unit
) {
    val palette = LocalPaperPalette.current
    var selectedSlugs by remember(beacon.advertisedSlugs, mpmGames) {
        mutableStateOf(
            beacon.advertisedSlugs.ifEmpty {
                mpmGames.take(2).map { it.pkg.manifest.slug }.toSet()
            }
        )
    }
    var durationMin by remember(beacon.durationMinutes) { mutableIntStateOf(beacon.durationMinutes) }
    var onlyInGames by remember(beacon.onlyWhileInGames) { mutableStateOf(beacon.onlyWhileInGames) }
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }

    LaunchedEffect(beacon.isActive) {
        while (beacon.isActive) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Open to Play (BLE Beacon)",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink
                    )
                    val remainingSec = ((beacon.expiresAtMs - nowMs) / 1000L).coerceAtLeast(0L)
                    MonoLabel(
                        text = if (beacon.isActive) {
                            "LIVE · ${remainingSec / 60}m ${remainingSec % 60}s LEFT"
                        } else {
                            "OFF · INSTALLED GAMES STAY PRIVATE"
                        },
                        color = if (beacon.isActive) palette.accentGreen else palette.inkFaint
                    )
                }
                PaperSwitch(
                    checked = beacon.isActive,
                    onCheckedChange = { checked ->
                        if (checked) onStart(selectedSlugs, durationMin, onlyInGames) else onStop()
                    }
                )
            }

            Text(
                text = "Passive announcements never reveal your game list. Turn this on to advertise only the MPM games selected below so nearby passengers can challenge you.",
                style = MaterialTheme.typography.bodySmall,
                color = palette.inkMuted
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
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
                            if (beacon.isActive) {
                                if (next.isEmpty()) onStop() else onStart(next, durationMin, onlyInGames)
                            }
                        }
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MonoLabel(text = "AUTO-EXPIRE", color = palette.inkFaint)
                listOf(30, 60, 120).forEach { mins ->
                    PaperChip(
                        text = if (mins < 60) "${mins}m" else "${mins / 60}h",
                        selected = durationMin == mins,
                        onClick = {
                            durationMin = mins
                            if (beacon.isActive) onStart(selectedSlugs, mins, onlyInGames)
                        }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NearbyGamePeerCard(
    peer: NearbyGamePeer,
    installedMpmSlugs: Map<String, String>,
    onChallengeGame: (String) -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text(peer.nickname, style = MaterialTheme.typography.titleSmall, color = palette.ink)
                    MonoLabel(
                        text = buildString {
                            append(if (peer.supportsMpmGames) "MPM CAPABLE" else "MESH PEER")
                            if (peer.isTrustedContact) append(" · FAVORITE")
                        },
                        color = if (peer.supportsMpmGames) palette.accentGreen else palette.inkFaint
                    )
                }
            }
            if (peer.openToPlayGames.isNotEmpty()) {
                MonoLabel(text = "OPEN TO PLAY", color = palette.sectionLabel)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    peer.openToPlayGames.forEach { ad ->
                        val localName = installedMpmSlugs[ad.slug]
                        PaperButton(
                            text = if (localName != null) "Play $localName" else "${ad.slug} (Need Script)",
                            style = if (localName != null) PaperButtonStyle.Primary else PaperButtonStyle.Tonal,
                            enabled = localName != null,
                            compact = true,
                            onClick = { onChallengeGame(ad.slug) }
                        )
                    }
                }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    installedMpmSlugs.entries.take(3).forEach { (slug, name) ->
                        PaperButton(
                            text = "Challenge: $name",
                            style = PaperButtonStyle.Tonal,
                            compact = true,
                            onClick = { onChallengeGame(slug) }
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ActiveMatchCard(
    match: ActiveMatch,
    onResume: () -> Unit,
    onLeave: () -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onResume)
                .padding(PaperSpacing.Card),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(match.gameName, style = MaterialTheme.typography.titleSmall, color = palette.ink)
                MonoLabel(
                    text = "${match.status.label} · ${match.mode.displayLabel} · ${match.events.size} MOVES",
                    color = if (match.mode.isMpm) palette.accentGreen else palette.inkFaint
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PaperButton(text = "Open", style = PaperButtonStyle.Primary, compact = true, onClick = onResume)
                PaperButton(text = "End", style = PaperButtonStyle.Text, compact = true, onClick = onLeave)
            }
        }
    }
}

@Composable
private fun IncomingChallengeCard(
    challenge: PendingChallenge,
    onAccept: () -> Unit,
    onDecline: () -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${challenge.fromNickname} challenges you to ${challenge.gameName}",
                        style = MaterialTheme.typography.titleSmall,
                        color = palette.ink
                    )
                    MonoLabel(
                        text = "${challenge.mode.displayLabel} · ${if (challenge.isFromTrustedContact) "TRUSTED CONTACT" else "NEARBY PEER"}",
                        color = if (challenge.isFromTrustedContact) palette.accentGreen else palette.accentOrange
                    )
                }
            }
            if (challenge.missingScript || challenge.versionMismatch) {
                Text(
                    text = if (challenge.versionMismatch) {
                        "Script version hash differs. Ask ${challenge.fromNickname} to beam their version over BLE or update in Discover."
                    } else {
                        "You don't have '${challenge.gameSlug}' installed yet. ${challenge.fromNickname} can beam the signed Nostr script offline over BLE."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = palette.accentOrange
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!challenge.missingScript && !challenge.versionMismatch) {
                    PaperButton(text = "Accept", style = PaperButtonStyle.Primary, compact = true, onClick = onAccept)
                }
                PaperButton(text = "Decline", style = PaperButtonStyle.Tonal, compact = true, onClick = onDecline)
            }
        }
    }
}

@Composable
private fun IncomingBeamCard(
    beam: IncomingScriptBeam,
    onDownload: () -> Unit,
    onReviewInstall: (GamePackage) -> Unit,
    onDismiss: () -> Unit
) {
    val palette = LocalPaperPalette.current
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "${beam.fromNickname} shared '${beam.gameSlug}' over BLE",
                style = MaterialTheme.typography.titleSmall,
                color = palette.ink
            )
            MonoLabel(
                text = "${beam.totalBytes / 1024 + 1} KB · ${beam.receivedChunks}/${beam.totalChunks} CHUNKS · SHA ${beam.scriptSha256Hex.take(10)}",
                color = palette.inkFaint
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                val pkg = beam.completedPackage
                when {
                    pkg != null -> PaperButton(
                        text = "Review & Install",
                        style = PaperButtonStyle.Primary,
                        compact = true,
                        onClick = { onReviewInstall(pkg) }
                    )
                    !beam.accepted -> PaperButton(
                        text = "Download & Review",
                        style = PaperButtonStyle.Primary,
                        compact = true,
                        onClick = onDownload
                    )
                    else -> MonoLabel(text = "RECEIVING OVER NOISE...", color = palette.accentGreen)
                }
                PaperButton(text = "Dismiss", style = PaperButtonStyle.Text, compact = true, onClick = onDismiss)
            }
        }
    }
}

@Composable
private fun DiscoveredGameCard(
    item: DiscoveredGame,
    isInstalledExact: Boolean,
    onReview: () -> Unit
) {
    val palette = LocalPaperPalette.current
    val m = item.pkg.manifest
    PaperCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(PaperSpacing.Card),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(m.name, style = MaterialTheme.typography.titleMedium, color = palette.ink)
                    val trustTint = when (item.trust.tier) {
                        ScriptTrustTier.BUILT_IN, ScriptTrustTier.REPUTABLE -> palette.accentGreen
                        ScriptTrustTier.UNKNOWN -> palette.accentOrange
                        ScriptTrustTier.BLOCKED_OR_REVOKED -> palette.accentRed
                    }
                    MonoLabel(
                        text = "${item.trust.tier.name} · v${m.version} · SHA ${m.sha256Hex.take(8)}",
                        color = trustTint
                    )
                }
                MpmModePill(isMpm = m.isMpm, label = m.primaryBadge)
            }
            if (m.summary.isNotEmpty()) {
                Text(m.summary, style = MaterialTheme.typography.bodySmall, color = palette.inkMuted)
            }
            PaperButton(
                text = when {
                    isInstalledExact -> "Installed (Pinned)"
                    item.trust.isBlocked -> "Blocked"
                    item.trust.requiresHighFrictionWarning -> "Review Risks & Install"
                    else -> "Review & Install"
                },
                style = if (isInstalledExact) PaperButtonStyle.Tonal else PaperButtonStyle.Primary,
                enabled = !isInstalledExact && !item.trust.isBlocked,
                compact = true,
                onClick = onReview
            )
        }
    }
}

@Composable
fun MpmModePill(isMpm: Boolean, label: String) {
    val palette = LocalPaperPalette.current
    val color = if (isMpm) palette.accentGreen else palette.inkFaint
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(color.copy(alpha = if (isMpm) 0.16f else 0.10f))
            .border(1.dp, color.copy(alpha = 0.35f), RoundedCornerShape(999.dp))
            .padding(horizontal = 10.dp, vertical = 4.dp)
    ) {
        MonoLabel(text = label, color = color)
    }
}
