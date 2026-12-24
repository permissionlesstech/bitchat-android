package com.bitchat.android.nostr.placefeed

import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The open place and the state every part of [PlaceFeedManager] shares about it. Confined to the
 * manager's (main) thread, except [activeGatewayGeohashes].
 */
internal class PlaceFeedSession(var dependencies: PlaceFeedDependencies?) {

    /** Atomic cross-thread snapshot read by `BridgeRuntime` for passive gateway injection. */
    private data class GatewaySessionSnapshot(
        val cells: Set<String> = emptySet(),
        val liveLocationToken: Long? = null
    )

    val target = MutableStateFlow<PlaceFeedTarget?>(null)
    val state = MutableStateFlow(PlaceFeedState.IDLE)
    val initialLoadComplete = MutableStateFlow(false)
    val error = MutableStateFlow<PlaceFeedError?>(null)
    val isSending = MutableStateFlow(false)

    var activeLiveLocationToken: Long? = null
    var activeRelays: List<String> = emptyList()
    var validGeohashes: Set<String> = emptySet()
        private set
    var subscribedGeohashList: List<String> = emptyList()
        private set
    var isPlaceOpen: Boolean = false
        private set

    @Volatile
    private var gatewaySessionSnapshot: GatewaySessionSnapshot = GatewaySessionSnapshot()

    /**
     * Bumped whenever the place changes, the target is cleared, or panic wipe runs. Publishing
     * coroutines capture it up front and abandon their work (without publishing or touching
     * state) once it no longer matches.
     */
    var generation = 0L

    /** The place is open on [cells]; its posts are about to be requested. */
    fun startLoading(cells: List<String>, token: Long?) {
        state.value = PlaceFeedState.LOADING
        initialLoadComplete.value = false
        error.value = null
        subscribedGeohashList = cells
        validGeohashes = cells.toSet()
        isPlaceOpen = true
        gatewaySessionSnapshot = GatewaySessionSnapshot(cells = validGeohashes, liveLocationToken = token)
    }

    /** Stops accepting events for the place; its target stays. */
    fun closePlace() {
        isPlaceOpen = false
        gatewaySessionSnapshot = GatewaySessionSnapshot()
    }

    fun clearTarget() {
        activeLiveLocationToken = null
        activeRelays = emptyList()
        validGeohashes = emptySet()
        subscribedGeohashList = emptyList()
        target.value = null
    }

    /**
     * Returns the canonical lowercase geohash cells currently open in Place Feed (center plus
     * neighbors when enabled), or an empty set when Place Feed is closed or live-location consent
     * has been revoked. Thread-safe for cross-dispatcher reads from `BridgeRuntime`.
     */
    fun activeGatewayGeohashes(): Set<String> {
        val snapshot = gatewaySessionSnapshot
        if (snapshot.cells.isEmpty()) return emptySet()
        val token = snapshot.liveLocationToken
        if (token != null) {
            val deps = dependencies ?: return emptySet()
            if (!deps.acceptsLiveLocationToken(token)) return emptySet()
        }
        return snapshot.cells
    }
}
