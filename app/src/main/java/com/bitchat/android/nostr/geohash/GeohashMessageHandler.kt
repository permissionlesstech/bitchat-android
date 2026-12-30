package com.bitchat.android.nostr.geohash

import android.app.Application
import android.util.Log
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProofOfWork
import com.bitchat.android.spam.SpamFilter
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/**
 * GeohashMessageHandler
 * - Processes kind=20000 Nostr events for geohash channels
 * - Updates repository for participants + nicknames
 * - Hides spam via [SpamFilter], then emits messages to MessageManager
 */
class GeohashMessageHandler(
    private val application: Application,
    private val repo: GeohashRepository,
    private val scope: CoroutineScope,
    private val dataManager: com.bitchat.android.services.DataManager,
    private val addChannelMessage: (String, BitchatMessage) -> Unit,
    private val signatureVerificationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    // The foreground handler runs on the main thread; the spam checks are CPU work.
    private val spamFilterDispatcher: CoroutineDispatcher = signatureVerificationDispatcher,
    private val onChannelMessageAccepted: (
        geohash: String,
        message: BitchatMessage,
        myPubkeyHex: String
    ) -> Unit = { _, _, _ -> }
) {
    companion object {
        private const val TAG = "GeohashMessageHandler"
        internal const val MAX_GEOHASH_MESSAGE_CHARS = 4_000

        internal fun capGeohashContent(
            content: String,
            maxChars: Int = MAX_GEOHASH_MESSAGE_CHARS
        ): String {
            if (content.length <= maxChars) return content
            if (content.length <= com.bitchat.android.features.cashu.CashuTokenDecoder.MAX_TOKEN_LENGTH &&
                com.bitchat.android.features.cashu.CashuTokenDecoder.decode(content, strict = true) != null
            ) {
                return content
            }
            var end = maxChars.coerceAtLeast(0)
            if (end > 0 && Character.isHighSurrogate(content[end - 1])) {
                end--
            }
            return content.substring(0, end) + "…"
        }
    }

    init {
        // A restored channel can receive events before the activity finishes starting up.
        // Load the saved filter before this handler can accept its first event.
        PoWPreferenceManager.init(application)
    }

    // Simple event deduplication
    private val processedIds = ArrayDeque<String>()
    private val seen = HashSet<String>()
    private val max = 2000

    private fun dedupe(id: String): Boolean {
        if (seen.contains(id)) return true
        seen.add(id)
        processedIds.addLast(id)
        if (processedIds.size > max) {
            val old = processedIds.removeFirst()
            seen.remove(old)
        }
        return false
    }

    fun onEvent(event: NostrEvent, subscribedGeohash: String) {
        scope.launch {
            try {
                if (event.kind != NostrKind.EPHEMERAL_EVENT && event.kind != NostrKind.GEOHASH_PRESENCE) return@launch
                val tagGeo = event.tags.firstOrNull { it.size >= 2 && it[0] == "g" }?.getOrNull(1)
                if (tagGeo == null || !tagGeo.equals(subscribedGeohash, true)) return@launch
                val hasValidSignature = withContext(signatureVerificationDispatcher) {
                    event.isValidSignature()
                }
                if (!hasValidSignature) {
                    Log.w(TAG, "Rejecting geohash event ${event.id.take(8)}... with invalid signature")
                    return@launch
                }
                if (dedupe(event.id)) return@launch

                // PoW validation (if enabled) - apply to chat messages primarily
                if (event.kind == NostrKind.EPHEMERAL_EVENT) {
                    val pow = PoWPreferenceManager.getCurrentSettings()
                    if (pow.enabled && pow.difficulty > 0) {
                        if (!NostrProofOfWork.validateDifficulty(event, pow.difficulty)) return@launch
                    }
                }

                // Normalize pubkey to lowercase for consistent blocking and storage
                val pubkey = event.pubkey.lowercase()

                // Blocked users check (use injected DataManager which has loaded state)
                if (dataManager.isGeohashUserBlocked(pubkey)) return@launch

                // Presence (20001) and chat (20000) both count, under the rule the globe uses too.
                repo.recordActivity(subscribedGeohash, event)
                
                event.tags.find { it.size >= 2 && it[0] == "n" }?.let { repo.cacheNickname(pubkey, it[1]) }
                event.tags.find { it.size >= 2 && it[0] == "t" && it[1] == "teleport" }?.let { repo.markTeleported(pubkey) }
                // Register a geohash DM alias for this participant so MessageRouter can route DMs via Nostr
                try {
                    com.bitchat.android.conversations.GeohashAliasRegistry.put("nostr_${pubkey.take(16)}", pubkey)
                } catch (_: Exception) { }

                // Stop here for presence events - they don't produce chat messages
                if (event.kind == NostrKind.GEOHASH_PRESENCE) return@launch

                // Skip our own events for message emission
                val my = NostrIdentityBridge.deriveIdentity(subscribedGeohash, application)
                if (my.publicKeyHex.equals(pubkey, true)) return@launch

                val isTeleportPresence = event.tags.any { it.size >= 2 && it[0] == "t" && it[1] == "teleport" } &&
                                         event.content.trim().isEmpty()
                if (isTeleportPresence) return@launch

                val senderName = repo.displayNameForNostrPubkeyUI(pubkey)
                val originalSender = repo.displayNameForNostrPubkey(pubkey)
                val hasNonce = try { NostrProofOfWork.hasNonce(event) } catch (_: Exception) { false }
                val powDifficulty = try {
                    if (hasNonce) NostrProofOfWork.calculateDifficulty(event.id).takeIf { it > 0 } else null
                } catch (_: Exception) { null }
                val msg = withContext(spamFilterDispatcher) {
                    val candidate = BitchatMessage(
                        id = event.id,
                        sender = senderName,
                        content = capGeohashContent(event.content),
                        timestamp = Date(event.createdAt * 1000L),
                        isRelay = false,
                        originalSender = originalSender,
                        senderPeerID = "nostr:$pubkey",
                        senderNostrPubkey = pubkey,
                        mentions = null,
                        channel = "#$subscribedGeohash",
                        powDifficulty = powDifficulty
                    )
                    if (SpamFilter.shared.shouldHide(candidate, SpamFilter.nostrSenderKey(pubkey))) {
                        null
                    } else {
                        candidate
                    }
                }
                if (msg == null) {
                    Log.d(TAG, "Hiding geohash spam ${event.id.take(8)}...")
                    return@launch
                }
                addChannelMessage("geo:$subscribedGeohash", msg)
                onChannelMessageAccepted(subscribedGeohash, msg, my.publicKeyHex)
            } catch (e: Exception) {
                Log.e(TAG, "onEvent error: ${e.message}")
            }
        }
    }
}
