package com.bitchat.android.groups

import java.security.SecureRandom
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** How a member should receive the current group state. */
enum class PendingState { INVITE, KEY_UPDATE }

/** A Nostr key whose ownership a member proved with both of their keys. */
data class VerifiedRoute(val signingKeyHex: String, val nostrPubkeyHex: String)

/** Everything kept for one group. */
data class GroupRecord(
    val group: BitchatGroup,
    val key: GroupKey,
    /** Someone else added us and we have not written to the group yet. Counts towards a quota. */
    val isUnsolicited: Boolean = false,
    /** Joined but never opened, so the conversation list can point it out. */
    val isUnseen: Boolean = false,
    /** Members who are still owed the current state, by fingerprint. */
    val pending: Map<String, PendingState> = emptyMap(),
    val verifiedRoutes: Map<String, VerifiedRoute> = emptyMap(),
    /** When this device created or joined the group. Zero for groups stored before this existed. */
    val addedAtMs: Long = 0,
    /** Keys this group used before, the latest first, to understand members who missed the change. */
    val retiredKeys: List<RetiredGroupKey> = emptyList(),
    /** We let this crew find us: our beacons go out until this is turned off. */
    val isFindable: Boolean = false,
    /** True when this join superseded a protected departure, keeping future removals protected. */
    val wasProtectedAtJoin: Boolean = false
) {
    /** Moves on to [group] and [key], and keeps the key it replaces for a while. */
    internal fun withKey(group: BitchatGroup, key: GroupKey, nowMs: Long): GroupRecord = copy(
        group = group,
        key = key,
        retiredKeys = if (key == this.key && group.epoch == this.group.epoch) {
            retiredKeys
        } else {
            (listOf(RetiredGroupKey(this.group.epoch, this.key, nowMs)) + retiredKeys)
                .filter { nowMs - it.retiredAtMs in 0..RetiredGroupKey.MAX_AGE_MS }
                .take(RetiredGroupKey.MAX_COUNT)
        }
    )
}

/** A group key that was replaced at [retiredAtMs]. Opens beacons only, never messages. */
data class RetiredGroupKey(val epoch: Long, val key: GroupKey, val retiredAtMs: Long) {
    companion object {
        /** Whoever is away for longer has to come back before their beacons are understood again. */
        const val MAX_AGE_MS = 7 * 24 * 60 * 60_000L
        const val MAX_COUNT = 4
    }
}

/** Group key with value equality. */
class GroupKey(val bytes: ByteArray) : Comparable<GroupKey> {
    init {
        require(bytes.size == BitchatGroup.KEY_LENGTH)
    }

    override fun equals(other: Any?) = other is GroupKey && bytes.contentEquals(other.bytes)
    override fun hashCode() = bytes.contentHashCode()
    override fun toString() = "GroupKey"

    /** Unsigned lexicographic order, which settles concurrent rotations the same way on iOS. */
    override fun compareTo(other: GroupKey): Int {
        for (index in bytes.indices) {
            val difference = (bytes[index].toInt() and 0xff) - (other.bytes[index].toInt() and 0xff)
            if (difference != 0) return difference
        }
        return 0
    }
}

data class GroupSnapshot(
    /** By conversation ID. */
    val records: Map<String, GroupRecord> = emptyMap(),
    /** Last epoch of groups we left, participated in, or rejoined after a protected departure. */
    val departedEpochs: Map<String, Long> = emptyMap(),
    /** Last epoch of brand-new unsolicited groups removed remotely. Evictable by churn. */
    val unsolicitedDepartedEpochs: Map<String, Long> = emptyMap(),
    /** [founderDigest] of departed groups. Departures recorded before this existed have none. */
    val departedFounders: Map<String, String> = emptyMap()
)

/**
 * Durable record of the private groups on this device.
 *
 * Each change is written to the vault as one snapshot before it becomes visible. Keys, rosters and
 * pending deliveries therefore never disagree after a crash. Calls that change anything must come
 * from one thread at a time; [GroupRuntime] provides it. The flows may be read from anywhere.
 */
