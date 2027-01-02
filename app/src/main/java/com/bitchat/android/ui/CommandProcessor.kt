package com.bitchat.android.ui

import com.bitchat.android.R
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.MessageAuthor
import com.bitchat.android.nostr.GeohashConversationRegistry
import com.bitchat.android.ui.session.launchSend
import com.bitchat.android.util.RtlBidiHelper.isolateLtr
import java.util.Date
import kotlinx.coroutines.CoroutineScope

/**
 * Session callbacks required by [CommandProcessor] without coupling it to a ViewModel.
 */
interface CommandHost {
    fun sendGroupMessage(content: String, groupPeerID: String, onAccepted: (Boolean) -> Unit = {})
    fun handleGroupCommand(arguments: List<String>, onResult: (String) -> Unit)
    fun routePrivateMessage(content: String, peerID: String, recipientNickname: String, messageId: String): Boolean
    fun onOpenPrivateChat(peerID: String) {}
    /** Blocks a person under every known identity; returns false if that is not possible. */
    fun blockPerson(peerID: String): Boolean
    /** Lifts every block on a person; returns false if there was none. */
    fun unblockPerson(peerID: String): Boolean
    fun prepareGeohashPrivateChat(pubkeyHex: String): String
    fun ownGeohashPubkeyHex(geohash: String): String?
    fun blockUserInGeohash(targetNickname: String, pubkeyHex: String? = null) {}
    fun groupCommandsMeshOnlyMessage(): String
}

/** Sends a public message a command wrote: its text, mentions, channel, time and result callback. */
typealias CommandMessageSender = (String, List<String>, String?, Long, (Boolean) -> Unit) -> Unit

/**
 * Handles processing of IRC-style commands
 */
