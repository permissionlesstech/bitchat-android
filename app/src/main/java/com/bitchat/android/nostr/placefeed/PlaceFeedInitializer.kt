package com.bitchat.android.nostr.placefeed

import android.content.Context
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.relay.NostrRelayManager
import com.bitchat.android.nostr.relay.RelayDirectory
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.services.DataManager

/**
 * Wires [PlaceFeedManager] and [PlaceFeedPreferences] with live Android dependencies.
 */
object PlaceFeedInitializer {
    private const val TAG = "PlaceFeedInitializer"
    private const val OWNER_PLACE_FEED = "place-feed"

    fun initialize(context: Context): Boolean {
        val appContext = context.applicationContext
        return try {
            PlaceFeedPreferences.init(appContext)
            val dataManager by lazy { DataManager(appContext) }
            var loadedBlockListGeneration = -1L
            val notifications by lazy {
                NotificationManager(appContext, NotificationManagerCompat.from(appContext))
            }
            PlaceFeedManager.getInstance().initialize(
                PlaceFeedDependencies(
                    relayLookup = { geohash, count ->
                        RelayDirectory.closestRelaysForGeohash(geohash, count)
                    },
                    subscribe = { centerGeohash, filter, id, _, liveLocationToken, handler, onEose ->
                        NostrRelayManager.getInstance(appContext).subscribeForGeohash(
                            geohash = centerGeohash,
                            filter = filter,
                            id = id,
                            handler = handler,
                            includeDefaults = true,
                            nRelays = 5,
                            owner = OWNER_PLACE_FEED,
                            liveLocationToken = liveLocationToken,
                            // PlaceFeedManager dedupes per session; the shared deduplicator would
                            // drop every replayed event after a reopen, refresh or place switch.
                            observeOnly = true,
                            onEose = onEose
                        )
                    },
                    unsubscribe = { id ->
                        NostrRelayManager.getInstance(appContext).unsubscribe(id)
                    },
                    sendEvent = { event, relayUrls, liveLocationToken ->
                        NostrRelayManager.getInstance(appContext).sendEvent(
                            event = event,
                            relayUrls = relayUrls,
                            liveLocationToken = liveLocationToken
                        )
                    },
                    connectRelaysForCell = { cell, liveLocationToken ->
                        // Same relay selection as the center's subscription (nearest 5 + defaults).
                        NostrRelayManager.getInstance(appContext).ensureGeohashRelaysConnected(
                            geohash = cell,
                            nRelays = 5,
                            includeDefaults = true,
                            liveLocationToken = liveLocationToken
                        )
                    },
                    sendToDefaultRelays = { event, liveLocationToken ->
                        NostrRelayManager.getInstance(appContext).sendEventToDefaultRelays(
                            event = event,
                            liveLocationToken = liveLocationToken
                        )
                    },
                    deriveIdentity = { geohash ->
                        NostrIdentityBridge.deriveIdentity(geohash, appContext)
                    },
                    publicIdentity = {
                        NostrIdentityBridge.getCurrentNostrIdentity(appContext)
                    },
                    anyRelayConnected = { relayUrls ->
                        NostrRelayManager.getInstance(appContext).isAnyRelayConnected(relayUrls)
                    },
                    relayConnectedFlow = {
                        NostrRelayManager.getInstance(appContext).isConnected
                    },
                    canUplinkViaMesh = {
                        BridgeRuntime.tryGetInstance()?.canUplinkViaGateway() == true
                    },
                    uplinkViaMesh = { event, geohash, liveLocationToken ->
                        if (liveLocationToken == null || LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                            BridgeRuntime.tryGetInstance()
                                ?.uplinkGeohashViaMeshSuspend(event, geohash, liveLocationToken) == true
                        } else {
                            false
                        }
                    },
                    onRelayEventForGateway = { event, geohash, liveLocationToken ->
                        if (liveLocationToken == null || LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                            BridgeRuntime.tryGetInstance()
                                ?.onRelayPlaceFeedEvent(event, geohash, liveLocationToken)
                        }
                    },
                    isPubkeyBlocked = { pubkeyHex ->
                        val generation = DataManager.blockListGeneration()
                        if (loadedBlockListGeneration != generation) {
                            dataManager.loadGeohashBlockedUsers()
                            loadedBlockListGeneration = generation
                        }
                        dataManager.isGeohashUserBlocked(pubkeyHex)
                    },
                    onOwnPostEngagement = { engagement ->
                        notifications.syncFocusFromApp()
                        notifications.showPlaceFeedNotification(
                            placeLabel = engagement.placeLabel,
                            senderNickname = engagement.senderNickname,
                            body = engagement.body,
                            isReaction = engagement.isReaction,
                            reactionText = engagement.reactionText
                        )
                    }
                )
            )
            Log.d(TAG, "PlaceFeedManager initialized")
            true
        } catch (e: Exception) {
            Log.e(TAG, "Failed to initialize PlaceFeedManager: ${e.message}", e)
            false
        }
    }
}
