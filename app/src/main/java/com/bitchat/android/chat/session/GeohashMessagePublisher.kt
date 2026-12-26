package com.bitchat.android.chat.session

import android.app.Application
import android.util.Log
import com.bitchat.android.R
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.LiveLocationPrivacyGate
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.nostr.PoWPreferenceManager
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.nostr.protocol.NostrIdentityBridge
import com.bitchat.android.nostr.protocol.NostrProtocol
import com.bitchat.android.nostr.relay.NostrRelayManager
import java.util.Date
import kotlin.random.Random
import kotlinx.coroutines.CancellationException

/** Puts our message in a geohash channel: on screen first, then on the relays. */
internal class GeohashMessagePublisher(
    private val application: Application,
    private val messageManager: MessageManager,
    private val nostrRelayManager: NostrRelayManager,
    private val locationChannelManager: () -> LocationChannelManager?
) {
    /** Returns the text that says why the message was not sent, or null if it was. */
    suspend fun publish(
        content: String,
        channel: GeohashChannel,
        myPeerID: String,
        nickname: String?
    ): Int? {
        val locations = locationChannelManager() ?: return R.string.media_not_sent
        // Checked last: a channel left in between must not pass for one that was picked by hand.
        val isLiveDerived = locations.isSelectedChannelLiveDerived(channel)
        val liveLocationToken = locations.liveLocationTokenForSelectedChannel(channel)
        if (isLiveDerived && liveLocationToken == null ||
            !locations.canUseSelectedLocationChannel(channel)
        ) {
            Log.w(TAG, "Blocked message to a stale live-location channel")
            return R.string.geohash_not_sent_location
        }

        val tempId = "temp_${System.currentTimeMillis()}_${Random.nextInt(1000)}"
        var isPublished = false
        try {
            val pow = PoWPreferenceManager.getCurrentSettings()
            val localMsg = BitchatMessage(
                id = tempId,
                sender = nickname ?: myPeerID,
                content = content,
                timestamp = Date(),
                isRelay = false,
                senderPeerID = "geohash:${channel.geohash}",
                channel = "#${channel.geohash}",
                powDifficulty = if (pow.enabled) pow.difficulty else null,
                author = MessageAuthor.Me
            )
            messageManager.addChannelMessage("geo:${channel.geohash}", localMsg)
            val identity = NostrIdentityBridge.deriveIdentity(
                forGeohash = channel.geohash,
                context = application
            )
            val teleported = locations.teleported.value
            val event = NostrProtocol.createEphemeralGeohashEvent(
                content,
                channel.geohash,
                identity,
                nickname,
                teleported
            )
            messageManager.setChannelMessageWireID("geo:${channel.geohash}", tempId, event.id)
            // The location can also go while the event is made, which proof of work makes slow.
            isPublished = nostrRelayManager.sendEventToGeohash(
                event,
                channel.geohash,
                includeDefaults = false,
                nRelays = 5,
                liveLocationToken = liveLocationToken
            )
            if (!isPublished) {
                val isLocationGone =
                    liveLocationToken != null && !LiveLocationPrivacyGate.accepts(liveLocationToken)
                return if (isLocationGone) R.string.geohash_not_sent_location else R.string.media_not_sent
            }
            // If no relay is currently connected, hand the locally signed event to a nearby
            // mesh gateway peer (still kept in NostrRelayManager's queue; relays dedup by ID).
            if (liveLocationToken == null || LiveLocationPrivacyGate.accepts(liveLocationToken)) {
                BridgeRuntime.tryGetInstance()
                    ?.uplinkGeohashViaMesh(event, channel.geohash, liveLocationToken)
            }
            return null
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to send geohash message: ${e.message}")
            return if (isPublished) null else R.string.media_not_sent
        } finally {
            if (!isPublished) messageManager.removeMessageById(tempId)
        }
    }

    private companion object {
        const val TAG = "GeohashSession"
    }
}
