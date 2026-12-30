package com.bitchat.android.service.notifications

import android.content.Context
import com.bitchat.android.conversations.AppStateStore
import com.bitchat.android.conversations.ContactDirectory
import com.bitchat.android.identity.ContactIdentityResolver
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.NicknameProvider

/**
 * Shared background notification dispatch for BLE and Wi-Fi Aware transports when `MainActivity`
 * has detached its UI delegate (`delegate == null`) or when favorite notices arrive over mesh.
 */
internal object MeshBackgroundNotificationHelper {

    fun notifyPublicMeshAttentionIfNeeded(
        context: Context,
        message: BitchatMessage,
        myPeerID: String,
        notificationManager: NotificationManager,
        peerNicknameLookup: (String) -> String? = { null },
        peerFingerprintLookup: (String) -> String? = { null },
        isPanicSuspended: () -> Boolean = {
            MeshServiceHolder.isPanicSuspended() || StartupWipe.isIncompleteOnLaunch
        },
        isFingerprintBlocked: (String) -> Boolean = { fingerprint ->
            isUserBlocked(context, fingerprint)
        },
        currentNicknameProvider: () -> String = {
            AppStateStore.nickname.value.ifBlank {
                runCatching { NicknameProvider.getNickname(context, myPeerID) }.getOrDefault("")
            }
        }
    ) {
        if (isPanicSuspended()) return
        if (message.isPrivate || message.channel != null || message.isAppNotice) return
        val senderPeerID = message.senderPeerID
        if (senderPeerID != null && senderPeerID.equals(myPeerID, ignoreCase = true)) return
        if (MessageReactionCodec.isReaction(message)) return

        val senderFingerprint = senderPeerID?.let { resolveFingerprint(it, peerFingerprintLookup) }
        if (senderFingerprint != null && isFingerprintBlocked(senderFingerprint)) return

        val myNickname = currentNicknameProvider().trim()
        if (myNickname.isEmpty()) return

        val attention = ChannelNotificationMatcher.classify(message.content, myNickname)
        if (attention == ChannelAttention.NONE) return

        val senderNickname = senderPeerID?.let {
            runCatching { peerNicknameLookup(it) }.getOrNull()?.takeIf(String::isNotBlank)
        } ?: message.sender.ifBlank { senderPeerID ?: "peer" }

        notificationManager.setAppBackgroundState(true)
        notificationManager.showMeshMentionNotification(
            senderNickname = senderNickname,
            messageContent = message.content,
            senderPeerID = senderPeerID,
            isReply = attention == ChannelAttention.REPLY
        )
    }

    fun notifyFavoriteIfAllowed(
        context: Context,
        conversationID: String,
        senderNickname: String,
        isMutual: Boolean,
        notificationManager: NotificationManager,
        peerFingerprintLookup: (String) -> String? = { null },
        isPanicSuspended: () -> Boolean = {
            MeshServiceHolder.isPanicSuspended() || StartupWipe.isIncompleteOnLaunch
        },
        isFingerprintBlocked: (String) -> Boolean = { fingerprint ->
            isUserBlocked(context, fingerprint)
        }
    ) {
        if (isPanicSuspended()) return
        val fingerprint = resolveFingerprint(conversationID, peerFingerprintLookup)
        if (fingerprint != null && isFingerprintBlocked(fingerprint)) return

        notificationManager.syncFocusFromApp()
        notificationManager.showFavoriteNotification(
            conversationID = conversationID,
            senderNickname = senderNickname,
            isMutual = isMutual
        )
    }

    private fun resolveFingerprint(
        peerOrConversationID: String,
        peerFingerprintLookup: (String) -> String?
    ): String? {
        val canonical = ContactDirectory.canonicalConversationId(peerOrConversationID)
        return ContactIdentityResolver.fingerprintFromContactConversationId(canonical)
            ?: runCatching { peerFingerprintLookup(peerOrConversationID) }.getOrNull()
            ?: runCatching { ContactDirectory.resolve(canonical).noisePublicKey }
                .getOrNull()
                ?.let(ContactIdentityResolver::fingerprintHex)
    }

    private fun isUserBlocked(context: Context, fingerprint: String): Boolean = runCatching {
        val dm = DataManager(context.applicationContext)
        dm.loadBlockedUsers()
        dm.isUserBlocked(fingerprint)
    }.getOrDefault(false)
}
