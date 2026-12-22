package com.bitchat.android.ui

import com.bitchat.android.R
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.nostr.GeohashConversationRegistry
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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

/**
 * Handles processing of IRC-style commands
 */
class CommandProcessor(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val coroutineScope: CoroutineScope? = null
) {
    
    private val commands = listOf(
        CommandSuggestion("/clear", description = R.string.command_clear, nextStep = R.string.command_clear_next),
        CommandSuggestion("/hug", description = R.string.command_hug, nextStep = R.string.command_name_next),
        CommandSuggestion(
            "/j", listOf("/join"),
            description = R.string.command_join, nextStep = R.string.command_join_next
        ),
        CommandSuggestion("/pay", description = R.string.command_pay, nextStep = R.string.command_pay_next),
        CommandSuggestion("/slap", description = R.string.command_slap, nextStep = R.string.command_name_next),
        CommandSuggestion("/unblock", description = R.string.command_unblock, nextStep = R.string.command_name_next),
        CommandSuggestion(
            "/block", listOf("/ban"),
            description = R.string.command_block, nextStep = R.string.command_name_next, isListed = false
        ),
        CommandSuggestion(
            "/channels",
            description = R.string.command_channels, nextStep = R.string.command_channels_next, isListed = false
        ),
        CommandSuggestion(
            "/group",
            description = R.string.command_group, nextStep = R.string.command_group_next, isListed = false
        ),
        CommandSuggestion(
            "/m", listOf("/msg"),
            description = R.string.command_message, nextStep = R.string.command_message_next, isListed = false
        ),
        CommandSuggestion(
            "/w",
            description = R.string.command_who, nextStep = R.string.command_who_next, isListed = false
        )
    )

    /** Only inside a channel. */
    private val passwordCommand = CommandSuggestion(
        "/pass", description = R.string.command_pass, nextStep = R.string.command_pass_next
    )

    // MARK: - Command Processing
    
    fun processCommand(
        command: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: (String, List<String>, String?, Long) -> Unit,
        host: CommandHost? = null
    ): Boolean {
        if (!command.startsWith("/")) return false
        val trimmed = command.trim()
        val cmd = trimmed.split(Regex("\\s+"), limit = 2).first().lowercase()
        val parts = when (cmd) {
            "/m", "/msg" -> trimmed.split(Regex("\\s+"), limit = 3)
            else -> trimmed.split(Regex("\\s+"))
        }
        when (cmd) {
            "/j", "/join" -> handleJoinCommand(parts, myPeerID)
            "/m", "/msg" -> handleMessageCommand(parts, meshService, host)
            "/pay" -> handlePayCommand(command, meshService, myPeerID, onSendMessage, host)
            "/w" -> handleWhoCommand(meshService)
            "/clear" -> handleClearCommand()
            "/pass" -> handlePassCommand(parts, myPeerID)
            "/block", "/ban" -> handleBlockCommand(parts, meshService, host)
            "/unblock" -> handleUnblockCommand(parts, meshService, host)
            "/hug" -> handleActionCommand(parts, "gives", "a warm hug 🫂", meshService, myPeerID, onSendMessage, host)
            "/slap" -> handleActionCommand(parts, "slaps", "around a bit with a large trout 🐟", meshService, myPeerID, onSendMessage, host)
            "/channels" -> handleChannelsCommand()
            "/group" -> handleGroupCommand(parts, host)
            else -> handleUnknownCommand(cmd)
        }

        return true
    }

    private fun handleGroupCommand(parts: List<String>, host: CommandHost?) {
        if (host == null) {
            addCommandOutput("private groups are unavailable")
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
                BitchatMessage(
                    sender = "system",
                    content = message,
                    timestamp = Date(),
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
                val systemMessage = BitchatMessage(
                    sender = "system",
                    content = "joined channel $channel",
                    timestamp = Date(),
                    isRelay = false
                )
                messageManager.addCommandReply(systemMessage)
            }
        } else {
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "usage: /join <channel> [password]",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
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

    private fun handleMessageCommand(parts: List<String>, meshService: MeshService, host: CommandHost?) {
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
                        host?.prepareGeohashPrivateChat(resolved.peerID) ?: return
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
                        if (parts.size > 2) {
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
                                host
                            )
                        } else {
                            val systemMessage = BitchatMessage(
                                sender = "system",
                                content = "started private chat with $targetName",
                                timestamp = Date(),
                                isRelay = false
                            )
                            messageManager.addCommandReply(systemMessage)
                        }
                    }
                }
                NicknameResolution.Ambiguous -> {
                    val systemMessage = BitchatMessage(
                        sender = "system",
                        content = "nickname '$targetName' is used by more than one peer; use the #xxxx suffix from the people list.",
                        timestamp = Date(),
                        isRelay = false
                    )
                    messageManager.addCommandReply(systemMessage)
                }
                NicknameResolution.None -> {
                    val systemMessage = BitchatMessage(
                        sender = "system",
                        content = "user '$targetName' not found. they may be offline or using a different nickname.",
                        timestamp = Date(),
                        isRelay = false
                    )
                    messageManager.addCommandReply(systemMessage)
                }
            }
        } else {
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "usage: /msg <nickname> [message]",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
        }
    }

    private fun handleWhoCommand(meshService: MeshService) {
        // Channel-aware who command (matches iOS behavior)
        val (peerList, contextDescription) = when (val selectedChannel = state.selectedLocationChannel.value) {
            is com.bitchat.android.geohash.ChannelID.Mesh,
            null -> {
                val connectedPeers = state.getConnectedPeersValue()
                val peerList = connectedPeers.joinToString(", ") { peerID ->
                    getPeerNickname(peerID, meshService)
                }
                Pair(peerList, "online users")
            }

            is com.bitchat.android.geohash.ChannelID.Location -> {
                val geohashPeople = state.geohashPeople.value
                val currentNickname = state.getNicknameValue()

                val participantList = geohashPeople.mapNotNull { person ->
                    val displayName = person.displayName
                    if (displayName.startsWith("${currentNickname}#")) {
                        null
                    } else {
                        displayName
                    }
                }.joinToString(", ")

                Pair(participantList, "participants in ${selectedChannel.channel.geohash}")
            }
        }

        val systemMessage = BitchatMessage(
            sender = "system",
            content = if (peerList.isEmpty()) {
                "no one else is around right now."
            } else {
                "$contextDescription: $peerList"
            },
            timestamp = Date(),
            isRelay = false
        )
        messageManager.addCommandReply(systemMessage)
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
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "you must be in a channel to set a password.",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
            return
        }

        if (parts.size == 2){
            if(!channelManager.isChannelCreator(channel = currentChannel, peerID = peerID)){
                val systemMessage = BitchatMessage(
                    sender = "system",
                    content = "you must be the channel creator to set a password.",
                    timestamp = Date(),
                    isRelay = false
                )
                messageManager.addCommandReply(systemMessage)
                return
            }
            val newPassword = parts[1]
            channelManager.setChannelPassword(currentChannel, newPassword)
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "password changed for channel $currentChannel",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
        }
        else{
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "usage: /pass <password>",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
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
            val systemMessage = BitchatMessage(
                sender = "system",
                content = blockedInfo,
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
        }
    }
    
    private fun handleUnblockCommand(parts: List<String>, meshService: MeshService, host: CommandHost?) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            if (host != null) {
                privateChatManager.unblockPeerByNickname(targetName, meshService, host::unblockPerson)
            }
        } else {
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "usage: /unblock <nickname>",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
        }
    }
    
    private fun handleActionCommand(
        parts: List<String>,
        verb: String,
        object_: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: (String, List<String>, String?, Long) -> Unit,
        host: CommandHost?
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
                    host
                )
            } else if (isInLocationChannel) {
                // Let the transport layer add the echo; just send it out
                onSendMessage(actionMessage, emptyList(), null, System.currentTimeMillis())
            } else {
                state.getCurrentChannelValue()?.let { channel ->
                    if (channelManager.refuseSendIfPasswordProtected(channel)) return
                }
                val message = BitchatMessage(
                    sender = state.getNicknameValue() ?: myPeerID,
                    content = actionMessage,
                    timestamp = Date(),
                    isRelay = false,
                    senderPeerID = myPeerID,
                    channel = state.getCurrentChannelValue()
                )
                
                if (state.getCurrentChannelValue() != null) {
                    channelManager.addChannelMessage(state.getCurrentChannelValue()!!, message, myPeerID)
                    onSendMessage(actionMessage, emptyList(), state.getCurrentChannelValue(), message.timestamp.time)
                } else {
                    messageManager.addMessage(message)
                    onSendMessage(actionMessage, emptyList(), null, message.timestamp.time)
                }
            }
        } else {
            val systemMessage = BitchatMessage(
                sender = "system",
                content = "usage: /${parts[0].removePrefix("/")} <nickname>",
                timestamp = Date(),
                isRelay = false
            )
            messageManager.addCommandReply(systemMessage)
        }
    }
    
    private fun handleChannelsCommand() {
        val allChannels = channelManager.getJoinedChannelsList()
        val channelList = if (allChannels.isEmpty()) {
            "no channels joined"
        } else {
            "joined channels: ${allChannels.joinToString(", ")}"
        }
        
        val systemMessage = BitchatMessage(
            sender = "system",
            content = channelList,
            timestamp = Date(),
            isRelay = false
        )
        messageManager.addCommandReply(systemMessage)
    }

    private fun handlePayCommand(
        command: String,
        meshService: MeshService,
        myPeerID: String,
        onSendMessage: (String, List<String>, String?, Long) -> Unit,
        host: CommandHost?
    ) {
        val args = command.trim().split(Regex("\\s+")).drop(1)
        if (args.isEmpty()) {
            addSystemMessage("usage: /pay <cashu token> [public] — Cashu tokens are bearer instruments")
            return
        }

        val publicConfirmed = args.lastOrNull()?.equals("public", ignoreCase = true) == true
        val rawToken = if (publicConfirmed) args.dropLast(1).joinToString(" ") else args.joinToString(" ")
        val token = CashuTokenDecoder.bareToken(rawToken)
        val info = token?.let { CashuTokenDecoder.decode(it, strict = true) }
        if (token == null || info == null) {
            addSystemMessage("invalid cashu token — not sending it")
            return
        }

        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (selectedPeer != null && GroupIds.isGroup(selectedPeer)) {
            host?.sendGroupMessage(token, selectedPeer) { accepted ->
                if (accepted) addCashuSentMessage(info)
            }
            return
        } else if (selectedPeer != null) {
            var accepted = true
            val sent = privateChatManager.sendPrivateMessage(
                token,
                selectedPeer,
                getPeerNickname(selectedPeer, meshService),
                state.getNicknameValue(),
                myPeerID
            ) { content, peerID, recipientNickname, messageId ->
                accepted = sendPrivateMessageVia(meshService, content, peerID, recipientNickname, messageId, host)
            }
            if (!sent || !accepted) return
        } else {
            if (!publicConfirmed) {
                addSystemMessage(
                    "Cashu tokens are bearer instruments. Anyone here can redeem this token. " +
                        "Confirm with: /pay <token> public"
                )
                return
            }
            val sentAt = Date()
            val isLocationChannel =
                state.getCurrentChannelValue() == null &&
                    state.selectedLocationChannel.value is com.bitchat.android.geohash.ChannelID.Location
            if (!isLocationChannel) {
                state.getCurrentChannelValue()?.let { channel ->
                    if (channelManager.refuseSendIfPasswordProtected(channel)) return
                }
                val message = BitchatMessage(
                    sender = state.getNicknameValue() ?: myPeerID,
                    content = token,
                    timestamp = sentAt,
                    isRelay = false,
                    senderPeerID = myPeerID,
                    channel = state.getCurrentChannelValue()
                )
                val channel = state.getCurrentChannelValue()
                if (channel != null) channelManager.addChannelMessage(channel, message, myPeerID)
                else messageManager.addMessage(message)
            }
            onSendMessage(token, emptyList(), state.getCurrentChannelValue(), sentAt.time)
        }

        addCashuSentMessage(info)
    }

    private fun addCashuSentMessage(info: CashuTokenDecoder.TokenInfo) {
        addSystemMessage(
            "sent ${info.displayAmount ?: "Cashu token"} — bearer token; first redeemer wins"
        )
    }

    private fun addSystemMessage(content: String) {
        messageManager.addSystemMessageToActiveTimeline(content)
    }
    
    private fun handleUnknownCommand(cmd: String) {
        val systemMessage = BitchatMessage(
            sender = "system",
            content = "unknown command: $cmd. type / to see available commands.",
            timestamp = Date(),
            isRelay = false
        )
        messageManager.addCommandReply(systemMessage)
    }
    
    /**
     * Dismiss the command and mention popups. The composer clears its field in code
     * after a send, which does not run onValueChange, so the popups need an explicit
     * clear.
     */
    fun clearSuggestions() {
        state.setShowCommandSuggestions(false)
        state.setCommandSuggestions(emptyList())
        state.setShowMentionSuggestions(false)
        state.setMentionSuggestions(emptyList())
    }

    // MARK: - Command Autocomplete

    fun updateCommandSuggestions(input: String) {
        if (!input.startsWith("/")) {
            state.setShowCommandSuggestions(false)
            state.setCommandSuggestions(emptyList())
            return
        }
        
        val typed = input.lowercase()
        val word = typed.trimEnd()
        val suggestions = when {
            // The command is there and nothing follows it yet: say what comes next.
            typed != word && !word.contains(' ') ->
                availableCommands().filter { it.answersTo(word) }.map { it.copy(isChosen = true) }
            else ->
                availableCommands().filter { it.isListed && it.startsWith(typed) }
                    .sortedBy { it.command }
        }
        state.setCommandSuggestions(suggestions)
        state.setShowCommandSuggestions(suggestions.isNotEmpty())
    }

    private fun CommandSuggestion.answersTo(name: String) = command == name || name in aliases

    private fun CommandSuggestion.startsWith(input: String) =
        command.startsWith(input) || aliases.any { it.startsWith(input) }

    private fun availableCommands(): List<CommandSuggestion> {
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        val isLocationChannel = state.getCurrentChannelValue() == null &&
            state.selectedLocationChannel.value is ChannelID.Location
        val isGeohashContext = isLocationChannel ||
            selectedPeer?.startsWith("nostr_") == true ||
            selectedPeer?.startsWith("nostr:") == true
        val all = if (state.getCurrentChannelValue() != null) commands + passwordCommand else commands
        return all.filterNot {
            (it.command == "/pay" && selectedPeer == null && isLocationChannel) ||
                (it.command == "/group" && isGeohashContext)
        }
    }

    /** Returns the text for the composer and moves on to the next step of the command. */
    fun selectCommandSuggestion(suggestion: CommandSuggestion): String {
        val text = "${suggestion.command} "
        updateCommandSuggestions(text)
        return text
    }

    // MARK: - Mention Autocomplete
    
    fun updateMentionSuggestions(
        input: String,
        meshService: MeshService,
        isGeohashPubkeyBlocked: (String) -> Boolean = { false }
    ) {
        // Check if input contains @ and we're at the end of a word or at the end of input
        val atIndex = input.lastIndexOf('@')
        if (atIndex == -1) {
            state.setShowMentionSuggestions(false)
            state.setMentionSuggestions(emptyList())
            return
        }

        // Get the text after the @ symbol
        val textAfterAt = input.substring(atIndex + 1)

        // If there's a space after @, don't show suggestions
        if (textAfterAt.contains(' ')) {
            state.setShowMentionSuggestions(false)
            state.setMentionSuggestions(emptyList())
            return
        }

        // Get peer candidates based on active channel (matches iOS logic exactly)
        val peerCandidates: List<String> = when (state.selectedLocationChannel.value) {
            is com.bitchat.android.geohash.ChannelID.Mesh,
            null -> {
                meshMentionCandidates(
                    peerNicknames = meshService.getPeerNicknames(),
                    myPeerID = meshService.myPeerID.orEmpty(),
                    isPeerBlocked = privateChatManager::isPeerBlocked
                )
            }

            is com.bitchat.android.geohash.ChannelID.Location -> {
                val geohashPeople = excludeBlockedGeohashPeople(
                    people = state.geohashPeople.value,
                    pubkeyOf = { it.id },
                    isBlocked = isGeohashPubkeyBlocked
                )
                val currentNickname = state.getNicknameValue()
                val duplicateNames = duplicateGeohashBaseNames(geohashPeople)

                geohashPeople.mapNotNull { person ->
                    val baseName = splitSuffix(person.displayName).first
                    val hasNicknameCollision =
                        canonicalNicknameBase(baseName) in duplicateNames
                    val displayName = disambiguatedGeohashDisplayName(person, duplicateNames)
                    if (
                        !hasNicknameCollision &&
                        baseName.equals(currentNickname, ignoreCase = true)
                    ) {
                        null
                    } else {
                        displayName
                    }
                }
            }
        }
        
        val filteredNicknames = filterMentionCandidates(peerCandidates, textAfterAt)
        
        if (filteredNicknames.isNotEmpty()) {
            state.setMentionSuggestions(filteredNicknames)
            state.setShowMentionSuggestions(true)
        } else {
            state.setShowMentionSuggestions(false)
            state.setMentionSuggestions(emptyList())
        }
    }
    
    fun selectMentionSuggestion(nickname: String, currentText: String): String {
        state.setShowMentionSuggestions(false)
        state.setMentionSuggestions(emptyList())
        
        // Find the last @ symbol position
        val atIndex = currentText.lastIndexOf('@')
        if (atIndex == -1) {
            return "$currentText@$nickname "
        }
        
        // Replace the text from the @ symbol to the end with the mention
        val textBeforeAt = currentText.substring(0, atIndex)
        return "$textBeforeAt@$nickname "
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
        host: CommandHost?
    ) {
        if (GroupIds.isGroup(peerID)) {
            host?.sendGroupMessage(content, peerID)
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
            privateChatManager.sendPrivateMessage(
                content,
                peerID,
                recipientNickname,
                senderNickname,
                myPeerID,
                send
            )
        } else {
            scope.launch {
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
    ): Boolean {
        return if (host != null) {
            host.routePrivateMessage(content, peerID, recipientNickname, messageId)
        } else {
            meshService.sendPrivateMessage(content, peerID, recipientNickname, messageId)
            true
        }
    }
}

/**
 * Keep mention autocomplete useful in crowded channels: a bare `anon` identity has not announced
 * a username and is not actionable. Names such as `anon1234` are announced usernames and remain
 * valid mention targets.
 */
internal fun filterMentionCandidates(
    candidates: List<String>,
    query: String
): List<String> {
    return candidates.asSequence()
        .map(String::trim)
        .filter(String::isNotEmpty)
        .filterNot(::isUnannouncedNickname)
        .filter { nickname -> nickname.startsWith(query, ignoreCase = true) }
        .distinctBy { nickname -> nickname.lowercase(Locale.ROOT) }
        .sortedWith(String.CASE_INSENSITIVE_ORDER)
        .toList()
}

/**
 * Mesh @-mention candidates excluding self and blocked peers, adding the same
 * `#xxxx` suffix the people list shows when two peers share a name.
 */
internal fun meshMentionCandidates(
    peerNicknames: Map<String, String>,
    myPeerID: String,
    isPeerBlocked: (String) -> Boolean
): List<String> {
    val duplicateNames = duplicateMeshBaseNames(peerNicknames)
    return peerNicknames.mapNotNull { (peerID, name) ->
        if (peerID == myPeerID || isPeerBlocked(peerID)) null
        else disambiguatedMeshDisplayName(peerID, name, duplicateNames)
    }
}

/**
 * Drop geohash people whose Nostr pubkey is blocked before building mention tokens.
 */
internal fun <T> excludeBlockedGeohashPeople(
    people: List<T>,
    pubkeyOf: (T) -> String,
    isBlocked: (String) -> Boolean
): List<T> = people.filterNot { isBlocked(pubkeyOf(it)) }
