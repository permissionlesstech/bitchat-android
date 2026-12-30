package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.text.BreakIterator
import java.util.Locale

/** One member of a private group, as pinned in the admin-signed roster. */
data class GroupMember(
    /** SHA-256 of the member's Noise static key, as 64 lowercase hex characters. */
    val fingerprint: String,
    /** Ed25519 signing key that authenticates everything the member sends to the group. */
    val signingKey: ByteArray,
    val nickname: String,
    /** X-only Nostr public key used to reach the member over relays, if known. */
    val nostrPubkeyHex: String? = null
) {
    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is GroupMember &&
                fingerprint == other.fingerprint &&
                signingKey.contentEquals(other.signingKey) &&
                nickname == other.nickname &&
                nostrPubkeyHex == other.nostrPubkeyHex)

    override fun hashCode(): Int {
        var result = fingerprint.hashCode()
        result = 31 * result + signingKey.contentHashCode()
        result = 31 * result + nickname.hashCode()
        result = 31 * result + (nostrPubkeyHex?.hashCode() ?: 0)
        return result
    }
}

/** Metadata of an admin-managed encrypted group. The epoch key lives in [GroupStore]. */
data class BitchatGroup(
    val groupID: ByteArray,
    val name: String,
    /** Rises by one on every key rotation. Messages are bound to the epoch that sealed them. */
    val epoch: Long,
    val members: List<GroupMember>,
    /** Founder of the group. Pinned for the lifetime of the group. */
    val creatorFingerprint: String,
    /** Members who may rotate the key and change the roster. The founder is always one. */
    val adminFingerprints: List<String> = listOf(creatorFingerprint),
    /** Set by iOS groups with Crew Mode. Android keeps it so that re-signed states preserve it. */
    val crewModeEnabled: Boolean = false
) {
    val peerID: String get() = GroupIds.peerID(groupID)
    val creator: GroupMember? get() = member(creatorFingerprint)

    fun member(fingerprint: String): GroupMember? =
        members.firstOrNull { it.fingerprint == fingerprint }

    fun memberWithSigningKey(signingKey: ByteArray): GroupMember? =
        members.firstOrNull { it.signingKey.contentEquals(signingKey) }

    /** Whoever of the members wrote [message], which carries the start of their fingerprint. */
    fun memberWhoSent(message: BitchatMessage): GroupMember? =
        message.senderPeerID?.takeIf { it.length == SENDER_ID_LENGTH }
            ?.let { sender -> members.firstOrNull { it.fingerprint.startsWith(sender) } }

    fun isMember(fingerprint: String): Boolean = member(fingerprint) != null

    fun isAdmin(fingerprint: String): Boolean =
        fingerprint == creatorFingerprint || fingerprint in adminFingerprints

    /** Every admin, founder first, without repeats. */
    val allAdmins: Set<String>
        get() = linkedSetOf(creatorFingerprint).apply { addAll(adminFingerprints) }

    /**
     * Whether [other] names the same founder by fingerprint and signing key. A state for a known
     * group that names anyone else is a takeover attempt, however validly it is signed.
     */
    fun hasSameCreator(other: BitchatGroup): Boolean {
        val mine = creator ?: return false
        val theirs = other.creator ?: return false
        return mine.fingerprint == theirs.fingerprint &&
            mine.signingKey.contentEquals(theirs.signingKey)
    }

    /**
     * Whether every member present in both this group and [other] keeps the same signing key.
     * Removed and newly added members are allowed; substituting a continuing member's key is not.
     */
    fun preservesExistingMemberSigningKeys(other: BitchatGroup): Boolean =
        other.members.all { candidate ->
            member(candidate.fingerprint)?.signingKey?.contentEquals(candidate.signingKey) ?: true
        }

    override fun equals(other: Any?): Boolean =
        this === other ||
            (other is BitchatGroup &&
                groupID.contentEquals(other.groupID) &&
                name == other.name &&
                epoch == other.epoch &&
                members == other.members &&
                creatorFingerprint == other.creatorFingerprint &&
                adminFingerprints == other.adminFingerprints &&
                crewModeEnabled == other.crewModeEnabled)

    override fun hashCode(): Int {
        var result = groupID.contentHashCode()
        result = 31 * result + name.hashCode()
        result = 31 * result + epoch.hashCode()
        result = 31 * result + members.hashCode()
        result = 31 * result + creatorFingerprint.hashCode()
        result = 31 * result + adminFingerprints.hashCode()
        result = 31 * result + crewModeEnabled.hashCode()
        return result
    }

    /** Structural rules every stored or accepted group satisfies. */
    val isWellFormed: Boolean
        get() = groupID.size == GROUP_ID_LENGTH &&
            epoch in 1..MAX_EPOCH &&
            isValidName(name) &&
            members.size in 1..MAX_MEMBERS &&
            members.distinctBy { it.fingerprint }.size == members.size &&
            members.all { FINGERPRINT.matches(it.fingerprint) && it.signingKey.size == 32 } &&
            creator != null

    companion object {
        const val MAX_MEMBERS = 64
        const val MAX_GROUPS = 64
        const val MAX_UNSOLICITED_GROUPS_PER_CREATOR = 2
        const val MAX_UNSOLICITED_GROUPS = 8
        const val MAX_EPOCH = 0xffff_fffeL
        /** Largest jump accepted at once, so one state cannot exhaust the epoch space. */
        const val MAX_EPOCH_STEP = 1_024L
        const val MAX_NAME_LENGTH = 40
        const val MAX_NAME_UTF8_BYTES = 160
        const val GROUP_ID_LENGTH = 16
        const val KEY_LENGTH = 32
        /** How much of a member's fingerprint their messages carry as the sender's ID. */
        const val SENDER_ID_LENGTH = 16

        internal val FINGERPRINT = Regex("^[0-9a-f]{64}$")

        fun isValidName(name: String): Boolean =
            name.isNotBlank() &&
                characterCount(name.trim()) <= MAX_NAME_LENGTH &&
                name.toByteArray(Charsets.UTF_8).size <= MAX_NAME_UTF8_BYTES

        /** Counts what people see as one character, like iOS, so an emoji counts once. */
        private fun characterCount(text: String): Int {
            val boundaries = BreakIterator.getCharacterInstance(Locale.ROOT)
            boundaries.setText(text)
            return generateSequence { boundaries.next() }
                .takeWhile { it != BreakIterator.DONE }
                .count()
        }
    }
}

