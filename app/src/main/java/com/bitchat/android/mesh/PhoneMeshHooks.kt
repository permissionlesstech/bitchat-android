package com.bitchat.android.mesh

import android.content.Context
import androidx.core.app.NotificationManagerCompat
import com.bitchat.android.chat.notice
import com.bitchat.android.language.appStrings
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.service.notifications.MeshBackgroundNotificationHelper
import com.bitchat.android.service.notifications.NotificationManager
import com.bitchat.android.service.notifications.NotificationTextUtils
import com.bitchat.android.service.notifications.messagePreviewLabels
import com.bitchat.android.services.IncomingMessageAdmission
import com.bitchat.android.services.NicknameProvider
import com.bitchat.android.services.ReactionNotificationPolicy
import com.bitchat.android.services.routing.MessageRouter

/**
 * What the phone adds to the mesh engine on every transport: it admits messages to the app state,
 * notifies while no screen is attached, and keeps the message router informed.
 */
internal class PhoneMeshHooks(
    private val context: Context,
    private val myPeerID: String,
    private val isScreenAttached: () -> Boolean,
    private val peerNickname: (peerID: String) -> String?,
    private val peerFingerprint: (peerID: String) -> String?
) {
    private val notifications = NotificationManager(
        context.applicationContext,
        NotificationManagerCompat.from(context.applicationContext)
    )

    fun create() = MeshHooks(
        onMessageReceived = ::admit,
        onPeerListUpdated = { peers -> router()?.onPeersUpdated(peers) },
        onDeliveryAckReceived = { messageID, peerID ->
            router()?.onMessageAcknowledged(messageID, peerID)
        },
        onReadReceiptReceived = { messageID, peerID ->
            router()?.onMessageAcknowledged(messageID, peerID)
        },
        announcementNicknameProvider = {
            try { NicknameProvider.getNickname(context, myPeerID) } catch (_: Exception) { null }
        },
        onPeerFavoritedUs = { conversationID, senderNickname, isMutual ->
            MeshBackgroundNotificationHelper.notifyFavoriteIfAllowed(
                context = context,
                conversationID = conversationID,
                senderNickname = senderNickname,
                isMutual = isMutual,
                notificationManager = notifications,
                peerFingerprintLookup = peerFingerprint
            )
        },
        favoriteNotice = { control, peerName, weFavoriteThem ->
            control.notice(peerName, weFavoriteThem, context.appStrings())
        }
    )

    /** Queued private messages leave as soon as a session is ready, without a screen polling. */
    fun onSessionEstablished(peerID: String) {
        try { router()?.onSessionEstablished(peerID) } catch (_: Exception) { }
    }

    /**
     * False when the app state refuses the message, as while a panic wipe runs or for a
     * duplicate. Such a message must not reach a screen or a notification.
     */
    private fun admit(message: BitchatMessage): Boolean {
        if (!IncomingMessageAdmission.admitToAppState(message)) return false
        if (!isScreenAttached()) {
            try { notifyInBackground(message) } catch (_: Exception) { }
        }
        return true
    }

    private fun notifyInBackground(message: BitchatMessage) {
        if (message.isPrivate && !message.isAppNotice &&
            ReactionNotificationPolicy.shouldNotify(message, myPeerID)
        ) {
            val senderPeerID = message.senderPeerID ?: return
            val nickname = try { peerNickname(senderPeerID) } catch (_: Exception) { null }
            val preview = NotificationTextUtils
                .buildPrivateMessagePreview(message, context.messagePreviewLabels())
            notifications.setAppBackgroundState(true)
            notifications.showPrivateMessageNotification(senderPeerID, nickname ?: senderPeerID, preview)
        } else if (!message.isPrivate && message.channel == null) {
            MeshBackgroundNotificationHelper.notifyPublicMeshAttentionIfNeeded(
                context = context,
                message = message,
                myPeerID = myPeerID,
                notificationManager = notifications,
                peerNicknameLookup = peerNickname,
                peerFingerprintLookup = peerFingerprint
            )
        }
    }

    private fun router(): MessageRouter? = MessageRouter.tryGetInstance()
}
