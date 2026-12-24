package com.bitchat.android.nostr.geohash

import android.util.Log
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrIdentity
import com.bitchat.android.nostr.protocol.NostrKind
import com.bitchat.android.nostr.protocol.NostrProofOfWork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Creates the short-lived signed events of geohash channels and of the mesh bridge. */
internal object GeohashBridgeEvents {
    private const val TAG = "NostrProtocol"

    /**
     * Create a geohash-scoped presence event (kind 20001)
     * Has no content and no nickname, used for participant counting
     */
    suspend fun createGeohashPresenceEvent(
        geohash: String,
        senderIdentity: NostrIdentity
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf<List<String>>()
        tags.add(listOf("g", geohash))

        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.GEOHASH_PRESENCE,
            tags = tags,
            content = ""
        )

        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create a geohash-scoped ephemeral public message (kind 20000).
     * Includes Proof of Work mining if enabled in settings.
     */
    suspend fun createEphemeralGeohashEvent(
        content: String,
        geohash: String,
        senderIdentity: NostrIdentity,
        nickname: String?,
        teleported: Boolean
    ): NostrEvent = withContext(Dispatchers.Default) {
        val tags = mutableListOf<List<String>>()
        tags.add(listOf("g", geohash))

        if (!nickname.isNullOrEmpty()) {
            tags.add(listOf("n", nickname))
        }

        if (teleported) {
            // Use tag consistent with event handlers ("t","teleport")
            tags.add(listOf("t", "teleport"))
        }

        var event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = (System.currentTimeMillis() / 1000).toInt(),
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = tags,
            content = content
        )

        // Check if Proof of Work is enabled
        val powSettings = PoWPreferenceManager.getCurrentSettings()
        if (powSettings.enabled && powSettings.difficulty > 0) {
            Log.d(TAG, "PoW enabled for geohash event: difficulty=${powSettings.difficulty}")

            try {
                PoWPreferenceManager.startMining()

                val minedEvent = NostrProofOfWork.mineEvent(
                    event = event,
                    targetDifficulty = powSettings.difficulty,
                    maxIterations = 2_000_000
                )

                if (minedEvent != null) {
                    event = minedEvent
                    val actualDifficulty = NostrProofOfWork.calculateDifficulty(event.id)
                    Log.d(TAG, "PoW mining successful: target=${powSettings.difficulty}, actual=$actualDifficulty, nonce=${NostrProofOfWork.getNonce(event)}")
                } else {
                    Log.w(TAG, "PoW mining failed, proceeding without PoW")
                }
            } finally {
                PoWPreferenceManager.stopMining()
            }
        }

        return@withContext senderIdentity.signEvent(event)
    }

    /**
     * Create an iOS-compatible public `#mesh` rendezvous event (kind 20000) tagged with `r`
     * (precision-6 cell), optional `n` (nickname), and optional `m` (`[stableId, meshSenderId,
     * timestampMs]`) for radio/bridge duplicate reconciliation.
     */
    fun createBridgeMeshEvent(
        content: String,
        cell: String,
        senderIdentity: NostrIdentity,
        nickname: String?,
        meshSenderId: String?,
        meshTimestampMs: Long?,
        createdAtSeconds: Int
    ): NostrEvent {
        val tags = mutableListOf(listOf("r", cell))
        nickname?.trim()?.takeIf { it.isNotEmpty() }?.let { tags += listOf("n", it) }
        val sender = meshSenderId?.trim()?.takeIf { it.isNotEmpty() }
        if (sender != null && meshTimestampMs != null) {
            val stableId = com.bitchat.android.model.MeshMessageIdentity.stableID(
                sender,
                meshTimestampMs,
                content
            )
            tags += listOf("m", stableId, sender, meshTimestampMs.toString())
        }
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.EPHEMERAL_EVENT,
            tags = tags,
            content = content
        )
        return senderIdentity.signEvent(event)
    }

    /** Create an iOS-compatible mesh-bridge presence heartbeat (kind 20001) tagged with `r`. */
    fun createBridgePresenceEvent(
        cell: String,
        senderIdentity: NostrIdentity,
        createdAtSeconds: Int
    ): NostrEvent {
        val event = NostrEvent(
            pubkey = senderIdentity.publicKeyHex,
            createdAt = createdAtSeconds,
            kind = NostrKind.GEOHASH_PRESENCE,
            tags = listOf(listOf("r", cell)),
            content = ""
        )
        return senderIdentity.signEvent(event)
    }
}