/** Maps group IDs to the conversation IDs used by the chat UI and message store. */
object GroupIds {
    private const val PREFIX = "group_"
    private val pattern = Regex("^group_[0-9a-f]{32}$")

    fun peerID(groupID: ByteArray): String {
        require(groupID.size == BitchatGroup.GROUP_ID_LENGTH)
        return PREFIX + groupID.hexEncodedString()
    }

    fun groupID(peerID: String): ByteArray? {
        val normalized = peerID.lowercase()
        if (!pattern.matches(normalized)) return null
        return normalized.removePrefix(PREFIX).dataFromHexString()
    }

    fun isGroup(peerID: String?): Boolean =
        peerID != null && pattern.matches(peerID.lowercase())
}

/** Decrypted content of a group message whose author signature has been verified. */
class GroupMessagePlaintext(
    val messageID: String,
    val senderSigningKey: ByteArray,
    val senderNickname: String,
    val timestampMs: Long,
    val content: String,
    /** Set only when the sender proved ownership of this Nostr key. */
    val senderNostrPubkeyHex: String?,
    /** Crew Mode pin and check-in, set only when the author signed them for this message. */
    val crew: CrewTelemetry? = null,
    /** Walkie PTT v1 metadata, set only when the author signed it for this message. */
    val walkiePtt: WalkiePttPayload? = null,
    /**
     * True whenever a Walkie PTT extension field (`0x0E` or `0x0F`) appeared in the decrypted
     * message, even if it failed validation, so fail-closed callers do not fall back to filename
     * heuristics on a rejected extension.
     */
    val hasWalkiePttExtension: Boolean = false
)

/** Proof that one person holds both an Ed25519 group signing key and a Nostr key. */
class SignedNostrBinding(
    val nostrPubkey: ByteArray,
    val ed25519Signature: ByteArray,
    val schnorrSignature: ByteArray
) {
    val nostrPubkeyHex: String get() = nostrPubkey.hexEncodedString()
}