class GroupStore internal constructor(
    private val vault: GroupVault,
    private val nowMs: () -> Long = System::currentTimeMillis
) {
    private val random = SecureRandom()

    @Volatile
    private var snapshot = GroupSnapshot()

    @Volatile
    var isReady = false
        private set

    private val _groups = MutableStateFlow<List<BitchatGroup>>(emptyList())
    val groups: StateFlow<List<BitchatGroup>> = _groups.asStateFlow()

    private val _unseenGroupIDs = MutableStateFlow<Set<String>>(emptySet())
    /** Conversation IDs of groups we were added to and have not opened. */
    val unseenGroupIDs: StateFlow<Set<String>> = _unseenGroupIDs.asStateFlow()

    private val _groupAddedAtMs = MutableStateFlow<Map<String, Long>>(emptyMap())
    /** When each group was created or joined here, by conversation ID. Zero if not known. */
    val groupAddedAtMs: StateFlow<Map<String, Long>> = _groupAddedAtMs.asStateFlow()

    private val _findableGroupIDs = MutableStateFlow<Set<String>>(emptySet())
    /** Conversation IDs of the crews we let find us. */
    val findableGroupIDs: StateFlow<Set<String>> = _findableGroupIDs.asStateFlow()

    /** Returns false while the key store is unavailable. Safe to call again. */
    fun load(): Boolean {
        if (isReady) return true
        val restored = when (val contents = vault.load()) {
            is GroupVault.Contents.Data -> GroupStorageCoding.decodeGroups(contents.bytes)
            GroupVault.Contents.Empty -> GroupSnapshot()
            GroupVault.Contents.Unavailable -> return false
        }
        isReady = true
        publish(restored)
        return true
    }

    fun group(conversationID: String): BitchatGroup? = record(conversationID)?.group

    internal fun record(conversationID: String): GroupRecord? = snapshot.records[conversationID]

    internal val records: Collection<GroupRecord> get() = snapshot.records.values

    internal fun departedEpoch(conversationID: String): Long? {
        val current = snapshot
        val protectedEpoch = current.departedEpochs[conversationID]
        val unsolicitedEpoch = current.unsolicitedDepartedEpochs[conversationID]
        return when {
            protectedEpoch == null -> unsolicitedEpoch
            unsolicitedEpoch == null -> protectedEpoch
            else -> maxOf(protectedEpoch, unsolicitedEpoch)
        }
    }

    /**
     * Whether [group] may be stored after we left it or were removed. It follows the rules of a
     * group we still have: the founder stays the same, and the epoch is newer by at most
     * [BitchatGroup.MAX_EPOCH_STEP]. Who sends the invite does not matter.
     */
    internal fun mayReturn(group: BitchatGroup): Boolean {
        val departedEpoch = departedEpoch(group.peerID) ?: return true
        val founder = snapshot.departedFounders[group.peerID]
        return (founder == null || founder == group.founderDigest()) &&
            group.epoch - departedEpoch in 1..BitchatGroup.MAX_EPOCH_STEP
    }

    internal fun create(name: String, creator: GroupMember): GroupRecord? {
        if (snapshot.records.size >= BitchatGroup.MAX_GROUPS) return null
        val group = BitchatGroup(
            randomBytes(BitchatGroup.GROUP_ID_LENGTH),
            name.trim(),
            epoch = 1,
            listOf(creator),
            creator.fingerprint
        )
        if (!group.isWellFormed) return null
        return GroupRecord(group, newKey(), addedAtMs = nowMs()).takeIf(::save)
    }

    /**
     * Moves a group to the next epoch with a fresh key and a new roster. Everyone except
     * [ownFingerprint] is recorded as owed the new state in the same write.
     */
    internal fun rotate(
        conversationID: String,
        members: List<GroupMember>,
        admins: List<String>,
        ownFingerprint: String,
        invited: Set<String> = emptySet()
    ): GroupRecord? {
        val current = record(conversationID) ?: return null
        val remainingAdmins = admins.distinct().filter { admin ->
            members.any { it.fingerprint == admin }
        }
        val group = current.group.copy(
            epoch = current.group.epoch + 1,
            members = members,
            adminFingerprints = remainingAdmins.ifEmpty { listOf(current.group.creatorFingerprint) }
        )
        if (!group.isWellFormed) return null
        val pending = members.map { it.fingerprint }.filter { it != ownFingerprint }.associateWith {
            // Someone who never received their invite must not be sent a key update instead.
            if (it in invited || current.pending[it] == PendingState.INVITE) PendingState.INVITE
            else PendingState.KEY_UPDATE
        }
        return current.withKey(group, newKey(), nowMs()).copy(
            isUnsolicited = false,
            pending = pending
        ).reconciled().takeIf(::save)
    }

    /** Stores a state whose signature and authority the caller has checked. */
    internal fun accept(group: BitchatGroup, key: GroupKey): GroupRecord? {
        if (!group.isWellFormed) return null
        val current = record(group.peerID)
        if (current == null && !hasRoomFor(group)) return null
        val accepted = current?.withKey(group, key, nowMs())?.reconciled()
            ?: GroupRecord(
                group,
                key,
                isUnsolicited = true,
                isUnseen = true,
                addedAtMs = nowMs(),
                wasProtectedAtJoin = group.peerID in snapshot.departedEpochs
            )
        return accepted.takeIf(::save)
    }

    internal fun update(
        conversationID: String,
        transform: (GroupRecord) -> GroupRecord
    ): GroupRecord? {
        val current = record(conversationID) ?: return null
        val updated = transform(current)
        return if (updated == current || save(updated)) updated else null
    }

    internal fun remove(
        conversationID: String,
        throughEpoch: Long,
        isRemoteRemoval: Boolean = false
    ): Boolean {
        val current = snapshot.records[conversationID]
        val protectedEpoch = snapshot.departedEpochs[conversationID]
        val unsolicitedEpoch = snapshot.unsolicitedDepartedEpochs[conversationID]
        val nextEpoch = maxOf(protectedEpoch ?: 0L, unsolicitedEpoch ?: 0L, throughEpoch)
        val isProtected = !isRemoteRemoval ||
            current == null ||
            !current.isUnsolicited ||
            current.wasProtectedAtJoin ||
            protectedEpoch != null

        val departed: Map<String, Long>
        val unsolicitedDeparted: Map<String, Long>
        if (isProtected) {
            departed = putBounded(snapshot.departedEpochs, conversationID, nextEpoch)
            unsolicitedDeparted = if (unsolicitedEpoch != null) {
                snapshot.unsolicitedDepartedEpochs - conversationID
            } else {
                snapshot.unsolicitedDepartedEpochs
            }
        } else {
            departed = snapshot.departedEpochs
            unsolicitedDeparted = putBounded(
                snapshot.unsolicitedDepartedEpochs, conversationID, nextEpoch
            )
        }
        return commit(
            snapshot.copy(
                records = snapshot.records - conversationID,
                departedEpochs = departed,
                unsolicitedDepartedEpochs = unsolicitedDeparted,
                departedFounders = current?.group?.founderDigest()
                    ?.let { snapshot.departedFounders + (conversationID to it) }
                    ?: snapshot.departedFounders
            )
        )
    }

    /**
     * Records that [member] proved they own [nostrPubkeyHex]. Returns false if nothing changed,
     * or if another member already proved ownership of the same key.
     */
    internal fun recordVerifiedRoute(
        conversationID: String,
        member: GroupMember,
        nostrPubkeyHex: String
    ): Boolean {
        val current = record(conversationID) ?: return false
        if (!current.group.members.contains(member)) return false
        val route = VerifiedRoute(member.signingKey.toHexKey(), nostrPubkeyHex)
        if (current.verifiedRoutes[member.fingerprint] == route) return false
        if (current.verifiedRoutes.any { (fingerprint, other) ->
                fingerprint != member.fingerprint && other.nostrPubkeyHex == nostrPubkeyHex
            }
        ) {
            return false
        }
        val members = current.group.members.map {
            when {
                it.fingerprint == member.fingerprint -> it.copy(nostrPubkeyHex = nostrPubkeyHex)
                // An unproven claim to the same key was wrong.
                it.nostrPubkeyHex == nostrPubkeyHex -> it.copy(nostrPubkeyHex = null)
                else -> it
            }
        }
        return save(
            current.copy(
                group = current.group.copy(members = members),
                verifiedRoutes = current.verifiedRoutes + (member.fingerprint to route)
            )
        )
    }

    /** Erases everything, whether or not the store could ever be opened. */
    fun wipe(): Boolean {
        publish(GroupSnapshot())
        val wiped = vault.wipe()
        isReady = true
        return wiped
    }

    private fun hasRoomFor(group: BitchatGroup): Boolean {
        if (snapshot.records.size >= BitchatGroup.MAX_GROUPS) return false
        val unsolicited = records.filter { it.isUnsolicited }
        return unsolicited.size < BitchatGroup.MAX_UNSOLICITED_GROUPS &&
            unsolicited.count { it.group.creatorFingerprint == group.creatorFingerprint } <
            BitchatGroup.MAX_UNSOLICITED_GROUPS_PER_CREATOR
    }

    private fun save(record: GroupRecord): Boolean {
        val id = record.group.peerID
        val epoch = record.group.epoch
        fun Map<String, Long>.withoutOlder(): Map<String, Long> =
            if ((this[id] ?: Long.MAX_VALUE) < epoch) this - id else this
        return commit(
            snapshot.copy(
                records = snapshot.records + (id to record),
                departedEpochs = snapshot.departedEpochs.withoutOlder(),
                unsolicitedDepartedEpochs = snapshot.unsolicitedDepartedEpochs.withoutOlder()
            )
        )
    }

    private fun putBounded(
        existing: Map<String, Long>,
        conversationID: String,
        epoch: Long
    ): Map<String, Long> = LinkedHashMap(existing).apply {
        remove(conversationID)
        this[conversationID] = epoch
        while (size > MAX_DEPARTED) remove(keys.first())
    }

    private fun commit(changed: GroupSnapshot): Boolean {
        // A founder is kept exactly as long as the departure it belongs to.
        val next = changed.copy(
            departedFounders = changed.departedFounders.filterKeys {
                it in changed.departedEpochs || it in changed.unsolicitedDepartedEpochs
            }
        )
        if (!isReady || !vault.save(GroupStorageCoding.encodeGroups(next))) return false
        publish(next)
        return true
    }

    private fun publish(next: GroupSnapshot) {
        snapshot = next
        // Before the groups, so that a new group is never listed without its time.
        _groupAddedAtMs.value = next.records.mapValues { it.value.addedAtMs }
        _groups.value = next.records.values.map { it.group }
        _findableGroupIDs.value = next.records.filterValues { it.isFindable }.keys.toSet()
        _unseenGroupIDs.value = next.records.filterValues { it.isUnseen }.keys
    }

    private fun newKey() = GroupKey(randomBytes(BitchatGroup.KEY_LENGTH))

    private fun randomBytes(size: Int) = ByteArray(size).also(random::nextBytes)

    companion object {
        internal const val MAX_DEPARTED = BitchatGroup.MAX_GROUPS * 2
    }
}

/**
 * The founder's fingerprint and signing key as a digest bound to the group ID. It is enough to
 * recognize the founder, and it does not list who founded a group we are no longer in.
 */
private fun BitchatGroup.founderDigest(): String? = creator?.let {
    sha256(
        concat(
            "bitchat-group-creator-v1".toByteArray(),
            groupID,
            it.fingerprint.toByteArray(),
            it.signingKey
        )
    ).toHexKey()
}

/** Drops pending deliveries and route proofs that no longer match the roster. */
private fun GroupRecord.reconciled(): GroupRecord = copy(
    pending = pending.filterKeys(group::isMember),
    verifiedRoutes = verifiedRoutes.filter { (fingerprint, route) ->
        group.member(fingerprint)?.signingKey?.toHexKey() == route.signingKeyHex
    }
)
