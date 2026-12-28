package com.bitchat.android.games.nostr

import android.content.Context
import android.util.Log
import com.bitchat.android.games.DiscoveredGame
import com.bitchat.android.games.DiscoverySource
import com.bitchat.android.games.GamePackage
import com.bitchat.android.games.engine.GameScriptRuntime
import com.bitchat.android.games.engine.SandboxedJsEngine
import com.bitchat.android.games.security.GameTrustEvaluator
import com.bitchat.android.nostr.NostrEvent
import com.bitchat.android.nostr.NostrFilter
import com.bitchat.android.nostr.NostrRelayManager
import com.bitchat.android.nostr.placefeed.PlaceFeedAuthorTrust
import com.bitchat.android.nostr.placefeed.PlaceFeedTrustResolver
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

/**
 * Tor-routed Nostr discovery repository for `kind 31995` Mesh Game scripts and NIP-32 audits.
 *
 * Privacy invariant (matching `PlaceFeedManager`): subscriptions open ONLY while the user has
 * Games → Discover explicitly open and are immediately torn down on close or Panic Wipe.
 */
class GameNostrRepository(
    private val context: Context,
    private val relayManagerProvider: () -> NostrRelayManager = { NostrRelayManager.getInstance(context) },
    private val runtime: GameScriptRuntime = SandboxedJsEngine()
) {
    companion object {
        private const val TAG = "GameNostrRepository"
        private const val SUB_OWNER = "mesh_games_discover"
        private const val MAX_DISCOVERED = 100
    }

    private val discoveredByPin = ConcurrentHashMap<String, GamePackage>()
    // scriptSha256 -> set of trusted auditor pubkeys who signed a `pass` label
    private val trustedAuditorsByHash = ConcurrentHashMap<String, MutableSet<String>>()
    private val activeSubIds = mutableSetOf<String>()

    private val _discovered = MutableStateFlow<List<DiscoveredGame>>(emptyList())
    val discovered: StateFlow<List<DiscoveredGame>> = _discovered.asStateFlow()

    private val _isLoading = MutableStateFlow(false)
    val isLoading: StateFlow<Boolean> = _isLoading.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    @Volatile
    private var suspendedForPanic = false

    fun trustEvaluator(isPubkeyBlocked: (String) -> Boolean = { false }): GameTrustEvaluator =
        GameTrustEvaluator.defaultForContext(
            context = context,
            isPubkeyBlocked = isPubkeyBlocked,
            trustedAuditCount = { hash -> trustedAuditorsByHash[hash.lowercase()]?.size ?: 0 }
        )

    /** Opens Tor-routed Nostr relay subscriptions for game scripts & NIP-32 audit labels. */
    fun startDiscovery(isPubkeyBlocked: (String) -> Boolean = { false }) {
        if (suspendedForPanic) return
        stopDiscovery()
        _isLoading.value = true
        _lastError.value = null
        try {
            val relays = relayManagerProvider()
            val scriptsSubId = relays.subscribe(
                filter = NostrFilter.gameScripts(limit = MAX_DISCOVERED),
                owner = SUB_OWNER,
                handler = { event -> handleIncomingGameEvent(event, DiscoverySource.NOSTR_RELAY, isPubkeyBlocked) },
                onEose = { _isLoading.value = false }
            )
            val auditsSubId = relays.subscribe(
                filter = NostrFilter.gameAuditLabels(limit = 200),
                owner = SUB_OWNER,
                handler = { event -> handleIncomingAuditEvent(event, isPubkeyBlocked) }
            )
            synchronized(activeSubIds) {
                activeSubIds += scriptsSubId
                activeSubIds += auditsSubId
            }
        } catch (e: Exception) {
            Log.w(TAG, "Failed to open game discovery subscription: ${e.message}")
            _isLoading.value = false
            _lastError.value = "Relays unavailable — offline games & BLE Share still work."
        }
    }

    /** Fetches a specific script addressed by `naddr1...` over Tor-routed relays. */
    fun fetchByNaddr(
        naddr: String,
        isPubkeyBlocked: (String) -> Boolean = { false }
    ): Result<GameNostrParser.GameAddress> = runCatching {
        val address = GameNostrParser.decodeGameNaddr(naddr)
            ?: error("Invalid game naddr (expected NIP-19 naddr for kind 31995)")
        if (suspendedForPanic) error("Discovery unavailable")
        val relays = relayManagerProvider()
        val subId = relays.subscribe(
            filter = NostrFilter.gameScriptByAddress(address.authorPubkeyHex, address.slug),
            owner = SUB_OWNER,
            handler = { event -> handleIncomingGameEvent(event, DiscoverySource.MANUAL_IMPORT, isPubkeyBlocked) }
        )
        synchronized(activeSubIds) { activeSubIds += subId }
        address
    }

    /** Parses and verifies a pasted raw signed `kind 31995` JSON event completely offline. */
    fun importRawEventJson(
        rawJson: String,
        isPubkeyBlocked: (String) -> Boolean = { false }
    ): Result<DiscoveredGame> = runCatching {
        val event = NostrEvent.fromJsonString(rawJson.trim())
            ?: error("Could not parse Nostr event JSON")
        val pkg = GameNostrParser.parseAndVerifyGameEvent(event, rawJson.trim(), runtime).getOrThrow()
        val trust = trustEvaluator(isPubkeyBlocked).evaluate(pkg.manifest, isBuiltIn = false)
        discoveredByPin[pkg.manifest.pinKey] = pkg
        publishDiscovered(isPubkeyBlocked)
        DiscoveredGame(pkg = pkg, trust = trust, source = DiscoverySource.MANUAL_IMPORT)
    }

    fun stopDiscovery() {
        val ids = synchronized(activeSubIds) {
            val copy = activeSubIds.toList()
            activeSubIds.clear()
            copy
        }
        runCatching {
            val relays = relayManagerProvider()
            ids.forEach { relays.unsubscribe(it) }
            relays.unsubscribeOwner(SUB_OWNER)
        }
        _isLoading.value = false
    }

    fun clearForPanic() {
        suspendedForPanic = true
        stopDiscovery()
        discoveredByPin.clear()
        trustedAuditorsByHash.clear()
        _discovered.value = emptyList()
        _lastError.value = null
    }

    private fun handleIncomingGameEvent(
        event: NostrEvent,
        source: DiscoverySource,
        isPubkeyBlocked: (String) -> Boolean
    ) {
        if (suspendedForPanic) return
        val pkg = GameNostrParser.parseAndVerifyGameEvent(event, runtime = runtime).getOrNull() ?: return
        if (discoveredByPin.size >= MAX_DISCOVERED && !discoveredByPin.containsKey(pkg.manifest.pinKey)) return
        discoveredByPin[pkg.manifest.pinKey] = pkg
        publishDiscovered(isPubkeyBlocked)
    }

    private fun handleIncomingAuditEvent(
        event: NostrEvent,
        isPubkeyBlocked: (String) -> Boolean
    ) {
        if (suspendedForPanic) return
        val audit = GameNostrParser.parseAuditLabel(event) ?: return
        if (isPubkeyBlocked(audit.auditorPubkeyHex)) return
        val auditorTrust = PlaceFeedTrustResolver.trustForPubkey(context, audit.auditorPubkeyHex)
        val isTrustedAuditor = auditorTrust != PlaceFeedAuthorTrust.NONE ||
            audit.auditorPubkeyHex in GameTrustEvaluator.DEFAULT_CURATED_KEYS
        if (!isTrustedAuditor) return
        trustedAuditorsByHash.computeIfAbsent(audit.scriptSha256Hex) { ConcurrentHashMap.newKeySet() }
            .add(audit.auditorPubkeyHex)
        publishDiscovered(isPubkeyBlocked)
    }

    private fun publishDiscovered(isPubkeyBlocked: (String) -> Boolean) {
        val evaluator = trustEvaluator(isPubkeyBlocked)
        _discovered.value = discoveredByPin.values
            .map { pkg ->
                DiscoveredGame(
                    pkg = pkg,
                    trust = evaluator.evaluate(pkg.manifest, isBuiltIn = false),
                    source = DiscoverySource.NOSTR_RELAY
                )
            }
            .sortedWith(
                compareBy<DiscoveredGame> { it.trust.tier.ordinal }
                    .thenByDescending { it.pkg.manifest.createdAtSec }
            )
    }
}
