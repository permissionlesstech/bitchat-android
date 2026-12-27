package com.bitchat.android.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.RemoteInput
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.DataManager
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.service.notifications.NotificationManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Date
import java.util.UUID

/** Handles privacy-scoped direct reply and mark-read actions from DM notifications. */
class ConversationNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (StartupWipe.isIncompleteOnLaunch) return
        val conversationID = intent.getStringExtra(NotificationManager.EXTRA_PEER_ID)
            ?.let(ContactDirectory::canonicalConversationId)
            ?: return
        val panicGeneration = MeshServiceHolder.currentPanicGeneration()
        // A wipe that ran meanwhile must not get the text of the reply back.
        fun isWiped() = MeshServiceHolder.isPanicSuspended() ||
            MeshServiceHolder.currentPanicGeneration() != panicGeneration
        val pendingResult = goAsync()
        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            var unsentReply: String? = null
            var isInChat = false
            try {
                var acknowledged = false
                when (intent.action) {
                    NotificationManager.ACTION_MARK_CONVERSATION_READ -> {
                        acknowledged =
                            AppStateStore.setPrivateConversationRead(conversationID, true)
                    }

                    NotificationManager.ACTION_REPLY_TO_CONVERSATION -> {
                        val reply = RemoteInput.getResultsFromIntent(intent)
                            ?.getCharSequence(NotificationManager.KEY_TEXT_REPLY)
                            ?.toString()
                            ?.trim()
                            ?.takeIf(String::isNotEmpty)
                            ?: return@launch
                        // Until it is on its way. A reply that fails must not look sent.
                        unsentReply = reply
                        // A notification can outlive the process/service that posted it. Promote
                        // the mesh runtime before dispatch so Android keeps the transport alive
                        // after this short-lived receiver finishes.
                        MeshForegroundService.start(context.applicationContext)
                        val mesh = MeshServiceHolder.getUnifiedOrCreate(
                            context.applicationContext
                        )
                        val message = BitchatMessage(
                            id = UUID.randomUUID().toString().uppercase(),
                            // Not our ID, which the chat would then take for the other side's name.
                            sender = myNickname(context),
                            content = reply,
                            timestamp = Date(),
                            isPrivate = true,
                            recipientNickname = intent.getStringExtra(
                                NotificationManager.EXTRA_SENDER_NICKNAME
                            ),
                            senderPeerID = mesh.myPeerID,
                            deliveryStatus = DeliveryStatus.Sending,
                            author = MessageAuthor.Me
                        )
                        val persisted = AppStateStore.addPrivateMessageDurably(
                            peerID = conversationID,
                            msg = message,
                            forceRead = true
                        )
                        isInChat = persisted
                        if (persisted) {
                            val router = MessageRouter.getInstance(context.applicationContext, mesh)
                            val route = router.sendPrivate(
                                content = reply,
                                toPeerID = conversationID,
                                recipientNickname = message.recipientNickname.orEmpty(),
                                messageID = message.id
                            )
                            withTimeoutOrNull(2_000L) {
                                router.awaitPersistenceIdle()
                            }
                            if (route != MessageRouter.RouteResult.DROPPED) unsentReply = null
                            when (route) {
                                MessageRouter.RouteResult.NOSTR ->
                                    AppStateStore.updatePrivateMessageStatus(
                                        message.id,
                                        DeliveryStatus.Sent
                                    )
                                MessageRouter.RouteResult.DROPPED ->
                                    AppStateStore.updatePrivateMessageStatus(
                                        message.id,
                                        DeliveryStatus.Failed("Message could not be sent")
                                    )
                                else -> Unit
                            }
                            // Stays unread after a failure, so that Messages leads to it.
                            acknowledged = unsentReply == null &&
                                AppStateStore.setPrivateConversationRead(conversationID, true)
                        }
                    }
                }
                if (acknowledged) {
                    NotificationManager.acknowledgeConversation(context, conversationID)
                }
            } catch (error: Exception) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.e(TAG, "Notification action failed", error)
            } finally {
                unsentReply?.takeUnless { isWiped() }?.let {
                    // Not in the chat, so it waits in the message field instead.
                    if (!isInChat) {
                        ConversationListPreferences.getInstance(context.applicationContext)
                            .addToDraft(conversationID, it)
                    }
                    NotificationManager.showReplyNotSent(
                        context,
                        conversationID,
                        intent.getStringExtra(NotificationManager.EXTRA_SENDER_NICKNAME),
                        it
                    )
                }
                pendingResult.finish()
            }
        }
    }

    /** The process may have been started by the reply, before anything loaded the nickname. */
    private fun myNickname(context: Context): String {
        if (AppStateStore.nickname.value.isBlank()) {
            AppStateStore.setNickname(DataManager(context.applicationContext).loadNickname())
        }
        return AppStateStore.nickname.value
    }

    private companion object {
        const val TAG = "ConversationNotification"
    }
}
