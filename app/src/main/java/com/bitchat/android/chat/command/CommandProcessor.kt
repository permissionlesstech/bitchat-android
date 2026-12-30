package com.bitchat.android.chat.command

import com.bitchat.android.R
import com.bitchat.android.chat.ChannelManager
import com.bitchat.android.chat.ChatState
import com.bitchat.android.chat.MessageManager
import com.bitchat.android.chat.PrivateChatManager
import com.bitchat.android.chat.getPeerNickname
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.language.AppStrings
import com.bitchat.android.mesh.MeshService
import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.services.routing.MessageRouterAccess
import com.bitchat.android.util.RtlBidiHelper.isolateLtr
import kotlinx.coroutines.CoroutineScope

/**
 * Handles processing of IRC-style commands
 */
class CommandProcessor(
    private val state: ChatState,
    private val messageManager: MessageManager,
    private val channelManager: ChannelManager,
    private val privateChatManager: PrivateChatManager,
    private val strings: AppStrings,
    private val routerAccess: MessageRouterAccess,
    coroutineScope: CoroutineScope? = null
) {
    private val replies = CommandReplies(messageManager, strings)
    private val messageCommands = MessageCommands(
        state = state,
        messageManager = messageManager,
        channelManager = channelManager,
        privateChatManager = privateChatManager,
        strings = strings,
        replies = replies,
        coroutineScope = coroutineScope
    )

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
                messageCommands.handleMessageCommand(parts, meshService, host, onAccepted)
                return true
            }
            "/pay" -> {
                messageCommands.handlePayCommand(command, meshService, myPeerID, onSendMessage, host, onAccepted)
                return true
            }
            "/hug" -> {
                messageCommands.handleActionCommand(parts, "gives", "a warm hug 🫂", meshService, myPeerID, onSendMessage, host, onAccepted)
                return true
            }
            "/slap" -> {
                messageCommands.handleActionCommand(parts, "slaps", "around a bit with a large trout 🐟", meshService, myPeerID, onSendMessage, host, onAccepted)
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
                replies.reply(strings.get(R.string.cmd_joined_channel, isolateLtr(channel)))
            }
        } else {
            replies.replyUsage("/join <channel> [password]")
        }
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

        replies.reply(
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
                runCatching { routerAccess.current?.cancelOutboxFor(peer) }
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
            replies.reply(strings.get(R.string.cmd_pass_no_channel))
            return
        }

        if (parts.size == 2){
            if(!channelManager.isChannelCreator(channel = currentChannel, peerID = peerID)){
                replies.reply(strings.get(R.string.cmd_pass_not_creator))
                return
            }
            val newPassword = parts[1]
            channelManager.setChannelPassword(currentChannel, newPassword)
            replies.reply(strings.get(R.string.cmd_pass_changed, isolateLtr(currentChannel)))
        }
        else{
            replies.replyUsage("/pass <password>")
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
            replies.reply(blockedInfo)
        }
    }

    private fun handleUnblockCommand(parts: List<String>, meshService: MeshService, host: CommandHost?) {
        if (parts.size > 1) {
            val targetName = parts[1].removePrefix("@")
            if (host != null) {
                privateChatManager.unblockPeerByNickname(targetName, meshService, host::unblockPerson)
            }
        } else {
            replies.replyUsage("/unblock <nickname>")
        }
    }

    private fun handleChannelsCommand() {
        val allChannels = channelManager.getJoinedChannelsList()
        val channelList = if (allChannels.isEmpty()) {
            strings.get(R.string.cmd_no_channels)
        } else {
            strings.get(R.string.cmd_channels, allChannels.joinToString(", ", transform = ::isolateLtr))
        }

        replies.reply(channelList)
    }

    private fun handleUnknownCommand(cmd: String) {
        replies.reply(strings.get(R.string.cmd_unknown, isolateLtr(cmd)))
    }
}
