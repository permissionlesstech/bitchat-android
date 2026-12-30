package com.bitchat.android.chat.command

import com.bitchat.android.R
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.NicknameResolution
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.getPeerNickname
import com.bitchat.android.chat.resolvePeerIDForNickname
import com.bitchat.android.chat.session.launchSend
import com.bitchat.android.features.cashu.CashuTokenDecoder
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.language.AppStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.util.RtlBidiHelper.isolateLtr
import java.util.Date
import kotlinx.coroutines.CoroutineScope

/** Runs the commands that send something: `/msg`, `/pay`, and actions such as `/hug`. */
internal class MessageCommands(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val strings: AppStrings,
    private val replies: CommandReplies,
    private val coroutineScope: CoroutineScope?
) {
    fun handleMessageCommand(
        parts: List<String>,
        meshService: MeshService,
        host: CommandHost?,
        onAccepted: (Boolean) -> Unit
    ) {
        val hasMessage = parts.size > 2
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            when (val resolved = resolvePeerIDForNickname(targetName, meshService.getPeerNicknames())) {
                is NicknameResolution.Unique -> {
                    val peerID = resolved.peerID
                    val success = privateChatManager.startPrivateChat(peerID, meshService)

                    if (success) {
                        val selectedPeer = state.getSelectedPrivateChatPeerValue() ?: peerID
                        // The selected peer routes composer sends, and private chats are only
                        // visible on their destination, so notify the host to open it.
                        state.setPrivateChatSheetPeer(selectedPeer)
                        host?.onOpenPrivateChat(selectedPeer)
                        if (hasMessage) {
                            val messageContent = parts.drop(2).joinToString(" ")
                            val recipientNickname = getPeerNickname(peerID, meshService)
                            sendPrivateMessage(
                                messageContent,
                                peerID,
                                recipientNickname,
                                state.getNicknameValue(),
                                getMyPeerID(meshService),
                                meshService,
                                host,
                                onAccepted
                            )
                            return
                        }
                        replies.reply(strings.get(R.string.cmd_chat_started, targetName))
                    }
                }
                NicknameResolution.Ambiguous -> {
                    replies.reply(strings.get(R.string.cmd_name_ambiguous, targetName))
                }
                NicknameResolution.None -> {
                    replies.reply(strings.get(R.string.group_user_not_found, targetName))
                }
            }
        } else {
            replies.replyUsage("/msg <nickname> [message]")
        }
        onAccepted(!hasMessage)
    }

    fun handleActionCommand(
        parts: List<String>,
        verb: String,
        object_: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: CommandMessageSender,
        host: CommandHost?,
        onAccepted: (Boolean) -> Unit
    ) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            val actionMessage = "* ${state.getNicknameValue() ?: "someone"} $verb $targetName $object_ *"

            // If we're in a geohash location channel, don't add a local echo here.
            // GeohashSession.sendGeohashMessage() will add the local echo with proper metadata.
            val isInLocationChannel = state.selectedLocationChannel.value is ChannelID.Location

            // Send as regular message
            if (state.getSelectedPrivateChatPeerValue() != null) {
                val peerID = state.getSelectedPrivateChatPeerValue()!!
                sendPrivateMessage(
                    actionMessage,
                    peerID,
                    getPeerNickname(peerID, meshService),
                    state.getNicknameValue(),
                    myPeerID,
                    meshService,
                    host,
                    onAccepted
                )
            } else if (isInLocationChannel) {
                // Let the transport layer add the echo; just send it out
                onSendMessage(actionMessage, emptyList(), null, System.currentTimeMillis(), onAccepted)
            } else {
                val sentAt = Date()
                if (!addPublicEcho(actionMessage, myPeerID, sentAt)) {
                    onAccepted(false)
                    return
                }
                onSendMessage(actionMessage, emptyList(), state.getCurrentChannelValue(), sentAt.time, onAccepted)
            }
        } else {
            replies.replyUsage("/${parts[0].removePrefix("/")} <nickname>")
            onAccepted(true)
        }
    }

    fun handlePayCommand(
        command: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: CommandMessageSender,
        host: CommandHost?,
        onAccepted: (Boolean) -> Unit
    ) {
        val args = command.trim().split(Regex("\\s+")).drop(1)
        if (args.isEmpty()) {
            replies.replyUsage("/pay <cashu token> [public]")
            onAccepted(true)
            return
        }

        val publicConfirmed = args.lastOrNull()?.equals("public", ignoreCase = true) == true
        val rawToken = if (publicConfirmed) args.dropLast(1).joinToString(" ") else args.joinToString(" ")
        val token = CashuTokenDecoder.bareToken(rawToken)
        val info = token?.let { CashuTokenDecoder.decode(it, strict = true) }
        if (token == null || info == null) {
            replies.reply(strings.get(R.string.cmd_pay_invalid))
            onAccepted(false)
            return
        }

        val onSent = { accepted: Boolean ->
            if (accepted) addCashuSentMessage(info)
            onAccepted(accepted)
        }
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (selectedPeer != null) {
            sendPrivateMessage(
                token,
                selectedPeer,
                getPeerNickname(selectedPeer, meshService),
                state.getNicknameValue(),
                myPeerID,
                meshService,
                host,
                onSent
            )
        } else if (publicConfirmed) {
            payInPublic(token, myPeerID, onSendMessage, onSent)
        } else {
            replies.reply(strings.get(R.string.cmd_pay_confirm, isolateLtr("/pay <token> public")))
            onAccepted(false)
        }
    }

    private fun payInPublic(
        token: String,
        myPeerID: String,
        onSendMessage: CommandMessageSender,
        onSent: (Boolean) -> Unit
    ) {
        val sentAt = Date()
        val isLocationChannel =
            state.getCurrentChannelValue() == null &&
                state.selectedLocationChannel.value is ChannelID.Location
        // In a location channel the transport adds the echo.
        if (!isLocationChannel && !addPublicEcho(token, myPeerID, sentAt)) {
            onSent(false)
            return
        }
        onSendMessage(token, emptyList(), state.getCurrentChannelValue(), sentAt.time, onSent)
    }

    /** Shows our own message in the channel or on the mesh. False if the channel refuses to send. */
    private fun addPublicEcho(content: String, myPeerID: String, sentAt: Date): Boolean {
        val channel = state.getCurrentChannelValue()
        if (channel != null && channelManager.refuseSendIfPasswordProtected(channel)) return false
        val message = BitchatMessage(
            sender = state.getNicknameValue() ?: myPeerID,
            content = content,
            timestamp = sentAt,
            isRelay = false,
            senderPeerID = myPeerID,
            channel = channel,
            author = MessageAuthor.Me
        )
        if (channel != null) {
            channelManager.addChannelMessage(channel, message, myPeerID)
        } else {
            messageManager.addMessage(message)
        }
        return true
    }

    private fun addCashuSentMessage(info: CashuTokenDecoder.TokenInfo) {
        val amount = info.displayAmount ?: strings.get(R.string.cashu_payment_description)
        replies.reply(strings.get(R.string.cmd_pay_sent, amount))
    }

    private fun getMyPeerID(meshService: MeshService): String {
        return meshService.myPeerID
    }

    private fun sendPrivateMessage(
        content: String,
        peerID: String,
        recipientNickname: String?,
        senderNickname: String?,
        myPeerID: String,
        meshService: MeshService,
        host: CommandHost?,
        onAccepted: (Boolean) -> Unit
    ) {
        if (GroupIds.isGroup(peerID)) {
            if (host != null) host.sendGroupMessage(content, peerID, onAccepted) else onAccepted(false)
            return
        }
        val send: (String, String, String, String) -> Unit =
            { messageContent, peerIdParam, recipientNicknameParam, messageId ->
                sendPrivateMessageVia(
                    meshService,
                    messageContent,
                    peerIdParam,
                    recipientNicknameParam,
                    messageId,
                    host
                )
            }
        val scope = coroutineScope
        if (scope == null) {
            onAccepted(
                privateChatManager.sendPrivateMessage(
                    content,
                    peerID,
                    recipientNickname,
                    senderNickname,
                    myPeerID,
                    send
                )
            )
        } else {
            scope.launchSend(onAccepted) {
                privateChatManager.sendPrivateMessageDurably(
                    content,
                    peerID,
                    recipientNickname,
                    senderNickname,
                    myPeerID,
                    send
                )
            }
        }
    }

    private fun sendPrivateMessageVia(
        meshService: MeshService,
        content: String,
        peerID: String,
        recipientNickname: String,
        messageId: String,
        host: CommandHost?
    ) {
        if (host != null) {
            host.routePrivateMessage(content, peerID, recipientNickname, messageId)
        } else {
            meshService.sendPrivateMessage(content, peerID, recipientNickname, messageId)
        }
    }
}
