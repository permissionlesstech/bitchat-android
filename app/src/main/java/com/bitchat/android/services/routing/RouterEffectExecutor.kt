package com.bitchat.android.services.routing

import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.nostr.dm.NostrTransport

/**
 * Carries out [RouterSideEffect]s in order, skipping those whose peer was cancelled or blocked
 * since. Never call it while holding [monitor], or transports could deadlock with the router.
 */
internal class RouterEffectExecutor(
    private val monitor: Any,
    private val queue: OutboxQueue,
    private val cancellations: DispatchCancellations,
    private val reachability: PeerReachability,
    private val nostr: NostrTransport,
    private val currentMesh: () -> MeshService,
    private val messageExpiredListener: () -> ((String) -> Unit)?
) {
    /** Returns the IDs of the messages that were not sent. */
    fun executeSideEffects(effects: List<RouterSideEffect>): Set<String> {
        if (effects.isEmpty()) return emptySet()
        val suppressedMessageIDs = HashSet<String>()
        for (effect in effects) {
            when (effect) {
                is RouterSideEffect.SendGeohashNostr -> {
                    if (!shouldDispatchSendEffect(effect.guard)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    nostr.sendPrivateMessageGeohash(
                        effect.content,
                        effect.recipientHex,
                        effect.messageID,
                        effect.sourceGeohash
                    )
                }
                is RouterSideEffect.SendMesh -> {
                    if (!shouldDispatchSendEffect(effect.guard, requiredQueuedMessageID = effect.messageID)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    effect.service.sendPrivateMessage(
                        effect.content,
                        effect.target,
                        effect.nickname,
                        effect.messageID
                    )
                }
                is RouterSideEffect.SendStandardNip17 -> {
                    if (!shouldDispatchSendEffect(effect.guard)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    sendStandardNip17Once(
                        effect.route,
                        effect.content,
                        effect.nickname,
                        effect.messageID
                    )
                }
                is RouterSideEffect.SendBitChatNostr -> {
                    if (!shouldDispatchSendEffect(effect.guard, requiredQueuedMessageID = effect.messageID)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    nostr.sendPrivateMessage(
                        effect.content,
                        effect.target,
                        effect.nickname,
                        effect.messageID
                    )
                }
                is RouterSideEffect.SendAccountNostr -> {
                    if (!shouldDispatchSendEffect(effect.guard)) {
                        suppressedMessageIDs.add(effect.messageID)
                        continue
                    }
                    nostr.sendAccountDirectMessage(
                        effect.content,
                        effect.accountPubkeyHex,
                        effect.messageID
                    )
                }
                is RouterSideEffect.KickHandshake -> {
                    if (!shouldDispatchSendEffect(effect.guard)) continue
                    try {
                        effect.service.initiateNoiseHandshake(effect.meshTarget)
                    } catch (_: Exception) { }
                }
                is RouterSideEffect.NotifySent -> {
                    if (effect.messageID in suppressedMessageIDs ||
                        synchronized(monitor) { cancellations.isDispatchCancelledLocked(effect.guard) }
                    ) {
                        continue
                    }
                    notifySent(effect.messageID)
                }
                is RouterSideEffect.NotifyExpired -> {
                    if (synchronized(monitor) { cancellations.isDispatchCancelledLocked(effect.guard) }) continue
                    notifyExpired(effect.messageID)
                }
            }
        }
        return suppressedMessageIDs
    }

    private fun shouldDispatchSendEffect(
        guard: DispatchGuard,
        requiredQueuedMessageID: String? = null
    ): Boolean {
        val (cancelledOrAbsent, currentMesh) = synchronized(monitor) {
            val cancelled = cancellations.isDispatchCancelledLocked(guard)
            val missingFromOutbox = requiredQueuedMessageID != null &&
                queue.messagesLocked(guard.conversationID)?.none { it.messageID == requiredQueuedMessageID } != false
            (cancelled || missingFromOutbox) to currentMesh()
        }
        if (cancelledOrAbsent) return false
        return guard.blockCheckIds.none { reachability.isPeerBlocked(it, currentMesh) }
    }

    private fun sendStandardNip17Once(
        route: NostrRoute.StandardNip17Plaintext,
        content: String,
        recipientNickname: String,
        messageID: String
    ) {
        if (route.useFavoriteTransport) {
            nostr.sendPrivateMessage(content, route.target, recipientNickname, messageID)
        } else {
            val pubkeyHex = route.accountPubkeyHex ?: return
            nostr.sendAccountDirectMessage(content, pubkeyHex, messageID)
        }
    }

    private fun notifySent(messageID: String) {
        try {
            AppStateStore.updatePrivateMessageStatus(
                messageID,
                DeliveryStatus.Sent
            )
        } catch (_: Exception) { }
    }

    private fun notifyExpired(messageID: String) {
        try {
            AppStateStore.updatePrivateMessageStatus(
                messageID,
                DeliveryStatus.Failed(MessageRouter.EXPIRED_FAILURE_REASON)
            )
        } catch (_: Exception) { }
        try {
            messageExpiredListener()?.invoke(messageID)
        } catch (_: Exception) { }
    }
}
