package com.bitchat.android.groups

/** A sealed message that some members may not have received yet. */
internal data class OutboxMessage(
    val conversationID: String,
    val messageID: String,
    val epoch: Long,
    val payload: SealedPayload,
    /** Failed relay attempts for each member still waiting, by fingerprint. */
    val waiting: Map<String, Int>,
    val sentOverMesh: Boolean,
    val confirmedByRelay: Boolean,
    val createdAtMs: Long
) {
    /** True when nothing suggests that any member received it. */
    val isUndelivered: Boolean get() = !sentOverMesh && !confirmedByRelay
}

internal class SealedPayload(val bytes: ByteArray) {
    override fun equals(other: Any?) = other is SealedPayload && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
}

/**
 * Durable queue of outgoing group messages. Holds ciphertext only, for at most a day.
 *
 * Methods that can drop messages return the dropped ones so the sender can be told.
 */
internal class GroupOutbox(private val vault: GroupVault) {
    var messages: List<OutboxMessage> = emptyList()
        private set
    private var isLoaded = false

    fun load(): Boolean {
        if (isLoaded) return true
        val restored = when (val contents = vault.load()) {
            is GroupVault.Contents.Data -> GroupStorageCoding.decodeOutbox(contents.bytes)
            GroupVault.Contents.Empty -> emptyList()
            GroupVault.Contents.Unavailable -> return false
        }
        isLoaded = true
        messages = restored + messages
        return true
    }

    fun add(message: OutboxMessage): List<OutboxMessage> {
        var kept = messages + message
        val ownGroup = kept.filter { it.conversationID == message.conversationID }
        kept = kept - ownGroup.dropLast(MAX_PER_GROUP).toSet()
        kept = kept.takeLast(MAX_TOTAL)
        var excess = kept.sumOf { it.payload.bytes.size } - MAX_TOTAL_BYTES
        while (excess > 0 && kept.size > 1) {
            excess -= kept.first().payload.bytes.size
            kept = kept.drop(1)
        }
        return replace(kept)
    }

    fun markSentOverMesh(sent: Set<OutboxMessage>) {
        if (sent.isEmpty()) return
        replace(messages.map { if (it in sent) it.copy(sentOverMesh = true) else it })
    }

    /** Offers recent messages for [fingerprint] on the mesh again, since the last try may be lost. */
    fun resendOverMesh(fingerprint: String, sinceMs: Long) {
        replace(
            messages.map {
                if (it.sentOverMesh && fingerprint in it.waiting && it.createdAtMs >= sinceMs) {
                    it.copy(sentOverMesh = false)
                } else {
                    it
                }
            }
        )
    }

    fun find(conversationID: String, messageID: String): OutboxMessage? =
        messages.firstOrNull { it.conversationID == conversationID && it.messageID == messageID }

    /**
     * Records a relay's answer for one member and returns the updated message. It leaves the
     * queue when nobody is waiting for it any more.
     */
    fun recordRelayResult(
        message: OutboxMessage,
        fingerprint: String,
        accepted: Boolean
    ): OutboxMessage {
        val attempts = (message.waiting[fingerprint] ?: return message) + 1
        val waiting = if (accepted || attempts >= MAX_ATTEMPTS) {
            message.waiting - fingerprint
        } else {
            message.waiting + (fingerprint to attempts)
        }
        val updated = message.copy(
            waiting = waiting,
            confirmedByRelay = message.confirmedByRelay || accepted
        )
        replace(
            messages.mapNotNull {
                if (it === message) updated.takeIf { waiting.isNotEmpty() } else it
            }
        )
        return updated
    }

    /**
     * Drops messages nobody can use any more: too old, sealed with a replaced key, or addressed
     * only to people who have left.
     */
    fun prune(nowMs: Long, recordFor: (String) -> GroupRecord?): List<OutboxMessage> = replace(
        messages.mapNotNull { message ->
            val group = recordFor(message.conversationID)?.group ?: return@mapNotNull null
            if (nowMs - message.createdAtMs > MAX_AGE_MS || message.epoch != group.epoch) {
                return@mapNotNull null
            }
            val waiting = message.waiting.filterKeys(group::isMember)
            if (waiting.size == message.waiting.size) message
            else message.copy(waiting = waiting).takeIf { waiting.isNotEmpty() }
        }
    )

    fun removeGroup(conversationID: String): List<OutboxMessage> =
        replace(messages.filterNot { it.conversationID == conversationID })

    fun wipe(): Boolean {
        messages = emptyList()
        isLoaded = true
        return vault.wipe()
    }

    /** Returns the messages that are no longer queued. */
    private fun replace(next: List<OutboxMessage>): List<OutboxMessage> {
        if (next == messages) return emptyList()
        val keptIDs = next.mapTo(HashSet()) { it.conversationID to it.messageID }
        val dropped = messages.filterNot { (it.conversationID to it.messageID) in keptIDs }
        messages = next
        // A failed write costs at most a repeated delivery, which receivers ignore by message ID.
        if (isLoaded) vault.save(GroupStorageCoding.encodeOutbox(next))
        return dropped
    }

    companion object {
        const val MAX_PER_GROUP = 100
        const val MAX_TOTAL = 400
        const val MAX_TOTAL_BYTES = 4 * 1024 * 1024
        const val MAX_ATTEMPTS = 8
        const val MAX_AGE_MS = 24 * 60 * 60 * 1000L
    }
}