class CommandProcessor(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val strings: AppStrings,
    private val coroutineScope: CoroutineScope? = null
) {
    // MARK: - Command Processing

    /**
     * Runs [command]. [onAccepted] gets false if it was to send a message that did not go out, so
     * that what was typed is not lost; the chat then says why. Any other command counts as done.
     */
    fun processCommand(
        command: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: CommandMessageSender,
        host: CommandHost? = null,
        onAccepted: (Boolean) -> Unit = {}
    ): Boolean {
        if (!command.startsWith("/")) return false
        val trimmed = command.trim()
        val cmd = trimmed.split(Regex("\\s+"), limit = 2).first().lowercase()
        val parts = when (cmd) {
            "/m", "/msg" -> trimmed.split(Regex("\\s+"), limit = 3)
            else -> trimmed.split(Regex("\\s+"))
        }
        when (cmd) {
            "/m", "/msg" -> {
                handleMessageCommand(parts, meshService, host, onAccepted)
                return true
            }
            "/pay" -> {
                handlePayCommand(command, meshService, myPeerID, onSendMessage, host, onAccepted)
                return true
            }
            "/hug" -> {
                handleActionCommand(parts, "gives", "a warm hug 🫂", meshService, myPeerID, onSendMessage, host, onAccepted)
                return true
            }
            "/slap" -> {
                handleActionCommand(parts, "slaps", "around a bit with a large trout 🐟", meshService, myPeerID, onSendMessage, host, onAccepted)
                return true
            }
            "/j", "/join" -> handleJoinCommand(parts, myPeerID)
            "/w" -> handleWhoCommand(meshService)
            "/clear" -> handleClearCommand()
            "/pass" -> handlePassCommand(parts, myPeerID)
            "/block", "/ban" -> handleBlockCommand(parts, meshService, host)
            "/unblock" -> handleUnblockCommand(parts, meshService, host)
            "/channels" -> handleChannelsCommand()
            "/group" -> handleGroupCommand(parts, host)
            else -> handleUnknownCommand(cmd)
        }

        onAccepted(true)
        return true
    }

    private fun handleGroupCommand(parts: List<String>, host: CommandHost?) {
        if (host == null) {
            addCommandOutput(strings.get(R.string.group_still_loading))
            return
        }
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (state.selectedLocationChannel.value is ChannelID.Location ||
            selectedPeer?.startsWith("nostr_") == true ||
            selectedPeer?.startsWith("nostr:") == true
        ) {
            addCommandOutput(host.groupCommandsMeshOnlyMessage())
            return
        }
        host.handleGroupCommand(
            parts.drop(1).filter(String::isNotBlank),
            onResult = ::addCommandOutput
        )
    }

    private fun addCommandOutput(message: String) {
        val destination = state.getSelectedPrivateChatPeerValue()
        if (destination != null) {
            messageManager.addPrivateMessage(
                destination,
                BitchatMessage.appNotice(
                    content = message,
                    isPrivate = true
                )
            )
        } else {
            messageManager.addSystemMessage(message)
        }
    }
    
    private fun handleJoinCommand(parts: List<String>, myPeerID: String) {
        if (parts.size > 1) {
            val channelName = parts[1]
            val channel = if (channelName.startsWith("#")) channelName else "#$channelName"
            val password = if (parts.size > 2) parts[2] else null
            val success = channelManager.joinChannel(channel, password, myPeerID)
            if (success) {
                reply(strings.get(R.string.cmd_joined_channel, isolateLtr(channel)))
            }
        } else {
            reply(usage("/join <channel> [password]"))
        }
    }
    
    private fun activeGeohashScope(): String? {
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (selectedPeer != null) {
            return GeohashConversationRegistry.get(selectedPeer)
        }
        if (state.getCurrentChannelValue() != null) return null
        return (state.selectedLocationChannel.value as? ChannelID.Location)?.channel?.geohash
    }

    private fun handleMessageCommand(
        parts: List<String>,
        meshService: MeshService,
        host: CommandHost?,
        onAccepted: (Boolean) -> Unit
    ) {
        val hasMessage = parts.size > 2
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            val activeGeohash = activeGeohashScope()
            val geohashNicknames = if (activeGeohash != null) {
                val selectedGeohash =
                    (state.selectedLocationChannel.value as? ChannelID.Location)?.channel?.geohash
                if (selectedGeohash.equals(activeGeohash, ignoreCase = true)) {
                    val ownPubkey = host?.ownGeohashPubkeyHex(activeGeohash)
                    state.geohashPeople.value
                        .asSequence()
                        .filterNot { person ->
                            (ownPubkey != null && person.id.equals(ownPubkey, ignoreCase = true)) ||
                                privateChatManager.isPeerBlocked(person.id)
                        }
                        .associate { it.id to it.displayName }
                } else {
                    emptyMap()
                }
            } else {
                null
            }
            val resolved = if (geohashNicknames != null) {
                resolvePeerIDForNickname(targetName, geohashNicknames) { pubkey ->
                    "#${pubkey.takeLast(4)}"
                }
            } else {
                resolvePeerIDForNickname(targetName, meshService.getPeerNicknames())
            }
            when (resolved) {
                is NicknameResolution.Unique -> {
                    val peerID = if (geohashNicknames != null) {
                        host?.prepareGeohashPrivateChat(resolved.peerID) ?: run {
                            onAccepted(!hasMessage)
                            return
                        }
                    } else {
                        resolved.peerID
                    }
                    val success = privateChatManager.startPrivateChat(peerID, meshService)

                    if (success) {
                        val selectedPeer = state.getSelectedPrivateChatPeerValue() ?: peerID
                        // The selected peer routes composer sends, and private chats are only
                        // visible on their destination, so notify the host to open it.
                        state.setPrivateChatSheetPeer(selectedPeer)
                        host?.onOpenPrivateChat(selectedPeer)
                        if (hasMessage) {
                            val messageContent = parts.drop(2).joinToString(" ")
                            val recipientNickname = if (geohashNicknames != null) {
                                geohashNicknames.getValue(resolved.peerID)
                            } else {
                                getPeerNickname(peerID, meshService)
                            }
                            sendPrivateMessage(
                                messageContent,
                                selectedPeer,
                                recipientNickname,
                                state.getNicknameValue(),
                                getMyPeerID(meshService),
                                meshService,
                                host,
                                onAccepted
                            )
                            return
                        }
                        reply(strings.get(R.string.cmd_chat_started, targetName))
                    }
                }
                NicknameResolution.Ambiguous -> {
                    reply(strings.get(R.string.cmd_name_ambiguous, targetName))
                }
                NicknameResolution.None -> {
                    reply(strings.get(R.string.group_user_not_found, targetName))
                }
            }
        } else {
            reply(usage("/msg <nickname> [message]"))
        }
        onAccepted(!hasMessage)
    }

    private fun handleWhoCommand(meshService: MeshService) {
        // Channel-aware who command (matches iOS behavior)
        val peerList = when (state.selectedLocationChannel.value) {
            is com.bitchat.android.geohash.ChannelID.Mesh,
            null -> {
                val connectedPeers = state.getConnectedPeersValue()
                connectedPeers.joinToString(", ") { peerID -> getPeerNickname(peerID, meshService) }
            }

            is com.bitchat.android.geohash.ChannelID.Location -> {
                val geohashPeople = state.geohashPeople.value
                val currentNickname = state.getNicknameValue()

                geohashPeople.mapNotNull { person ->
                    val displayName = person.displayName
                    if (displayName.startsWith("${currentNickname}#")) {
                        null
                    } else {
                        displayName
                    }
                }.joinToString(", ")
            }
        }

        reply(
            if (peerList.isEmpty()) strings.get(R.string.cmd_who_nobody) else strings.get(R.string.cmd_who, peerList)
        )
    }
    
    private fun handleClearCommand() {
        val peer = state.getSelectedPrivateChatPeerValue()
        val location = state.selectedLocationChannel.value
        val channel = state.getCurrentChannelValue()
        when {
            peer != null -> {
                messageManager.clearPrivateMessages(peer)
                runCatching {
                    com.bitchat.android.services.MessageRouter.tryGetInstance()?.cancelOutboxFor(peer)
                }
                // Clearing history keeps the conversation open for subsequent messages.
                state.setSelectedPrivateChatPeer(peer)
            }
            // Match ChatScreen: a named mesh channel is visible before a geohash selection.
            channel != null -> messageManager.clearChannelMessages(channel)
            location is com.bitchat.android.geohash.ChannelID.Location ->
                messageManager.clearChannelMessages("geo:${location.channel.geohash}")
            else -> {
                // Clear main mesh timeline and wipe cached public mesh gossip history.
                messageManager.clearMeshTimeline()
                runCatching {
                    com.bitchat.android.service.MeshServiceHolder.sharedGossipSyncManager
                        ?.removeAllPublicMessages()
                }
            }
        }
    }

    private fun handlePassCommand(parts: List<String>, peerID: String) {
        val currentChannel = state.getCurrentChannelValue()

        if (currentChannel == null) {
            reply(strings.get(R.string.cmd_pass_no_channel))
            return
        }

        if (parts.size == 2){
            if(!channelManager.isChannelCreator(channel = currentChannel, peerID = peerID)){
                reply(strings.get(R.string.cmd_pass_not_creator))
                return
            }
            val newPassword = parts[1]
            channelManager.setChannelPassword(currentChannel, newPassword)
            reply(strings.get(R.string.cmd_pass_changed, isolateLtr(currentChannel)))
        }
        else{
            reply(usage("/pass <password>"))
        }
    }
    
    private fun handleBlockCommand(parts: List<String>, meshService: MeshService, host: CommandHost?) {
        val targetName = parts.drop(1).joinToString(" ").trim().removePrefix("@").takeIf { it.isNotEmpty() }
        if (!targetName.isNullOrEmpty()) {
            if (state.selectedLocationChannel.value is com.bitchat.android.geohash.ChannelID.Location &&
                state.getSelectedPrivateChatPeerValue() == null &&
                state.getCurrentChannelValue() == null
            ) {
                host?.blockUserInGeohash(targetName)
                return
            }
            if (host != null) {
                privateChatManager.blockPeerByNickname(targetName, meshService, host::blockPerson)
            }
        } else {
            // List blocked users
            val blockedInfo = privateChatManager.listBlockedUsers()
            reply(blockedInfo)
        }
    }
    
    private fun handleUnblockCommand(parts: List<String>, meshService: MeshService, host: CommandHost?) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            if (host != null) {
                privateChatManager.unblockPeerByNickname(targetName, meshService, host::unblockPerson)
            }
        } else {
            reply(usage("/unblock <nickname>"))
        }
    }
    
    private fun handleActionCommand(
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
            val isInLocationChannel = state.selectedLocationChannel.value is com.bitchat.android.geohash.ChannelID.Location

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
                state.getCurrentChannelValue()?.let { channel ->
                    if (channelManager.refuseSendIfPasswordProtected(channel)) {
                        onAccepted(false)
                        return
                    }
                }
                val message = BitchatMessage(
                    sender = state.getNicknameValue() ?: myPeerID,
                    content = actionMessage,
                    timestamp = Date(),
                    isRelay = false,
                    senderPeerID = myPeerID,
                    channel = state.getCurrentChannelValue(),
                    author = MessageAuthor.Me
                )
                
                if (state.getCurrentChannelValue() != null) {
                    channelManager.addChannelMessage(state.getCurrentChannelValue()!!, message, myPeerID)
                    onSendMessage(actionMessage, emptyList(), state.getCurrentChannelValue(), message.timestamp.time, onAccepted)
                } else {
                    messageManager.addMessage(message)
                    onSendMessage(actionMessage, emptyList(), null, message.timestamp.time, onAccepted)
                }
            }
        } else {
            reply(usage("/${parts[0].removePrefix("/")} <nickname>"))
            onAccepted(true)
        }
    }
    
    private fun handleChannelsCommand() {
        val allChannels = channelManager.getJoinedChannelsList()
        val channelList = if (allChannels.isEmpty()) {
            strings.get(R.string.cmd_no_channels)
        } else {
            strings.get(R.string.cmd_channels, allChannels.joinToString(", ", transform = ::isolateLtr))
        }
        
        reply(channelList)
    }

    private fun handlePayCommand(
        command: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: CommandMessageSender,
        host: CommandHost?,
        onAccepted: (Boolean) -> Unit
    ) {
        val args = command.trim().split(Regex("\\s+")).drop(1)
        if (args.isEmpty()) {
            reply(usage("/pay <cashu token> [public]"))
            onAccepted(true)
            return
        }

        val publicConfirmed = args.lastOrNull()?.equals("public", ignoreCase = true) == true
        val rawToken = if (publicConfirmed) args.dropLast(1).joinToString(" ") else args.joinToString(" ")
        val token = CashuTokenDecoder.bareToken(rawToken)
        val info = token?.let { CashuTokenDecoder.decode(it, strict = true) }
        if (token == null || info == null) {
            reply(strings.get(R.string.cmd_pay_invalid))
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
        } else {
            if (!publicConfirmed) {
                reply(strings.get(R.string.cmd_pay_confirm, isolateLtr("/pay <token> public")))
                onAccepted(false)
                return
            }
            val sentAt = Date()
            val isLocationChannel =
                state.getCurrentChannelValue() == null &&
                    state.selectedLocationChannel.value is com.bitchat.android.geohash.ChannelID.Location
            if (!isLocationChannel) {
                state.getCurrentChannelValue()?.let { channel ->
                    if (channelManager.refuseSendIfPasswordProtected(channel)) {
                        onAccepted(false)
                        return
                    }
                }
                val message = BitchatMessage(
                    sender = state.getNicknameValue() ?: myPeerID,
                    content = token,
                    timestamp = sentAt,
                    isRelay = false,
                    senderPeerID = myPeerID,
                    channel = state.getCurrentChannelValue(),
                    author = MessageAuthor.Me
                )
                val channel = state.getCurrentChannelValue()
                if (channel != null) channelManager.addChannelMessage(channel, message, myPeerID)
                else messageManager.addMessage(message)
            }
            onSendMessage(token, emptyList(), state.getCurrentChannelValue(), sentAt.time, onSent)
        }
    }

    private fun addCashuSentMessage(info: CashuTokenDecoder.TokenInfo) {
        val amount = info.displayAmount ?: strings.get(R.string.cashu_payment_description)
        reply(strings.get(R.string.cmd_pay_sent, amount))
    }

    private fun reply(text: String) = messageManager.addSystemMessageToActiveTimeline(text)

    /** What to type stays as it is in every language; only the word before it changes. */
    private fun usage(syntax: String): String = strings.get(R.string.cmd_usage, isolateLtr(syntax))
    
    private fun handleUnknownCommand(cmd: String) {
        reply(strings.get(R.string.cmd_unknown, isolateLtr(cmd)))
    }
    
    // MARK: - Utility Functions
    
    private fun getPeerIDForNickname(nickname: String, meshService: MeshService): String? {
        return uniquePeerIDForNickname(nickname, meshService.getPeerNicknames())
    }
    
    private fun getPeerNickname(peerID: String, meshService: MeshService): String {
        val dmGeohash = GeohashConversationRegistry.get(peerID)
        if (dmGeohash != null) {
            val selectedGeohash =
                (state.selectedLocationChannel.value as? ChannelID.Location)?.channel?.geohash
            if (selectedGeohash.equals(dmGeohash, ignoreCase = true)) {
                val geohashNickname = state.geohashPeople.value
                    .firstOrNull { "nostr_${it.id.take(16)}".equals(peerID, ignoreCase = true) }
                    ?.displayName
                if (geohashNickname != null) return geohashNickname
            }
        }
        return meshService.getPeerNicknames()[peerID]
            ?: peerID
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
        var routeAccepted = true
        val send: (String, String, String, String) -> Unit =
            { messageContent, peerIdParam, recipientNicknameParam, messageId ->
                routeAccepted = sendPrivateMessageVia(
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
            val sent = privateChatManager.sendPrivateMessage(
                content,
                peerID,
                recipientNickname,
                senderNickname,
                myPeerID,
                send
            )
            onAccepted(sent && routeAccepted)
        } else {
            scope.launchSend(onAccepted) {
                val sent = privateChatManager.sendPrivateMessageDurably(
                    content,
                    peerID,
                    recipientNickname,
                    senderNickname,
                    myPeerID,
                    send
                )
                sent && routeAccepted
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
    ): Boolean {
        return if (host != null) {
            host.routePrivateMessage(content, peerID, recipientNickname, messageId)
        } else {
            meshService.sendPrivateMessage(content, peerID, recipientNickname, messageId)
            true
        }
    }
}
