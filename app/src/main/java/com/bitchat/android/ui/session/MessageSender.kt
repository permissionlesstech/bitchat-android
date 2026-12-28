package com.bitchat.android.ui.session

import com.bitchat.android.groups.CrewCheckInStatus
import com.bitchat.android.ui.MediaSendingManager
import com.bitchat.android.model.BitchatMessageType
import com.bitchat.android.model.MessageAuthor
import android.app.Application
import com.bitchat.android.R
import com.bitchat.android.favorites.FavoritesPersistenceService
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.MessageReactionCodec
import com.bitchat.android.model.PrivateMessagePacket
import com.bitchat.android.model.ReactionTargets
import com.bitchat.android.model.ReplyTarget
import com.bitchat.android.nostr.AccountNostrConversations
import com.bitchat.android.nostr.GeohashAliasRegistry
import com.bitchat.android.nostr.NostrPeerInteropStore
import com.bitchat.android.services.ContactDirectory
import com.bitchat.android.services.ConversationAliasResolver
import com.bitchat.android.services.ConversationListPreferences
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.ui.ChannelManager
import com.bitchat.android.ui.ChatState
import com.bitchat.android.ui.CommandHost
import com.bitchat.android.ui.CommandProcessor
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.TimelineDrafts
import com.bitchat.android.ui.appStrings
import com.bitchat.android.ui.reactions.ReactionSendPacer
import com.bitchat.android.ui.replies.ComposerReplies
import com.bitchat.android.ui.replies.privateComposerKey
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Date
import javax.inject.Inject

/** The public conversation a message is meant for: a [channel], a place, or everyone nearby. */
data class PublicTimeline(val channel: String?, val location: ChannelID?)

/**
 * Coordinates sending public, channel, geohash, private, and group messages, IRC commands,
 * quoted replies, and paced emoji reactions.
 *
 * Pressing Send takes the text out of its composer, so that it can neither be sent twice nor be
 * mixed up with what is typed next. From then on the message is held here. Every send reports once
 * whether it was accepted; if not, the text returns to its draft and a notice says why.
 */
