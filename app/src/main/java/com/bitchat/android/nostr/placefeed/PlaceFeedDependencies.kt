package com.bitchat.android.nostr.placefeed

import android.util.Log
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrIdentity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

/** Live reply or reaction targeting one of the user's Place Feed posts. */
data class PlaceFeedEngagementEvent(
    val placeLabel: String,
    val senderNickname: String,
    val body: String,
    val isReaction: Boolean,
    val reactionText: String? = null
)

/**
 * Injectable dependencies for [PlaceFeedManager], mirroring iOS `LocationNotesDependencies`
 * so unit tests can run deterministically on the JVM without real relays or GPS.
 */
data class PlaceFeedDependencies(
    val relayLookup: (geohash: String, count: Int) -> List<String>,
    val subscribe: (
        centerGeohash: String,
        filter: NostrFilter,
        id: String,
        relayUrls: List<String>,
        liveLocationToken: Long?,
        handler: (NostrEvent) -> Unit,
        onEose: () -> Unit
    ) -> String,
    val unsubscribe: (id: String) -> Unit,
    val sendEvent: (event: NostrEvent, relayUrls: List<String>, liveLocationToken: Long?) -> Unit,
    val sendToDefaultRelays: (event: NostrEvent, liveLocationToken: Long?) -> Unit = { _, _ -> },
    /**
     * Opens connections to a cell's geo relays (keeping live-location gating) so events queued
     * for a neighboring cell's relays are actually delivered; the session only connects the center.
     */
    val connectRelaysForCell: (cell: String, liveLocationToken: Long?) -> Unit = { _, _ -> },
    val deriveIdentity: (geohash: String) -> NostrIdentity,
    val publicIdentity: () -> NostrIdentity? = { null },
    val anyRelayConnected: (relayUrls: List<String>) -> Boolean = { true },
    val relayConnectedFlow: () -> Flow<Boolean> = { emptyFlow() },
    /**
     * True when no Nostr relays are connected and a reachable mesh peer advertises
     * `PeerCapabilities.GATEWAY`, allowing offline Place Feed uplink without default-relay fallback.
     */
    val canUplinkViaMesh: () -> Boolean = { false },
    /**
     * Hands a locally signed Place Feed event (`kind 1`, `7`, `5`) to a nearby mesh gateway peer
     * over a `TO_GATEWAY` carrier when target geo relays are disconnected. Returns true only when
     * handed off to a gateway peer.
     */
    val uplinkViaMesh: suspend (event: NostrEvent, geohash: String, liveLocationToken: Long?) -> Boolean = { _, _, _ -> false },
    /**
     * Forwards a verified inbound relay Place Feed event (or locally published online event) to
     * the Internet Gateway engine for `FROM_GATEWAY` mesh rebroadcast when gateway mode is enabled.
     */
    val onRelayEventForGateway: (event: NostrEvent, geohash: String, liveLocationToken: Long?) -> Unit = { _, _, _ -> },
    val includeNeighborCells: () -> Boolean = { PlaceFeedPreferences.includeNeighborCells.value },
    val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    val verifySignature: (NostrEvent) -> Boolean = { it.isValidSignature() },
    val captureLiveLocationToken: () -> Long? = { LiveLocationPrivacyGate.captureToken() },
    val acceptsLiveLocationToken: (Long) -> Boolean = { LiveLocationPrivacyGate.accepts(it) },
    val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    /** Where inbound Schnorr signatures are checked; kept off the main thread. */
    val verifyDispatcher: CoroutineDispatcher = Dispatchers.Default,
    val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    val isPubkeyBlocked: (pubkeyHex: String) -> Boolean = { false },
    val onOwnPostEngagement: (PlaceFeedEngagementEvent) -> Unit = {},
    val logWarn: (String) -> Unit = { msg -> runCatching { Log.w("PlaceFeedManager", msg) } },
    val logError: (String) -> Unit = { msg -> runCatching { Log.e("PlaceFeedManager", msg) } }
)

private const val GEO_RELAY_COUNT = 5

/** The geo relays closest to [geohash], or none when the lookup fails. */
internal fun PlaceFeedDependencies.closestRelays(geohash: String): List<String> =
    runCatching { relayLookup(geohash, GEO_RELAY_COUNT) }.getOrDefault(emptyList())
