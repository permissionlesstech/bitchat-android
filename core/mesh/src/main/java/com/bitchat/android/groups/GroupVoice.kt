package com.bitchat.android.groups

import com.bitchat.android.features.voice.LiveVoiceTarget
import com.bitchat.android.mesh.GroupVoiceRoute

/**
 * Who may speak live into a group, and who hears it.
 *
 * Live voice is not sealed with the group key. Each frame goes to every member in range over their
 * own Noise session, naming the group, so both ends check membership against their own copy of it.
 */
object GroupVoice {
    /** Where a frame from [senderFingerprint] belongs, or null if they may not speak there. */
    fun route(
        groups: List<BitchatGroup>,
        groupID: ByteArray,
        senderFingerprint: String,
        isBlocked: (fingerprint: String) -> Boolean
    ): GroupVoiceRoute? {
        val group = groups.firstOrNull { it.groupID.contentEquals(groupID) } ?: return null
        val sender = group.member(senderFingerprint) ?: return null
        if (isBlocked(sender.fingerprint)) return null
        return GroupVoiceRoute(
            conversationID = group.peerID,
            groupName = group.name,
            senderNickname = sender.nickname.ifBlank { sender.fingerprint.take(16) }
        )
    }

    /** Whether a walkie-talkie message may be downloaded from a member who is no favorite. */
    fun allowsDownloadWithoutFavorite(
        isUnsolicitedGroup: Boolean,
        isWalkieTunedToGroup: Boolean
    ): Boolean = !isUnsolicitedGroup && isWalkieTunedToGroup

    /** Mesh peer IDs of the unblocked other members in range with a session, by fingerprint. */
    fun listeners(
        group: BitchatGroup,
        ownFingerprint: String?,
        connectedPeerID: (fingerprint: String) -> String?,
        isBlocked: (fingerprint: String) -> Boolean
    ): Map<String, String> = group.members
        .filter { it.fingerprint != ownFingerprint && !isBlocked(it.fingerprint) }
        .mapNotNull { member -> connectedPeerID(member.fingerprint)?.let { member.fingerprint to it } }
        .toMap()

    /** Unblocked other members reachable over Nostr right now. */
    fun internetListenerCount(
        group: BitchatGroup,
        ownFingerprint: String?,
        isNostrConnected: Boolean,
        nostrPubkeyHex: (GroupMember) -> String?,
        isNostrRecipientAllowed: (fingerprint: String, pubkeyHex: String) -> Boolean
    ): Int {
        if (!isNostrConnected) return 0
        return group.members.count { member ->
            member.fingerprint != ownFingerprint &&
                nostrPubkeyHex(member)?.let { isNostrRecipientAllowed(member.fingerprint, it) } == true
        }
    }

    /** Unblocked other members reachable only over Nostr (not on the mesh) right now. */
    fun internetOnlyListenerCount(
        group: BitchatGroup,
        ownFingerprint: String?,
        isNostrConnected: Boolean,
        nostrPubkeyHex: (GroupMember) -> String?,
        connectedPeerID: (fingerprint: String) -> String?,
        isNostrRecipientAllowed: (fingerprint: String, pubkeyHex: String) -> Boolean
    ): Int {
        if (!isNostrConnected) return 0
        return group.members.count { member ->
            member.fingerprint != ownFingerprint &&
                nostrPubkeyHex(member)?.let { isNostrRecipientAllowed(member.fingerprint, it) } == true &&
                connectedPeerID(member.fingerprint) == null
        }
    }
}

/**
 * Speaks one hold into a group. The [listeners] are the unblocked members in range when it began.
 * Someone removed or blocked meanwhile hears no more of it, and once we are out of the group
 * nobody does.
 */
class GroupLiveVoiceTarget(
    override val groupID: ByteArray,
    /** Mesh peer IDs by fingerprint. */
    private val listeners: Map<String, String>,
    /** The group as it is now, or null once we left it. */
    private val currentGroup: () -> BitchatGroup?,
    private val isBlocked: (fingerprint: String) -> Boolean,
    private val sendFrame: (peerID: String, packet: ByteArray) -> Unit
) : LiveVoiceTarget {
    override fun send(packet: ByteArray) {
        val group = currentGroup() ?: return
        listeners.forEach { (fingerprint, peerID) ->
            if (group.isMember(fingerprint) && !isBlocked(fingerprint)) sendFrame(peerID, packet)
        }
    }
}
