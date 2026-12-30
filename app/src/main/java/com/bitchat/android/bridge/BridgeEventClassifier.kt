package com.bitchat.android.bridge

import com.bitchat.android.model.MeshMessageIdentity
import com.bitchat.android.model.NostrCarrierPacket
import com.bitchat.android.nostr.protocol.NostrEvent
import com.bitchat.android.nostr.protocol.NostrKind

/** A rendezvous event that has the right shape. Its signature is not checked yet. */
internal sealed interface ClassifiedBridgeEvent {
    data object Presence : ClassifiedBridgeEvent
    data class Message(val inbound: InboundBridgeMessage) : ClassifiedBridgeEvent
}

/** Tells apart what may arrive on a rendezvous cell, and rejects everything else. */
internal class BridgeEventClassifier(private val isFresh: (NostrEvent) -> Boolean) {
    fun structurallyValidEvent(carrier: NostrCarrierPacket): Pair<String, NostrEvent>? {
        if (carrier.eventJson.size > NostrCarrierPacket.MAX_EVENT_JSON_BYTES) return null
        val cell = GeohashValidation.canonicalBridgeCell(carrier.geohash) ?: return null
        if (cell != carrier.geohash) return null
        val event = carrier.toNostrEvent() ?: return null
        if (classify(event, cell) == null) return null
        return cell to event
    }

    fun classify(event: NostrEvent, cell: String): ClassifiedBridgeEvent? {
        if (!isFresh(event)) return null
        if (GeohashValidation.canonicalBridgeCell(cell) != cell) return null
        if (event.tags.none { it.size >= 2 && it[0] == "r" && it[1] == cell }) return null

        return when (event.kind) {
            NostrKind.GEOHASH_PRESENCE -> ClassifiedBridgeEvent.Presence
            NostrKind.EPHEMERAL_EVENT -> {
                val content = event.content
                if (content.trim().isEmpty() ||
                    content.toByteArray(Charsets.UTF_8).size > BridgeEngine.MAX_CONTENT_BYTES
                ) {
                    return null
                }
                val nickname = event.tagValue("n")?.trim()?.takeIf { it.isNotEmpty() }
                val mTag = event.tags.firstOrNull { it.size >= 4 && it[0] == "m" }
                val radioHint = if (mTag != null && MESH_PEER_ID_REGEX.matches(mTag[2])) {
                    mTag[3].toLongOrNull()?.let { timestampMs ->
                        MeshMessageIdentity.stableID(mTag[2], timestampMs, content)
                    }
                } else {
                    null
                }
                val baseName = nickname ?: "anon"
                ClassifiedBridgeEvent.Message(
                    InboundBridgeMessage(
                        messageID = event.id,
                        radioMessageIdHint = radioHint,
                        senderNickname = "$baseName#${event.pubkey.takeLast(4)}",
                        participantNickname = nickname,
                        senderPubkey = event.pubkey,
                        content = content,
                        timestampMs = event.createdAt.toLong() * 1000L
                    )
                )
            }
            else -> null
        }
    }

    private companion object {
        val MESH_PEER_ID_REGEX = Regex("^[0-9a-fA-F]{16}$")
    }
}

internal fun NostrEvent.tagValue(name: String): String? =
    tags.firstOrNull { it.size >= 2 && it[0] == name }?.get(1)