@ActivityRetainedScoped
class MessageSender @Inject constructor(
    private val application: Application,
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val commandProcessor: CommandProcessor,
    private val geohashSession: GeohashSession,
    private val groupChatSession: GroupChatSession,
    private val privateChatSession: PrivateChatSession,
    private val contactFavorites: ContactFavorites,
    private val mediaSendingManager: MediaSendingManager,
    private val conversationListPreferences: ConversationListPreferences,
    private val meshAccess: MeshAccess,
    private val sessionScope: ChatSessionScope
) : CommandHost {

    private val reactionPacer = ReactionSendPacer(sessionScope.scope)
    private val composerReplies = ComposerReplies()

    /** What is typed in the public timelines and not sent yet. */
    internal val timelineDrafts = TimelineDrafts()

    private var isWiped = false

    /** Text that waited for its photo can still arrive here after the session. */
    private val hasEnded get() = isWiped || !sessionScope.scope.isActive

    val replyTargets: StateFlow<Map<String, ReplyTarget>> = composerReplies.targets

    fun startReply(composer: String, target: ReplyTarget) {
        composerReplies.set(composer, target)
    }

    fun cancelReply(composer: String) {
        composerReplies.cancel(composer)
    }

    /** Ends the reply in [composer] when Send is pressed and returns what it quotes. */
    fun takeReply(composer: String): ReplyTarget? = composerReplies.take(composer)

    /** Forgets everything that is typed. Text still on its way out does not come back either. */
    fun clearForPanic() {
        isWiped = true
        composerReplies.clearAll()
        timelineDrafts.clear()
    }

    /**
     * Passes the result of a message from [composer] on to [onAccepted]. What was refused goes back
     * to the chat it was typed in, which may not be on screen any more.
     */
    private fun returningIfRefused(
        composer: String,
        reply: ReplyTarget?,
        onAccepted: (Boolean) -> Unit,
        putBackText: () -> Unit
    ): (Boolean) -> Unit = { accepted ->
        if (!accepted && !isWiped) {
            putBackText()
            if (reply != null) composerReplies.putBack(composer, reply)
        }
        onAccepted(accepted)
    }

    private fun explainRefusal() {
        messageManager.addSystemMessageToActiveTimeline(
            application.appStrings().get(R.string.media_not_sent)
        )
    }

    override fun sendGroupMessage(
        content: String,
        groupPeerID: String,
        onAccepted: (Boolean) -> Unit
    ) {
        groupChatSession.sendGroupMessage(content, groupPeerID, onAccepted)
    }

    override fun handleGroupCommand(arguments: List<String>, onResult: (String) -> Unit) {
        groupChatSession.handleGroupCommand(
            arguments = arguments,
            onOpenGroup = privateChatSession::openGroup,
            onResult = onResult
        )
    }

    override fun handlePlayCommand(
        gameSlug: String,
        targetPeerID: String?,
        targetNickname: String?,
        onResult: (String) -> Unit
    ) {
        val games = com.bitchat.android.games.MeshGamesRuntime.getInstance(application)
        if (targetPeerID != null) {
            val result = games.challengePeer(
                peerID = targetPeerID,
                peerNickname = targetNickname ?: targetPeerID.take(8),
                slug = gameSlug
            )
            result.fold(
                onSuccess = { match ->
                    onResult("Sent ${match.gameName} (${match.mode.displayLabel}) challenge to ${targetNickname ?: targetPeerID.take(8)}. Open Games to play.")
                },
                onFailure = { err ->
                    onResult("Could not challenge: ${err.message ?: "unknown error"}")
                }
            )
        } else {
            val installed = games.installedGames.value.firstOrNull { it.pkg.manifest.slug == gameSlug }
            val localMode = installed?.pkg?.manifest?.modes?.firstOrNull { !it.isMpm }
            if (localMode == null) {
                onResult("Specify a nearby peer to play $gameSlug over Bluetooth mesh: /play $gameSlug @peer")
                return
            }
            games.startLocalMatch(gameSlug, localMode).fold(
                onSuccess = { match ->
                    onResult("Started ${match.gameName} (${localMode.displayLabel}). Open Games to play.")
                },
                onFailure = { err ->
                    onResult("Could not start $gameSlug: ${err.message ?: "unknown error"}")
                }
            )
        }
    }

    override fun routePrivateMessage(
        content: String,
        peerID: String,
        recipientNickname: String,
        messageId: String
    ) {
        val route = MessageRouter
            .getInstance(application, meshAccess.unified)
            .sendPrivate(content, peerID, recipientNickname, messageId)
        when (route) {
            MessageRouter.RouteResult.NOSTR ->
                messageManager.updateMessageDeliveryStatus(messageId, DeliveryStatus.Sent)
            MessageRouter.RouteResult.DROPPED ->
                messageManager.updateMessageDeliveryStatus(
                    messageId,
                    SEND_FAILED
                )
            else -> Unit
        }
    }

    override fun onOpenPrivateChat(peerID: String) {
        privateChatSession.showSheet(peerID)
    }

    override fun blockPerson(peerID: String): Boolean = privateChatSession.blockPerson(peerID)

    override fun unblockPerson(peerID: String): Boolean = privateChatSession.unblockPerson(peerID)

    override fun blockUserInGeohash(targetNickname: String, pubkeyHex: String?) {
        geohashSession.blockUserInGeohash(targetNickname, pubkeyHex)
    }

    override fun groupCommandsMeshOnlyMessage(): String =
        application.getString(R.string.group_commands_mesh_only)

    fun sendMessage(
        content: String,
        onAccepted: (Boolean) -> Unit = {}
    ) {
        if (content.isEmpty()) {
            onAccepted(false)
            return
        }

        if (content.startsWith("/")) {
            val mesh = meshAccess.unified
            val selectedLocationForCommand = state.selectedLocationChannel.value
            commandProcessor.processCommand(
                command = content,
                meshService = mesh,
                myPeerID = mesh.myPeerID,
                onSendMessage = { messageContent, mentions, channel, timestampMs, onSent ->
                    if (channel == null && selectedLocationForCommand is ChannelID.Location) {
                        geohashSession.sendGeohashMessage(
                            messageContent,
                            selectedLocationForCommand.channel,
                            mesh.myPeerID,
                            state.getNicknameValue(),
                            onSent
                        )
                    } else if (channel != null && channelManager.refuseSendIfPasswordProtected(channel)) {
                        // Refused with a visible notice; never falls back to plaintext.
                        onSent(false)
                    } else {
                        mesh.sendMessage(messageContent, mentions, channel, timestampMs)
                        onSent(true)
                    }
                },
                host = this,
                onAccepted = onAccepted
            )
            return
        }

        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (selectedPeer != null) {
            sendPrivateConversationMessage(selectedPeer, content, onAccepted)
        } else {
            sendPublicTimelineMessage(content, onAccepted = onAccepted)
        }
    }

    /** The public timeline on screen, also while a private chat covers it. */
    fun currentPublicTimeline(): PublicTimeline =
        PublicTimeline(state.getCurrentChannelValue(), state.selectedLocationChannel.value)

    /** Sends [content] to [timeline]. [onAccepted] gets false when it was refused. */
    fun sendPublicTimelineMessage(
        content: String,
        timeline: PublicTimeline = currentPublicTimeline(),
        onAccepted: (Boolean) -> Unit = {}
    ) {
        val mesh = meshAccess.unified
        val currentChannelValue = timeline.channel
        val selectedLocationChannel = timeline.location
        if (currentChannelValue == null && selectedLocationChannel is ChannelID.Location) {
            geohashSession.sendGeohashMessage(
                content,
                selectedLocationChannel.channel,
                mesh.myPeerID,
                state.getNicknameValue(),
                onAccepted
            )
            return
        }

        val mentions = messageManager.parseMentions(
            content,
            mesh.getPeerNicknames().values.toSet(),
            state.getNicknameValue()
        )
        if (currentChannelValue != null &&
            channelManager.refuseSendIfPasswordProtected(currentChannelValue)
        ) {
            onAccepted(false)
            return
        }

        val message = BitchatMessage(
            sender = state.getNicknameValue() ?: mesh.myPeerID,
            content = content,
            timestamp = Date(),
            isRelay = false,
            senderPeerID = mesh.myPeerID,
            mentions = if (mentions.isNotEmpty()) mentions else null,
            channel = currentChannelValue,
            author = MessageAuthor.Me
        )

        if (currentChannelValue != null) {
            channelManager.addChannelMessage(currentChannelValue, message, mesh.myPeerID)
        } else {
            messageManager.addMessage(message)
        }
        mesh.sendMessage(content, mentions, currentChannelValue, message.timestamp.time)
        onAccepted(true)
    }

    /**
     * Sends [text] taken out of the timeline [composer], quoting the message in [reply]. If it is
     * refused, both return there. It always goes to the public timeline, also
     * while a private chat that was just left is still selected. The same is true for commands.
     *
     * [timeline] is where the text belongs. Pass the one that was on screen when Send was pressed
     * if the message has to wait for something, such as its photo, and take the [reply] then too.
     */
    fun sendComposerMessage(
        composer: String,
        text: String,
        timeline: PublicTimeline? = null,
        reply: ReplyTarget? = takeReply(composer),
        onAccepted: (Boolean) -> Unit = {}
    ) {
        val payload = ComposerReplies.payload(reply, text)
        val onResult = returningIfRefused(composer, reply, onAccepted) {
            timelineDrafts.putBack(composer, text)
        }
        when {
            payload.isEmpty() || hasEnded -> onResult(false)
            // A command acts on the conversation on screen, so it does not follow one that was left.
            payload.startsWith("/") -> {
                val hasLeft = timeline != null &&
                    (timeline != currentPublicTimeline() || state.getSelectedPrivateChatPeerValue() != null)
                if (hasLeft) {
                    explainRefusal()
                    return onResult(false)
                }
                // Commands act on the selected private chat: `/clear` would delete the one just left.
                privateChatManager.endPrivateChat()
                sendMessage(payload, onResult)
            }
            else -> sendPublicTimelineMessage(payload, timeline ?: currentPublicTimeline(), onResult)
        }
    }

    /** Like [sendComposerMessage], for the private chat composer for [sheetPeerID]. */
    fun sendPrivateChatSheetComposerMessage(
        sheetPeerID: String,
        text: String,
        reply: ReplyTarget? = takeReply(privateComposerKey(sheetPeerID)),
        onAccepted: (Boolean) -> Unit = {}
    ) {
        val onResult = returningIfRefused(privateComposerKey(sheetPeerID), reply, onAccepted) {
            conversationListPreferences.returnToDraft(sheetPeerID, text)
        }
        if (hasEnded) return onResult(false)
        val limit = if (GroupIds.isGroup(sheetPeerID)) null
        else PrivateMessagePacket.MAX_PLAIN_CONTENT_BYTES
        sendPrivateChatSheetMessage(sheetPeerID, ComposerReplies.payload(reply, text, limit), onResult)
    }

    fun toggleReaction(
        message: BitchatMessage,
        emoji: String,
        conversationPeerID: String? = null
    ) {
        val targetID = ReactionTargets.targetID(message) ?: return
        if (message.isPrivate != (conversationPeerID != null)) return
        // Plain NIP-17 clients have no BitChat reactions; they would see the encoded text.
        if (conversationPeerID != null &&
            AccountNostrConversations.isStandardNip17Plaintext(conversationPeerID)
        ) return
        val payload = MessageReactionCodec.encode(emoji, targetID)
        if (MessageReactionCodec.parse(payload) == null) return

        reactionPacer.submit(payload) {
            if (conversationPeerID != null) {
                sendPrivateChatSheetMessage(conversationPeerID, payload)
            } else {
                sendPublicTimelineMessage(payload)
            }
        }
    }

    /**
     * Sends text typed into the private-chat composer for [sheetPeerID].
     * Never falls through to the public timeline or a different selected conversation.
     */
    fun sendPrivateChatSheetMessage(
        sheetPeerID: String,
        content: String,
        onAccepted: (Boolean) -> Unit = {}
    ) {
        if (content.isEmpty()) {
            onAccepted(false)
            return
        }

        if (content.startsWith("/")) {
            val selectedPeer = state.getSelectedPrivateChatPeerValue()
            if (selectedPeer != null && privateChatSession.isSameConversation(selectedPeer, sheetPeerID)) {
                sendMessage(content, onAccepted)
            } else {
                // A command acts on the selected chat, and this one could not be selected.
                messageManager.addPrivateMessageNoUnread(
                    sheetPeerID,
                    BitchatMessage.appNotice(
                        content = application.appStrings().get(R.string.media_not_sent),
                        isPrivate = true
                    )
                )
                onAccepted(false)
            }
            return
        }

        val blocked = privateChatManager.isPeerBlocked(sheetPeerID)
        sendPrivateConversationMessage(sheetPeerID, content) { accepted ->
            onAccepted(accepted)
            if (blocked && !accepted) {
                privateChatSession.closeIfShowing(sheetPeerID)
            }
        }
    }

    /**
     * Sends a private message that failed once more, in place: it keeps its ID, so a recipient who
     * did get it the first time will not see it twice. See [MediaSendingManager.retryFailed] for
     * media.
     *
     * [message] is what the screen showed. Nothing is sent if it has arrived since, or is already
     * being sent again. A Crew Mode check-in is refused: sent as text it would lose its signed
     * status and position, so an SOS would alert nobody.
     */
    fun retryFailedMessage(message: BitchatMessage, conversationPeerID: String) {
        if (!message.isPrivate) return
        if (isCrewCheckIn(message, conversationPeerID)) return
        if (message.type != BitchatMessageType.Message) {
            mediaSendingManager.retryFailed(message, conversationPeerID)
            return
        }
        if (!messageManager.claimFailedPrivateMessage(message.id)) return
        sessionScope.scope.launch {
            if (GroupIds.isGroup(conversationPeerID)) {
                if (!groupChatSession.resend(message, conversationPeerID)) {
                    messageManager.updateMessageDeliveryStatus(message.id, SEND_FAILED)
                }
            } else {
                routePrivateMessage(
                    content = message.content,
                    peerID = ContactDirectory.canonicalConversationId(conversationPeerID),
                    recipientNickname = message.recipientNickname.orEmpty(),
                    messageId = message.id
                )
            }
        }
    }

    private fun sendPrivateConversationMessage(
        targetPeerID: String,
        content: String,
        onAccepted: (Boolean) -> Unit
    ) {
        if (GroupIds.isGroup(targetPeerID)) {
            groupChatSession.sendGroupMessage(content, targetPeerID, onAccepted)
            return
        }
        val mesh = meshAccess.unified
        val destination = ContactDirectory.canonicalConversationId(
            ConversationAliasResolver.resolveCanonicalPeerID(
                selectedPeerID = targetPeerID,
                connectedPeers = state.getConnectedPeersValue(),
                meshNoiseKeyForPeer = { pid -> mesh.getPeerInfo(pid)?.noisePublicKey },
                nostrPubHexForAlias = { alias ->
                    NostrPeerInteropStore.shared.accountDmPubkey(alias)
                        ?: GeohashAliasRegistry.get(alias)
                },
                findNoiseKeyForNostr = { key ->
                    FavoritesPersistenceService.shared.findNoiseKey(key)
                }
            )
        )
        if (
            destination != state.getSelectedPrivateChatPeerValue() &&
            !privateChatManager.isPeerBlocked(destination)
        ) {
            privateChatManager.startPrivateChat(destination, mesh)
            if (state.getPrivateChatSheetPeerValue() != null) {
                privateChatSession.showSheet(destination)
            }
        }

        val recipientNickname = contactFavorites.nicknameForPeer(destination)
        sessionScope.scope.launchSend(onAccepted) {
            privateChatManager.sendPrivateMessageDurably(
                content,
                destination,
                recipientNickname,
                state.getNicknameValue(),
                mesh.myPeerID
            ) { messageContent, peerID, recipientNicknameParam, messageId ->
                val router = MessageRouter.getInstance(application, mesh)
                val route = router.sendPrivate(
                    messageContent,
                    peerID,
                    recipientNicknameParam,
                    messageId
                )
                when (route) {
                    MessageRouter.RouteResult.NOSTR ->
                        messageManager.updateMessageDeliveryStatus(messageId, DeliveryStatus.Sent)
                    MessageRouter.RouteResult.DROPPED ->
                        messageManager.updateMessageDeliveryStatus(
                            messageId,
                            SEND_FAILED
                        )
                    else -> Unit
                }
            }
        }
    }

    companion object {
        /** Whether [message] is a check-in to a group, which only Crew Radar can send again. */
        internal fun isCrewCheckIn(message: BitchatMessage, conversationPeerID: String): Boolean =
            message.type == BitchatMessageType.Message && GroupIds.isGroup(conversationPeerID) &&
                CrewCheckInStatus.ofFallbackText(message.content) != null

        private val SEND_FAILED = DeliveryStatus.Failed("Message could not be sent")
    }
}
