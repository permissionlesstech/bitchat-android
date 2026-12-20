package com.bitchat.android.bridge

import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.nostr.NostrEvent

/** Strict base32 geohash validation and precision-6 rendezvous cell canonicalization. */
object GeohashValidation {
    const val MAX_LENGTH = NostrCarrierPacket.MAX_GEOHASH_LENGTH
    const val BRIDGE_CELL_PRECISION = 6

    private const val ALLOWED_CHARS = "0123456789bcdefghjkmnpqrstuvwxyz"

    /** True when [value] is 1..12 lowercase base32 geohash characters. */
    fun isValidLowercase(value: String): Boolean =
        value.length in 1..MAX_LENGTH && value.all { it in ALLOWED_CHARS }

    /** Canonicalizes a geohash to lowercase after validating length 1..12 and base32 alphabet. */
    fun canonicalize(raw: String?): String? {
        val candidate = raw?.trim()?.lowercase() ?: return null
        return candidate.takeIf(::isValidLowercase)
    }

    /** Canonicalizes a precision-6 bridge rendezvous cell; rejects cells shorter than 6 chars. */
    fun canonicalBridgeCell(raw: String?): String? {
        val candidate = canonicalize(raw) ?: return null
        if (candidate.length < BRIDGE_CELL_PRECISION) return null
        return candidate.substring(0, BRIDGE_CELL_PRECISION)
    }
}

/** A remote participant visible across the mesh bridge (fresh within the activity window). */
data class BridgedParticipant(
    val pubkey: String,
    val nickname: String?,
    val lastSeenMs: Long
) {
    val displayName: String
        get() = "${nickname?.trim()?.takeIf { it.isNotEmpty() } ?: "anon"}#${pubkey.takeLast(4)}"
}

/** Immutable UI snapshot exposed to Compose via `ChatViewModel`. */
data class BridgeUiState(
    val enabled: Boolean = false,
    val activeCell: String? = null,
    val nearbyOnly: Boolean = false,
    val participants: List<BridgedParticipant> = emptyList()
)

/** Validated inbound bridge message ready for injection into the `#mesh` timeline. */
data class InboundBridgeMessage(
    val messageID: String,
    /**
     * Untrusted radio-copy hint recomputed from the event's `m` tag. Used only to suppress
     * duplicate rendering or replace a bridged row when an authenticated radio packet arrives.
     */
    val radioMessageIdHint: String?,
    val senderNickname: String,
    val participantNickname: String?,
    val senderPubkey: String,
    val content: String,
    val timestampMs: Long
)

/** Diagnostic counters for tests and Mesh Lab verification (no PII). */
data class BridgeTelemetrySnapshot(
    val gatewayUplinksSent: Long = 0,
    val gatewayUplinksAccepted: Long = 0,
    val gatewayDownlinksSent: Long = 0,
    val gatewayDownlinksReceived: Long = 0,
    val bridgeUplinksSent: Long = 0,
    val bridgeUplinksAccepted: Long = 0,
    val bridgeDownlinksSent: Long = 0,
    val bridgeDownlinksReceived: Long = 0,
    val bridgeRendezvousInjected: Long = 0
)

fun NostrCarrierPacket.Companion.fromNostrEvent(
    direction: NostrCarrierPacket.Direction,
    geohash: String,
    event: NostrEvent
): NostrCarrierPacket? {
    val canonicalGeohash = GeohashValidation.canonicalize(geohash) ?: return null
    val jsonBytes = runCatching { event.toJsonString().toByteArray(Charsets.UTF_8) }.getOrNull()
        ?: return null
    return create(direction, canonicalGeohash, jsonBytes)
}

fun NostrCarrierPacket.toNostrEvent(): NostrEvent? {
    val event = NostrEvent.fromJsonString(String(eventJson, Charsets.UTF_8)) ?: return null
    val id = asNonNullString(event.id)
    val pubkey = asNonNullString(event.pubkey)
    val content = asNonNullString(event.content)
    val sig = asNonNullString(event.sig)
    if (id.isNullOrBlank() || pubkey.isNullOrBlank() || content == null || sig.isNullOrBlank()) {
        return null
    }
    if (!hasValidTags(event.tags)) return null
    return event
}

private fun asNonNullString(value: Any?): String? = value as? String

private fun hasValidTags(tags: Any?): Boolean {
    val outer = tags as? List<*> ?: return false
    return outer.all { entry ->
        val tag = entry as? List<*> ?: return@all false
        tag.all { element -> element is String }
    }
}
