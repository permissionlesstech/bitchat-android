package com.bitchat.android.ui.games

import androidx.lifecycle.ViewModel
import com.bitchat.android.games.ActiveMatch
import com.bitchat.android.games.BeaconState
import com.bitchat.android.games.DiscoveredGame
import com.bitchat.android.games.GameMode
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.IncomingScriptBeam
import com.bitchat.android.games.InstalledGame
import com.bitchat.android.games.MeshGamesRuntime
import com.bitchat.android.games.NearbyGamePeer
import com.bitchat.android.games.PendingChallenge
import com.bitchat.android.games.ScriptTrustAssessment
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

/** Filter options in the Games Hub Installed tab to clearly distinguish MPM vs Non-MPM games. */
enum class GameLibraryFilter(val label: String) {
    ALL("All"),
    MPM_ONLY("MPM · Mesh"),
    SOLO_ONLY("Non-MPM")
}

enum class GamesHubTab(val label: String) {
    INSTALLED("Installed"),
    NEARBY("Nearby"),
    DISCOVER("Discover")
}

@HiltViewModel
class GamesViewModel @Inject constructor(
    private val runtime: MeshGamesRuntime
) : ViewModel() {

    val installedGames: StateFlow<List<InstalledGame>> = runtime.installedGames
    val activeMatches: StateFlow<List<ActiveMatch>> = runtime.activeMatches
    val pendingChallenges: StateFlow<List<PendingChallenge>> = runtime.pendingChallenges
    val nearbyPeers: StateFlow<List<NearbyGamePeer>> = runtime.nearbyPeers
    val beaconState: StateFlow<BeaconState> = runtime.beaconState
    val incomingBeams: StateFlow<List<IncomingScriptBeam>> = runtime.incomingBeams
    val discoveredGames: StateFlow<List<DiscoveredGame>> = runtime.discoveredGames
    val isDiscoverLoading: StateFlow<Boolean> = runtime.isDiscoverLoading
    val discoverError: StateFlow<String?> = runtime.discoverError
    val soundEnabled: StateFlow<Boolean> = runtime.soundEnabled

    fun toggleSound() = runtime.toggleSound()

    private val _selectedTab = MutableStateFlow(GamesHubTab.INSTALLED)
    val selectedTab: StateFlow<GamesHubTab> = _selectedTab.asStateFlow()

    private val _filter = MutableStateFlow(GameLibraryFilter.ALL)
    val filter: StateFlow<GameLibraryFilter> = _filter.asStateFlow()

    private val _statusToast = MutableStateFlow<String?>(null)
    val statusToast: StateFlow<String?> = _statusToast.asStateFlow()

    fun selectTab(tab: GamesHubTab) {
        _selectedTab.value = tab
        if (tab == GamesHubTab.DISCOVER) {
            runtime.startNostrDiscovery()
        } else {
            runtime.stopNostrDiscovery()
        }
        if (tab == GamesHubTab.NEARBY) {
            runtime.queryAllMpmPeers()
        }
    }

    fun selectFilter(filter: GameLibraryFilter) {
        _filter.value = filter
    }

    fun onHubVisibilityChanged(isOpen: Boolean) {
        runtime.onGamesScreenVisibilityChanged(isOpen)
        if (!isOpen) {
            runtime.stopNostrDiscovery()
        }
    }

    fun clearToast() {
        _statusToast.value = null
    }

    fun startLocalMatch(slug: String, mode: GameMode): ActiveMatch? {
        return runtime.startLocalMatch(slug, mode)
            .onFailure { _statusToast.value = it.message ?: "Could not start game" }
            .getOrNull()
    }

    fun challengePeer(peerID: String, peerNickname: String, slug: String, mode: GameMode? = null): ActiveMatch? {
        return runtime.challengePeer(peerID, peerNickname, slug, mode)
            .onSuccess { _statusToast.value = "Challenge sent to $peerNickname" }
            .onFailure { _statusToast.value = it.message ?: "Could not send challenge" }
            .getOrNull()
    }

    fun acceptChallenge(matchIdHex: String): ActiveMatch? {
        return runtime.acceptChallenge(matchIdHex)
            .onFailure { _statusToast.value = it.message ?: "Could not accept challenge" }
            .getOrNull()
    }

    fun declineChallenge(matchIdHex: String, reason: String = "declined") {
        runtime.declineChallenge(matchIdHex, reason)
    }

    fun dispatchAction(matchIdHex: String, actionPayloadJson: String) {
        runtime.dispatchAction(matchIdHex, actionPayloadJson)
            .onFailure { _statusToast.value = it.message ?: "Action failed" }
    }

    fun leaveOrDeleteMatch(matchIdHex: String) {
        runtime.leaveOrDeleteMatch(matchIdHex)
    }

    fun startOpenToPlayBeacon(slugs: Set<String>, durationMinutes: Int, onlyWhileInGames: Boolean) {
        runtime.startOpenToPlayBeacon(slugs, durationMinutes, onlyWhileInGames)
    }

    fun stopOpenToPlayBeacon() {
        runtime.stopOpenToPlayBeacon()
    }

    fun queryNearbyPeers() {
        runtime.queryAllMpmPeers()
    }

    fun evaluateTrust(pkg: GamePackage): ScriptTrustAssessment = runtime.evaluateTrust(pkg)

    fun installGame(pkg: GamePackage, userAcknowledgedRisks: Boolean): Boolean {
        return runtime.installGame(pkg, userAcknowledgedRisks)
            .onSuccess { _statusToast.value = "Installed ${pkg.manifest.name}" }
            .onFailure { _statusToast.value = it.message ?: "Install blocked" }
            .isSuccess
    }

    fun uninstallGame(slug: String) {
        if (runtime.uninstallGame(slug)) {
            _statusToast.value = "Removed game"
        }
    }

    fun offerScriptBeam(peerID: String, slug: String) {
        runtime.offerScriptBeam(peerID, slug)
            .onSuccess { _statusToast.value = "Offered script over BLE" }
            .onFailure { _statusToast.value = it.message ?: "Cannot beam script" }
    }

    fun acceptScriptBeam(beamIdHex: String) {
        runtime.acceptScriptBeam(beamIdHex)
    }

    fun dismissScriptBeam(beamIdHex: String) {
        runtime.dismissScriptBeam(beamIdHex)
    }

    fun importNaddrOrJson(input: String): DiscoveredGame? {
        val trimmed = input.trim()
        if (trimmed.isEmpty()) return null
        return if (trimmed.startsWith("{")) {
            runtime.importRawGameEventJson(trimmed)
                .onFailure { _statusToast.value = it.message ?: "Invalid game script JSON" }
                .getOrNull()
        } else {
            runtime.fetchGameByNaddr(trimmed)
                .onSuccess { _statusToast.value = "Fetching ${it.slug} from Nostr relays..." }
                .onFailure { _statusToast.value = it.message ?: "Invalid naddr" }
            null
        }
    }

    fun refreshNostrDiscovery() {
        runtime.startNostrDiscovery()
    }
}
