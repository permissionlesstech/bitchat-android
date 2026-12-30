package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.model.PeerCapabilities
import com.bitchat.android.nostr.NostrKeys
import com.bitchat.android.service.notifications.NotificationTextUtils

/** Someone who could be added to a group, with keys proven over an earlier Noise session. */
data class GroupContact(
    val fingerprint: String,
    /** Null until the person's signing key has been authenticated. */
    val signingKey: ByteArray?,
    val nickname: String,
    val groupSupport: GroupSupport,
    val isOnMesh: Boolean,
    val nostrPubkeyHex: String?,
    /**
     * They favorited us, as everyone does who accepts an invite of ours, but are not our favorite.
     * The name is what they call themselves, so they are offered apart from the people we know.
     */
    val isInviteReply: Boolean = false
) {
    val isReachable: Boolean get() = isOnMesh || nostrPubkeyHex != null

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GroupContact &&
                fingerprint == other.fingerprint &&
                signingKey.contentEquals(other.signingKey) &&
                nickname == other.nickname &&
                groupSupport == other.groupSupport &&
                isOnMesh == other.isOnMesh &&
                nostrPubkeyHex == other.nostrPubkeyHex &&
                isInviteReply == other.isInviteReply)

    override fun hashCode(): Int = fingerprint.hashCode()
}

/** Whether a person's app can take part in private groups. */
enum class GroupSupport {
    SUPPORTED,
    UNSUPPORTED,
    UNKNOWN;

    companion object {
        fun from(capabilities: PeerCapabilities?, hasVerifiedAnnouncement: Boolean) = when {
            capabilities?.contains(PeerCapabilities.GROUPS) == true -> SUPPORTED
            capabilities != null || hasVerifiedAnnouncement -> UNSUPPORTED
            else -> UNKNOWN
        }
    }
}

/**
 * Everything the group logic needs from the rest of the app.
 *
 * All calls, scheduled actions and callbacks run on the one thread that owns the group state.
 */
interface GroupEnvironment {
    val nowMs: Long
    val nickname: String
    val myPeerID: String
    fun myFingerprint(): String?
    fun mySigningKey(): ByteArray?
    fun sign(data: ByteArray): ByteArray?
    fun myNostrIdentity(): NostrKeys?

    fun contacts(): List<GroupContact>
    /** The member's peer ID if an authenticated Noise session with them is up. */
    fun connectedPeerID(fingerprint: String): String?
    /** Starts a session if the member is in range without one. */
    fun requestSession(fingerprint: String)
    fun isBlocked(fingerprint: String, nostrPubkeyHex: String? = null): Boolean
    /** Nostr key exchanged directly with a favorite. */
    fun favoriteNostrPubkeyHex(fingerprint: String): String?

    /** Requires a peer ID from [connectedPeerID]. */
    fun sendState(payload: ByteArray, kind: PendingState, peerID: String)
    fun broadcastMessage(payload: ByteArray, recordForGossip: Boolean = true)

    val isNostrConnected: Boolean
    /** [onResult] gets true once a relay has accepted the event. */
    fun sendStateViaNostr(
        payload: ByteArray,
        kind: PendingState,
        pubkeyHex: String,
        conversationID: String? = null,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    )
    fun sendMessageViaNostr(
        payload: ByteArray,
        pubkeyHex: String,
        conversationID: String? = null,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    )

    /**
     * Publishes an ephemeral payload (such as a Crew Mode pin or located check-in) to currently
     * connected relays only, without queuing for offline/connecting inbox relays.
     */
    fun sendEphemeralMessageViaNostr(
        conversationID: String,
        payload: ByteArray,
        pubkeyHex: String,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) = sendMessageViaNostr(payload, pubkeyHex, conversationID, recipientFingerprint, onResult)

    /** Cancels any queued Nostr publications belonging to [conversationID]. */
    fun cancelPendingNostr(conversationID: String) = Unit

    /** Returns false if the message is already known. */
    fun appendMessage(conversationID: String, message: BitchatMessage): Boolean
    /**
     * Gives the row of a voice message already heard live the identity of its finalized [message].
     * Returns false if it was not heard, so that the message still has to be appended.
     */
    fun absorbLiveVoice(conversationID: String, message: BitchatMessage): Boolean

