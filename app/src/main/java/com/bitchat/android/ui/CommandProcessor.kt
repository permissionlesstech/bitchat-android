package com.bitchat.android.ui

import com.bitchat.android.R
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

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
    
    // Available commands list
    private val baseCommands = listOf(
        CommandSuggestion("/block", listOf("/ban"), "[nickname]", "block or list blocked peers"),
        CommandSuggestion("/channels", emptyList(), null, "show all discovered channels"),
        CommandSuggestion("/clear", emptyList(), null, "clear chat messages"),
        CommandSuggestion("/group", emptyList(), "<create|invite|remove|leave|list>", "manage private groups"),
        CommandSuggestion("/hug", emptyList(), "<nickname>", "send someone a warm hug"),
        CommandSuggestion("/j", listOf("/join"), "<channel> [password]", "join or create a channel"),
        CommandSuggestion("/m", listOf("/msg"), "<nickname> [message]", "send private message"),
        CommandSuggestion("/pay", emptyList(), "<token> [public]", "send a Cashu ecash token"),
        CommandSuggestion("/slap", emptyList(), "<nickname>", "slap someone with a trout"),
        CommandSuggestion("/unblock", emptyList(), "<nickname>", "unblock a peer"),
        CommandSuggestion("/w", emptyList(), null, "see who's online")
    )
    
    // MARK: - Command Processing
    
    fun processCommand(command: String, meshService: MeshService, myPeerID: String, onSendMessage: (String, List<String>, String?, Long) -> Unit, viewModel: ChatViewModel? = null): Boolean {
        if (!command.startsWith("/")) return false
        
        val trimmed = command.trim()
        val cmd = trimmed.split(Regex("\\s+"), limit = 2).first().lowercase()
        val parts = when (cmd) {
            "/m", "/msg" -> trimmed.split(Regex("\\s+"), limit = 3)
            else -> trimmed.split(Regex("\\s+"))
        }
        when (cmd) {
            "/j", "/join" -> handleJoinCommand(parts, myPeerID)
            "/m", "/msg" -> handleMessageCommand(parts, meshService, viewModel)
            "/pay" -> handlePayCommand(command, meshService, myPeerID, onSendMessage, viewModel)
            "/w" -> handleWhoCommand(meshService, viewModel)
            "/clear" -> handleClearCommand()
            "/pass" -> handlePassCommand(parts, myPeerID)
            "/block", "/ban" -> handleBlockCommand(parts, meshService, viewModel)
            "/unblock" -> handleUnblockCommand(parts, meshService)
            "/hug" -> handleActionCommand(parts, "gives", "a warm hug 🫂", meshService, myPeerID, onSendMessage, viewModel)
            "/slap" -> handleActionCommand(parts, "slaps", "around a bit with a large trout 🐟", meshService, myPeerID, onSendMessage, viewModel)
            "/channels" -> handleChannelsCommand()
            "/group" -> handleGroupCommand(parts, viewModel)
            else -> handleUnknownCommand(cmd)
        }
        
        return true
    }

    private fun handleGroupCommand(parts: List<String>, viewModel: ChatViewModel?) {
        if (viewModel == null) {
            addCommandOutput("private groups are unavailable")
            return
        }
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        if (viewModel.selectedLocationChannel.value is ChannelID.Location ||
            selectedPeer?.startsWith("nostr_") == true ||
            selectedPeer?.startsWith("nostr:") == true
        ) {
            addCommandOutput(
                viewModel.getApplication<android.app.Application>()
                    .getString(R.string.group_commands_mesh_only)
            )
            return
        }
        viewModel.handleGroupCommand(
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
    
    private fun handleMessageCommand(parts: List<String>, meshService: MeshService, viewModel: ChatViewModel?) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            when (val resolved = resolvePeerIDForNickname(targetName, meshService.getPeerNicknames())) {
                is NicknameResolution.Unique -> {
                    val peerID = resolved.peerID
                    val success = privateChatManager.startPrivateChat(peerID, meshService)

                    if (success) {
                        // The selected peer routes composer sends, and private chats are only
                        // visible in the sheet, so a selection must never exist without it.
                        state.setPrivateChatSheetPeer(state.getSelectedPrivateChatPeerValue())
                        if (parts.size > 2) {
                            val messageContent = parts.drop(2).joinToString(" ")
                            val recipientNickname = getPeerNickname(peerID, meshService)
                            sendPrivateMessage(
                                messageContent,
                                peerID,
                                recipientNickname,
                                state.getNicknameValue(),
                                getMyPeerID(meshService),
                                meshService,
                                viewModel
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
    
    private fun handleWhoCommand(meshService: MeshService, viewModel: ChatViewModel? = null) {
        // Channel-aware who command (matches iOS behavior)
        val (peerList, contextDescription) = if (viewModel != null) {
            when (val selectedChannel = viewModel.selectedLocationChannel.value) {
                is com.bitchat.android.geohash.ChannelID.Mesh,
                null -> {
                    // Mesh channel: show Bluetooth-connected peers
                    val connectedPeers = state.getConnectedPeersValue()
                    val peerList = connectedPeers.joinToString(", ") { peerID ->
                        getPeerNickname(peerID, meshService)
                    }
                    Pair(peerList, "online users")
                }
                
                is com.bitchat.android.geohash.ChannelID.Location -> {
                    // Location channel: show geohash participants
                    val geohashPeople = viewModel.geohashPeople.value ?: emptyList()
                    val currentNickname = state.getNicknameValue()
                    
                    val participantList = geohashPeople.mapNotNull { person ->
                        val displayName = person.displayName
                        // Exclude self from list
                        if (displayName.startsWith("${currentNickname}#")) {
                            null
                        } else {
                            displayName
                        }
                    }.joinToString(", ")
                    
                    Pair(participantList, "participants in ${selectedChannel.channel.geohash}")
                }
            }
        } else {
            // Fallback to mesh behavior
            val connectedPeers = state.getConnectedPeersValue()
            val peerList = connectedPeers.joinToString(", ") { peerID ->
                getPeerNickname(peerID, meshService)
            }
            Pair(peerList, "online users")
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
    
    private fun handleBlockCommand(parts: List<String>, meshService: MeshService, viewModel: ChatViewModel?) {
        val targetName = parts.drop(1).joinToString(" ").trim().removePrefix("@").takeIf { it.isNotEmpty() }
        if (!targetName.isNullOrEmpty()) {
            if (state.selectedLocationChannel.value is com.bitchat.android.geohash.ChannelID.Location &&
                state.getSelectedPrivateChatPeerValue() == null &&
                state.getCurrentChannelValue() == null
            ) {
                viewModel?.blockUserInGeohash(targetName)
                return
            }
            privateChatManager.blockPeerByNickname(targetName, meshService)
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
    
    private fun handleUnblockCommand(parts: List<String>, meshService: MeshService) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            privateChatManager.unblockPeerByNickname(targetName, meshService)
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
        viewModel: ChatViewModel?
    ) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            val actionMessage = "* ${state.getNicknameValue() ?: "someone"} $verb $targetName $object_ *"

            // If we're in a geohash location channel, don't add a local echo here.
            // GeohashViewModel.sendGeohashMessage() will add the local echo with proper metadata.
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
                    viewModel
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
        viewModel: ChatViewModel?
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
            viewModel?.sendGroupMessage(token, selectedPeer) { accepted ->
                if (accepted) addCashuSentMessage(info)
            }
            return
        } else if (selectedPeer != null) {
            privateChatManager.sendPrivateMessage(
                token,
                selectedPeer,
                getPeerNickname(selectedPeer, meshService),
                state.getNicknameValue(),
                myPeerID
            ) { content, peerID, recipientNickname, messageId ->
                sendPrivateMessageVia(meshService, content, peerID, recipientNickname, messageId, viewModel)
            }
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
        
        // Get all available commands based on context
        val allCommands = getAllAvailableCommands()
        
        // Filter commands based on input
        val filteredCommands = filterCommands(allCommands, input.lowercase())
        
        if (filteredCommands.isNotEmpty()) {
            state.setCommandSuggestions(filteredCommands)
            state.setShowCommandSuggestions(true)
        } else {
            state.setShowCommandSuggestions(false)
            state.setCommandSuggestions(emptyList())
        }
    }
    
    private fun getAllAvailableCommands(): List<CommandSuggestion> {
        // Add channel-specific commands if in a channel
        val channelCommands = if (state.getCurrentChannelValue() != null) {
            listOf(
                CommandSuggestion("/pass", emptyList(), "[password]", "change channel password"),
                CommandSuggestion("/save", emptyList(), null, "save channel messages locally"),
                CommandSuggestion("/transfer", emptyList(), "<nickname>", "transfer channel ownership")
            )
        } else {
            emptyList()
        }
        
        val selectedPeer = state.getSelectedPrivateChatPeerValue()
        val isLocationChannel = state.selectedLocationChannel.value is ChannelID.Location
        val isPublicGeohash = selectedPeer == null && isLocationChannel
        val isGeohashContext = isLocationChannel ||
            selectedPeer?.startsWith("nostr_") == true ||
            selectedPeer?.startsWith("nostr:") == true
        return (baseCommands + channelCommands).filterNot {
            (isPublicGeohash && it.command == "/pay") ||
                (isGeohashContext && it.command == "/group")
        }
    }
    
    private fun filterCommands(commands: List<CommandSuggestion>, input: String): List<CommandSuggestion> {
        return commands.filter { command ->
            // Check primary command
            command.command.startsWith(input) ||
            // Check aliases
            command.aliases.any { it.startsWith(input) }
        }.sortedBy { it.command }
    }
    
    fun selectCommandSuggestion(suggestion: CommandSuggestion): String {
        state.setShowCommandSuggestions(false)
        state.setCommandSuggestions(emptyList())
        return "${suggestion.command} "
    }
    
    // MARK: - Mention Autocomplete
    
    fun updateMentionSuggestions(input: String, meshService: MeshService, viewModel: ChatViewModel? = null) {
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
        val peerCandidates: List<String> = if (viewModel != null) {
            when (val selectedChannel = viewModel.selectedLocationChannel.value) {
                is com.bitchat.android.geohash.ChannelID.Mesh,
                null -> {
                    meshMentionCandidates(
                        peerNicknames = meshService.getPeerNicknames(),
                        myPeerID = meshService.myPeerID.orEmpty(),
                        isPeerBlocked = privateChatManager::isPeerBlocked
                    )
                }
                
                is com.bitchat.android.geohash.ChannelID.Location -> {
                    // Location channel: use geohash participants with collision-resistant suffixes
                    val geohashPeople = excludeBlockedGeohashPeople(
                        people = viewModel.geohashPeople.value,
                        pubkeyOf = { it.id },
                        isBlocked = viewModel::isGeohashPubkeyBlocked
                    )
                    val currentNickname = state.getNicknameValue()
                    val duplicateNames = duplicateGeohashBaseNames(geohashPeople)
                    
                    geohashPeople.mapNotNull { person ->
                        val baseName = splitSuffix(person.displayName).first
                        val hasNicknameCollision =
                            canonicalNicknameBase(baseName) in duplicateNames
                        val displayName = disambiguatedGeohashDisplayName(person, duplicateNames)
                        // A unique local nickname can be excluded directly. If it collides, the
                        // nickname alone cannot identify which row is self, so keep the suffixed
                        // rows rather than accidentally hiding the other user.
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
        } else {
            meshMentionCandidates(
                peerNicknames = meshService.getPeerNicknames(),
                myPeerID = meshService.myPeerID.orEmpty(),
                isPeerBlocked = privateChatManager::isPeerBlocked
            )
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
        viewModel: ChatViewModel?
    ) {
        if (GroupIds.isGroup(peerID)) {
            viewModel?.sendGroupMessage(content, peerID)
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
                    viewModel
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
        viewModel: ChatViewModel?
    ) {
        if (viewModel != null) {
            val route = com.bitchat.android.services.MessageRouter
                .getInstance(viewModel.getApplication(), meshService)
                .sendPrivate(content, peerID, recipientNickname, messageId)
            when (route) {
                com.bitchat.android.services.MessageRouter.RouteResult.NOSTR ->
                    messageManager.updateMessageDeliveryStatus(
                        messageId,
                        com.bitchat.android.model.DeliveryStatus.Sent
                    )
                com.bitchat.android.services.MessageRouter.RouteResult.DROPPED ->
                    messageManager.updateMessageDeliveryStatus(
                        messageId,
                        com.bitchat.android.model.DeliveryStatus.Failed("Message could not be sent")
                    )
                else -> Unit
            }
        } else {
            meshService.sendPrivateMessage(content, peerID, recipientNickname, messageId)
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

