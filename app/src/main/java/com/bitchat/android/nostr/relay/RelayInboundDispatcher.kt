package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.nostr.dm.PendingGiftWraps
import com.bitchat.android.nostr.protocol.NostrResponse
import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionInfo
import com.google.gson.JsonParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** Reads what relays send, and passes events on to the subscription that asked for them. */
internal class RelayInboundDispatcher(
    private val scope: CoroutineScope,
    private val activeSubscriptions: Map<String, SubscriptionInfo>,
    private val subscriptions: RelaySubscriptions,
    private val sockets: RelaySockets,
    private val statuses: RelayStatusList,
    private val publishConfirmations: NostrPublishConfirmations,
    private val eventDeduplicator: NostrEventDeduplicator
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    fun handleMessage(message: String, relayUrl: String) {
        try {
            val jsonElement = JsonParser.parseString(message)
            if (!jsonElement.isJsonArray) {
                Log.w(TAG, "Received non-array message from relay")
                return
            }

            val response = NostrResponse.fromJsonArray(jsonElement.asJsonArray)

            when (response) {
                is NostrResponse.Event -> {
                    statuses.countReceivedEvent(relayUrl)

                    // CLIENT-SIDE FILTER ENFORCEMENT: Ensure this event matches the subscription's filter
                    val subscriptionInfo = activeSubscriptions[response.subscriptionId]
                        ?: return
                    if (!isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) return
                    subscriptionInfo.let { subInfo ->
                        val matches = try { subInfo.filter.matches(response.event) } catch (e: Exception) { true }
                        if (!matches) {
                            // Do NOT call deduplicator here to allow the correct subscription to process it later
                            return
                        }
                    }

                    if (subscriptionInfo.observeOnly) {
                        subscriptions.handlerFor(response.subscriptionId)?.invoke(response.event)
                        return
                    }

                    // DEDUPLICATION: Check if we've already processed this event
                    eventDeduplicator.processEvent(response.event) { event ->
                        // Call handler for new events only
                        val handler = subscriptions.handlerFor(response.subscriptionId)
                        if (handler != null) {
                            scope.launch(Dispatchers.Main) {
                                if (isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) {
                                    handler(event)
                                }
                            }
                        } else {
                            Log.w(TAG, "⚠️ No handler for Nostr subscription")
                        }
                    }

                }

                is NostrResponse.EndOfStoredEvents -> {
                    val subscriptionInfo = activeSubscriptions[response.subscriptionId]
                    val eoseCallback = subscriptionInfo?.onEose
                    if (eoseCallback != null) {
                        scope.launch(Dispatchers.Main) {
                            if (isNetworkActionAllowed(subscriptionInfo.liveLocationToken)) {
                                eoseCallback()
                            }
                        }
                    }
                }

                is NostrResponse.Ok -> {
                    publishConfirmations.onAnswer(response.eventId, relayUrl, response.accepted)
                    val wasGiftWrap = PendingGiftWraps.consume(response.eventId)
                    if (!response.accepted) {
                        val level = if (wasGiftWrap) Log.WARN else Log.ERROR
                        Log.println(level, TAG, "Event rejected by relay: ${response.message ?: "no reason"}")
                    }
                }

                is NostrResponse.Notice -> {
                    // No action needed
                }

                is NostrResponse.Closed -> {
                    val isTerminalRejection =
                        response.message.startsWith("auth-required:", ignoreCase = true) ||
                            response.message.startsWith("restricted:", ignoreCase = true)
                    if (!isTerminalRejection) {
                        sockets.subscriptions.computeIfPresent(relayUrl) { _, set -> set - response.subscriptionId }
                    }
                    Log.w(TAG, "Relay closed subscription: ${response.message.ifBlank { "no reason" }}")
                }

                is NostrResponse.Auth -> {
                    Log.w(TAG, "Relay requested NIP-42 AUTH (unsupported)")
                }

                is NostrResponse.Unknown -> {
                    // No action needed
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to parse relay message")
        }
    }
}