    /**
     * Overload that also registers [onIncompleteRecovery], invoked if the absorbed live stream
     * dropped packets (already finalized incomplete or later finalizing incomplete) so the
     * complete Blossom voice clip can still be downloaded and played cleanly.
     */
    fun absorbLiveVoice(
        conversationID: String,
        message: BitchatMessage,
        onIncompleteRecovery: ((BitchatMessage) -> Unit)?
    ): Boolean = absorbLiveVoice(conversationID, message)
    /**
     * Called when a fresh, unabsorbed group walkie-talkie voice reference arrives, so the app can
     * fetch and auto-play it if tuned to this group.
     */
    fun onInternetWalkieVoice(
        conversationID: String,
        groupName: String,
        message: BitchatMessage,
        walkiePtt: WalkiePttPayload?,
        viaNostr: Boolean,
        isUnsolicitedGroup: Boolean,
        senderFingerprint: String? = null
    ) = Unit
    /** The messages shown in [conversationID], oldest first. */
    fun conversation(conversationID: String): List<BitchatMessage>
    fun setDeliveryStatus(messageID: String, status: DeliveryStatus)
    fun deleteConversation(conversationID: String)
    /** Shows a system line on the public timeline. */
    fun addSystemMessage(text: String)
    fun isViewing(conversationID: String): Boolean
    fun notify(conversationID: String, title: String, text: String)
    fun notifyGroupMessage(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        text: String
    ) = notify(conversationID, text(GroupText.NOTIFICATION_TITLE, senderNickname, groupName), text)
    fun notifyGroupInvite(conversationID: String, groupName: String, notice: String)
    fun notifyGroupRemoved(conversationID: String, groupName: String)
    fun notifyGroupAdminChanged(conversationID: String, groupName: String, isNowAdmin: Boolean)
    /**
     * Called for each check-in that is now the latest of its member, also while the group is open:
     * whether it is worth a notification depends on what it says and on what is on screen.
     */
    fun notifyCrewCheckIn(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    )

    fun text(id: GroupText, vararg arguments: Any): String
    /** The words a notification uses for a message that is no text. */
    val previewLabels: NotificationTextUtils.Labels get() = NotificationTextUtils.Labels.ENGLISH
    fun schedule(delayMs: Long, action: () -> Unit): Cancellable

    fun interface Cancellable {
        fun cancel()
    }
}

/** Adds a system line to a group chat. */
fun GroupEnvironment.addGroupSystemMessage(conversationID: String, text: String) {
    appendMessage(
        conversationID,
        BitchatMessage.appNotice(
            content = text,
            timestamp = java.util.Date(nowMs),
            isPrivate = true
        )
    )
}

/**
 * Best known Nostr key of a member. A key exchanged directly with a favorite wins over what the
 * group roster says.
 */
fun GroupEnvironment.nostrPubkeyHex(member: GroupMember): String? =
    favoriteNostrPubkeyHex(member.fingerprint) ?: member.nostrPubkeyHex

/** Whether a Nostr payload may be sent to [fingerprint] at [pubkeyHex]. */
fun GroupEnvironment.isNostrRecipientAllowed(fingerprint: String, pubkeyHex: String): Boolean {
    val normalized = pubkeyHex.trim().lowercase()
    return normalized.isNotEmpty() && !isBlocked(fingerprint, normalized)
}

internal fun GroupRecord.verifiedNostrPubkeyHex(member: GroupMember): String? =
    verifiedRoutes[member.fingerprint]
        ?.takeIf { it.signingKeyHex == member.signingKey.toHexKey() }
        ?.nostrPubkeyHex

fun GroupEnvironment.isMemberBlocked(record: GroupRecord, fingerprint: String): Boolean =
    isBlocked(fingerprint, record.group.member(fingerprint)?.let(record::verifiedNostrPubkeyHex))

fun GroupEnvironment.isRecipientAllowed(
    record: GroupRecord?,
    fingerprint: String,
    pubkeyHex: String
): Boolean {
    val normalized = pubkeyHex.trim().lowercase()
    if (normalized.isEmpty() || isBlocked(fingerprint, normalized)) return false
    val verified = record?.group?.member(fingerprint)?.let(record::verifiedNostrPubkeyHex)
    return verified == null || verified == normalized || !isBlocked(fingerprint, verified)
}

/** Fills in our own and every known Nostr key, so that other members learn the routes too. */
fun GroupEnvironment.withKnownRoutes(
    members: List<GroupMember>,
    record: GroupRecord?
): List<GroupMember> {
    val ownFingerprint = myFingerprint()
    return members.map { member ->
        val known = if (member.fingerprint == ownFingerprint) {
            myNostrIdentity()?.publicKeyHex?.lowercase()
        } else {
            favoriteNostrPubkeyHex(member.fingerprint) ?: record?.verifiedNostrPubkeyHex(member)
        }
        val fallback = member.nostrPubkeyHex
            ?: record?.group?.member(member.fingerprint)?.nostrPubkeyHex
        member.copy(nostrPubkeyHex = known ?: fallback)
    }
}
