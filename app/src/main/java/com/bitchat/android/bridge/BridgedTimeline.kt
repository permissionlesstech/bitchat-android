package com.bitchat.android.bridge

/**
 * Puts bridged messages on the timeline, at most once each and never next to the copy that came by
 * radio. Which radio message an event copies is an untrusted hint from its sender.
 */
internal class BridgedTimeline(private val deps: BridgeEngine.Dependencies) {
    private val injectedEventIds = BoundedIdSet(BridgeEngine.MAX_TRACKED_IDS)
    private val observedRadioMessageIds = BoundedIdSet(BridgeEngine.MAX_TRACKED_IDS)

    // eventId -> untrusted radioMessageIdHint (liveness-pruned, mirroring iOS recordRadioAlias).
    private val injectedRadioAliases = LinkedHashMap<String, String>()

    /** Our own timeline already holds this message. */
    fun markOwn(eventId: String) {
        injectedEventIds.add(eventId)
    }

    /** Returns true if the message was added. */
    fun inject(message: InboundBridgeMessage): Boolean {
        if (!injectedEventIds.add(message.messageID)) return false
        if (message.radioMessageIdHint?.let(::radioCopyAlreadyPresent) == true) return false
        if (!deps.injectInboundBridgeMessage(message)) return false
        message.radioMessageIdHint?.let { recordRadioAlias(message.messageID, it) }
        return true
    }

    fun radioCopyAlreadyPresent(stableMessageId: String): Boolean =
        observedRadioMessageIds.contains(stableMessageId) ||
            deps.isRadioMessagePresent(stableMessageId)

    /** The radio copy arrived: it replaces the bridged messages that claim to be the same. */
    fun onRadioCopy(stableMessageId: String) {
        observedRadioMessageIds.add(stableMessageId)

        val matchingEventIds = injectedRadioAliases.entries
            .filter { it.value == stableMessageId }
            .map { it.key }
        for (eventId in matchingEventIds) {
            deps.removeInjectedBridgeMessage(eventId)
            injectedRadioAliases.remove(eventId)
        }
    }

    fun clear() {
        injectedEventIds.clear()
        observedRadioMessageIds.clear()
        injectedRadioAliases.clear()
    }

    private fun recordRadioAlias(eventId: String, radioMessageId: String) {
        if (eventId in injectedRadioAliases) return
        injectedRadioAliases[eventId] = radioMessageId
        if (injectedRadioAliases.size <= BridgeEngine.MAX_TRACKED_RADIO_ALIASES) return
        var overflow = injectedRadioAliases.size - BridgeEngine.MAX_TRACKED_RADIO_ALIASES
        val iter = injectedRadioAliases.entries.iterator()
        while (iter.hasNext() && overflow > 0) {
            val candidateId = iter.next().key
            if (!deps.isInjectedBridgeMessagePresent(candidateId)) {
                iter.remove()
                overflow--
            }
        }
    }
}
