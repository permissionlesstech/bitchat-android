package com.bitchat.android.groups


data class GroupCommandResult(
    val success: Boolean,
    val message: String,
    /** The group the command created. */
    val conversationID: String? = null
)

/** Who sent a group state, as far as the transport could authenticate them. */
data class GroupStateSender(
    /** From the Noise session, or from the favorite who owns the Nostr key. */
    val fingerprint: String?,
    /** Set for states that arrived in a Nostr gift wrap. */
    val nostrPubkeyHex: String? = null
)

/**
 * Private groups: commands from the user, and states and messages from other members.
 *
 * Any admin can change the roster, and each change moves the group to a new epoch with a new key.
 * Not thread-safe; [GroupRuntime] runs everything on one thread.
 */
class GroupCoordinator(
    private val store: GroupStore,
    private val outbox: GroupOutbox,
    private val environment: GroupEnvironment,
    private val crewRadar: CrewRadarStore
) {
    private val keys = GroupKeyDelivery(store, environment)
    private val messages = GroupMessageDelivery(store, outbox, environment, crewRadar)
    private val inbox = GroupInbox(store, environment, crewRadar, onRouteLearned = messages::flush)

    /** Events that arrived while the key store was unavailable. */
    private val deferred = ArrayDeque<() -> Unit>()

    // Commands

    fun createGroup(rawName: String, invitees: List<String> = emptyList()): GroupCommandResult =
        whenReady {
            val name = rawName.trim()
            if (name.isEmpty()) return@whenReady error(GroupText.USAGE_CREATE)
            if (!BitchatGroup.isValidName(name)) return@whenReady error(GroupText.NAME_TOO_LONG)
            val fingerprint = environment.myFingerprint()
            val signingKey = environment.mySigningKey()
            if (fingerprint == null || signingKey == null) {
                return@whenReady error(GroupText.IDENTITY_NOT_READY)
            }
            val creator = GroupMember(
                fingerprint,
                signingKey,
                environment.nickname,
                environment.myNostrIdentity()?.publicKeyHex?.lowercase()
            )
            val group = store.create(name, creator)?.group
                ?: return@whenReady error(GroupText.CREATE_FAILED)
            if (invitees.isNotEmpty()) {
                // The group exists either way, so a failed invite is reported in its chat.
                invite(group.peerID, invitees).takeIf { !it.success }
                    ?.let { environment.addGroupSystemMessage(group.peerID, it.message) }
            }
            success(GroupText.CREATED, group.name).copy(conversationID = group.peerID)
        }

    /** Adds people by fingerprint. All of them join in the same epoch. */
    fun invite(conversationID: String?, fingerprints: List<String>): GroupCommandResult =
        asAdmin(conversationID) { record ->
            val contacts = environment.contacts().associateBy { it.fingerprint }
            val failures = mutableListOf<String>()
            val invited = mutableListOf<GroupMember>()
            fingerprints.distinct().forEach { fingerprint ->
                val contact = contacts[fingerprint]
                val problem = when {
                    contact == null -> environment.text(GroupText.CONTACT_UNAVAILABLE)
                    record.group.members.size + invited.size >= BitchatGroup.MAX_MEMBERS ->
                        environment.text(GroupText.FULL, BitchatGroup.MAX_MEMBERS)
                    else -> inviteProblem(contact, record.group)
                }
                if (problem != null) {
                    failures += problem
                } else {
                    invited += GroupMember(
                        fingerprint,
                        requireNotNull(requireNotNull(contact).signingKey),
                        contact.nickname,
                        contact.nostrPubkeyHex
                    )
                }
            }
            if (invited.isNotEmpty()) {
                val rotated = rotate(
                    record,
                    record.group.members + invited,
                    record.group.adminFingerprints,
                    invited.mapTo(HashSet()) { it.fingerprint }
                ) ?: return@asAdmin error(GroupText.ROTATE_FAILED)
                if (failures.isEmpty()) {
                    return@asAdmin success(
                        GroupText.INVITED,
                        invited.joinToString { it.nickname },
                        rotated.group.name
                    )
                }
            }
            GroupCommandResult(false, failures.joinToString("\n"))
        }

    /** `/group invite @name` or `@name#suffix`, where the suffix ends the person's fingerprint. */
    fun inviteByName(conversationID: String?, rawName: String): GroupCommandResult =
        asAdmin(conversationID) {
            val selector = MemberSelector.parse(rawName)
                ?: return@asAdmin error(GroupText.USAGE_INVITE)
            // Whoever replied to an invite chose their name, which may be that of someone we know.
            val matches = environment.contacts().filter {
                !it.isInviteReply && selector.matches(it.nickname, it.fingerprint)
            }
            when (matches.size) {
                0 -> error(GroupText.USER_NOT_FOUND, selector.nickname)
                1 -> invite(conversationID, listOf(matches.single().fingerprint))
                else -> error(
                    GroupText.NAME_AMBIGUOUS,
                    selector.nickname,
                    MemberSelector.choices(matches.map { it.nickname to it.fingerprint })
                )
            }
        }

    fun remove(conversationID: String?, fingerprint: String): GroupCommandResult =
        asAdmin(conversationID) { record ->
            val group = record.group
            val member = group.member(fingerprint)
                ?: return@asAdmin error(GroupText.NOT_A_MEMBER, fingerprint.takeLast(8))
            if (fingerprint == group.creatorFingerprint) {
                return@asAdmin error(GroupText.CANNOT_REMOVE_CREATOR)
            }
            if (fingerprint == environment.myFingerprint()) return@asAdmin leave(conversationID)
            val rotated = rotate(record, group.members - member, group.adminFingerprints)
                ?: return@asAdmin error(GroupText.ROTATE_FAILED)
            keys.notifyRemoved(member, rotated)
            success(GroupText.REMOVED_MEMBER, member.nickname)
        }

    fun removeByName(conversationID: String?, rawName: String): GroupCommandResult =
        asAdmin(conversationID) { record ->
            val selector = MemberSelector.parse(rawName)
                ?: return@asAdmin error(GroupText.USAGE_REMOVE)
            val matches = record.group.members.filter {
                selector.matches(it.nickname, it.fingerprint)
            }
            when (matches.size) {
                0 -> error(GroupText.NOT_A_MEMBER, selector.nickname)
                1 -> remove(conversationID, matches.single().fingerprint)
                else -> error(
                    GroupText.NAME_AMBIGUOUS,
                    selector.nickname,
                    MemberSelector.choices(matches.map { it.nickname to it.fingerprint })
                )
            }
        }

    /** Grants or withdraws the right to change the group. The founder always keeps it. */
    fun setAdmin(
        conversationID: String?,
        fingerprint: String,
        isAdmin: Boolean
    ): GroupCommandResult = asAdmin(conversationID) { record ->
        val group = record.group
        val member = group.member(fingerprint)
            ?: return@asAdmin error(GroupText.NOT_A_MEMBER, fingerprint.takeLast(8))
        if (fingerprint == group.creatorFingerprint) {
            return@asAdmin error(GroupText.CANNOT_DEMOTE_CREATOR)
        }
        if (group.isAdmin(fingerprint) != isAdmin) {
            val admins =
                if (isAdmin) group.adminFingerprints + fingerprint
                else group.adminFingerprints - fingerprint
            rotate(record, group.members, admins)
                ?: return@asAdmin error(GroupText.ROTATE_FAILED)
        }
        success(
            if (isAdmin) GroupText.PROMOTED else GroupText.DEMOTED,
            member.nickname
        )
    }

    fun leave(conversationID: String?): GroupCommandResult = whenReady {
        val group = conversationID?.let(store::group)
            ?: return@whenReady error(GroupText.OPEN_FIRST)
        if (!forget(group, group.epoch)) return@whenReady error(GroupText.LEAVE_FAILED)
        success(GroupText.LEFT, group.name)
    }

    fun list(): GroupCommandResult = whenReady {
        val groups = store.groups.value
        if (groups.isEmpty()) return@whenReady success(GroupText.NONE)
        val ownFingerprint = environment.myFingerprint()
        val lines = groups.map { group ->
            environment.text(
                if (group.creatorFingerprint == ownFingerprint) GroupText.LIST_OWN_LINE
                else GroupText.LIST_LINE,
                group.name,
                group.members.size,
                BitchatGroup.MAX_MEMBERS
            )
        }
        GroupCommandResult(
            true,
            (listOf(environment.text(GroupText.LIST_HEADER)) + lines).joinToString("\n")
        )
    }

    fun send(content: String, conversationID: String): Boolean {
        if (!load()) {
            environment.addGroupSystemMessage(
                conversationID, environment.text(GroupText.STILL_LOADING)
            )
            return false
        }
        return messages.send(content, conversationID)
    }

    /** Sends [content] for the message [messageID], which the conversation already shows. */
    fun sendPrepared(
        messageID: String,
        content: String,
        conversationID: String,
        walkiePtt: WalkiePttPayload? = null
    ): Boolean = load() && messages.sendPrepared(messageID, content, conversationID, walkiePtt)

    /** Sends our Crew Mode pin. It is never queued, so that it cannot go out late. */
    fun sendCrewLocation(
        conversationID: String,
        location: CrewLocationBeacon,
        viaRelays: Boolean = true
    ): Boolean = sendCrewLocationDetailed(conversationID, location, viaRelays).accepted

    internal fun sendCrewLocationDetailed(
        conversationID: String,
        location: CrewLocationBeacon,
        viaRelays: Boolean = true
    ): CrewPinDispatch = if (load()) {
        messages.sendCrewLocationDetailed(conversationID, location, viaRelays)
    } else {
        CrewPinDispatch.NOT_SENT
    }

    /**
     * Sends a Crew Mode check-in, with our pin if [location] is set. Without a pin it is queued
     * like any message. With one it is sent once, like a pin on its own.
     */
    fun sendCrewCheckIn(
        conversationID: String,
        status: CrewCheckInStatus,
        location: CrewLocationBeacon?,
        viaRelays: Boolean = true
    ): Boolean {
        if (!load()) {
            environment.addGroupSystemMessage(
                conversationID, environment.text(GroupText.STILL_LOADING)
            )
            return false
        }
        return messages.sendCrewCheckIn(conversationID, status, location, viaRelays)
    }

    fun markSeen(conversationID: String) {
        if (store.isReady) store.update(conversationID) { it.copy(isUnseen = false) }
    }

    // Events

    fun onMessage(payload: ByteArray, viaNostr: Boolean) = whenLoaded {
        inbox.onMessage(payload, viaNostr)
    }

    fun onState(sender: GroupStateSender, kind: PendingState, payload: ByteArray) = whenLoaded {
        val request = if (kind == PendingState.KEY_UPDATE) GroupKeySyncRequest.decode(payload)
        else null
        if (request != null) {
            resolveSender(sender, store.group(GroupIds.peerID(request.groupID)))
                ?.let { keys.onKeySyncRequest(request, it) }
        } else {
            applyState(sender, kind, payload)
        }
    }

    /**
     * A member's Noise session came up, or they came back into range. Hands over whatever we owe
     * each other, including what may have been lost on the way last time.
     */
    fun onPeerConnected(fingerprint: String) = whenLoaded {
        if (environment.isBlocked(fingerprint)) return@whenLoaded
        keys.onPeerConnected(fingerprint)
        inbox.onPeerConnected(fingerprint)
        messages.onPeerConnected(fingerprint)
        messages.flush()
    }

    /**
     * Offers everything that is still owed, after a route may have opened. Keys go first, so that
     * a returning member can open the messages that follow.
     */
    fun flush() = whenLoaded {
        keys.flush()
        messages.flush()
    }

    fun onRelaysDisconnected() {
        keys.onRelaysDisconnected()
        messages.onRelaysDisconnected()
    }

    /** Opens the stores if the device allows it and handles what arrived in the meantime. */
    fun load(): Boolean {
        if (store.isReady) return true
        if (!store.load()) return false
        outbox.load()
        while (true) (deferred.removeFirstOrNull() ?: break)()
        return true
    }

    fun wipe(): Boolean {
        deferred.clear()
        crewRadar.wipe()
        inbox.clear()
        store.groups.value.forEach { keys.removeGroup(it.peerID) }
        keys.onRelaysDisconnected()
        messages.forgetIdentity()
        val outboxWiped = outbox.wipe()
        return store.wipe() && outboxWiped
    }

    private fun applyState(sender: GroupStateSender, kind: PendingState, payload: ByteArray) {
        val state = GroupStatePayload.decode(payload) ?: return
        val conversationID = state.group.peerID
        val existing = store.record(conversationID)

        val senderFingerprint = resolveSender(sender, existing?.group) ?: return
        if (senderFingerprint != state.signerFingerprint) return
        if (environment.isBlocked(senderFingerprint)) return
        if (!state.verify(existing?.group)) return

        val key = GroupKey(state.key)
        if (existing != null) {
            // Verification alone proves that a current admin signed this. An admin still must not
            // replace the founder, and an old state must not undo a newer one.
            if (!existing.group.hasSameCreator(state.group)) return
            val step = state.group.epoch - existing.group.epoch
            if (step !in 0..BitchatGroup.MAX_EPOCH_STEP) return
            // Two admins changed the group at once. Everyone keeps the smaller key.
            if (step == 0L && key > existing.key) return
            // A repeat with the same epoch and key cannot alter membership, admins, or metadata.
            if (step == 0L && key == existing.key) {
                if (senderFingerprint in existing.pending &&
                    existing.group.matchesSameKeyState(state.group)
                ) {
                    store.update(conversationID) { it.copy(pending = it.pending - senderFingerprint) }
                }
                return
            }
        } else {
            val departedEpoch = store.departedEpoch(conversationID)
            if (departedEpoch != null &&
                (kind != PendingState.INVITE || state.group.epoch <= departedEpoch)
            ) {
                return
            }
        }

        val ownFingerprint = environment.myFingerprint() ?: return
        if (!state.group.isMember(ownFingerprint)) {
            if (existing == null) return
            val wasViewing = environment.isViewing(existing.group.peerID)
            forget(existing.group, state.group.epoch, isRemoteRemoval = true)
            environment.addSystemMessage(
                environment.text(GroupText.REMOVED_FROM, existing.group.name)
            )
            if (!wasViewing) {
                environment.notifyGroupRemoved(existing.group.peerID, existing.group.name)
            }
            return
        }
        // Reserved exclusively for removal notices so an active state can never collide with one.
        if (key == GroupKeyDelivery.REMOVAL_NOTICE_KEY) return

        val candidate = state.group.copy(
            name = state.group.name.trim(),
            members = environment.withKnownRoutes(state.group.members, existing)
        )
        val accepted = store.accept(candidate, key) ?: return
        if (existing != null && existing.group.epoch == accepted.group.epoch &&
            existing.key != key
        ) {
            messages.discardSuperseded(conversationID)
        }
        store.update(conversationID) {
            // The sender evidently has this state, and only admins hand out states.
            it.copy(
                pending = if (it.group.isAdmin(ownFingerprint)) it.pending - senderFingerprint
                else emptyMap()
            )
        }
        if (existing == null) {
            announceMembership(accepted.group, senderFingerprint)
        } else {
            val wasAdmin = existing.group.isAdmin(ownFingerprint)
            val isNowAdmin = accepted.group.isAdmin(ownFingerprint)
            if (wasAdmin != isNowAdmin) {
                environment.addGroupSystemMessage(
                    conversationID,
                    environment.text(
                        if (isNowAdmin) GroupText.SELF_PROMOTED else GroupText.SELF_DEMOTED
                    )
                )
                if (!environment.isViewing(conversationID)) {
                    environment.notifyGroupAdminChanged(conversationID, accepted.group.name, isNowAdmin)
                }
            }
        }
        crewRadar.retainMembers(
            conversationID, accepted.group.members.mapTo(HashSet()) { it.fingerprint }
        )
        inbox.onStateAccepted(conversationID)
        keys.onRosterChanged(accepted.group)
        keys.flush(conversationID)
        messages.flush()
    }

    private fun announceMembership(group: BitchatGroup, inviterFingerprint: String) {
        val inviter = group.member(inviterFingerprint)?.nickname.orEmpty().ifBlank { "?" }
        val notice = environment.text(GroupText.JOINED, group.name, inviter)
        environment.addSystemMessage(notice)
        environment.notifyGroupInvite(group.peerID, group.name, notice)
    }

    /**
     * Fingerprint of whoever sent a state or key request. A Nostr sender who is not a favorite is
     * recognized only as a member of a group we already have, by their Nostr key in its roster.
     */
    private fun resolveSender(sender: GroupStateSender, group: BitchatGroup?): String? =
        sender.fingerprint ?: sender.nostrPubkeyHex?.let { pubkeyHex ->
            group?.members?.firstOrNull { it.nostrPubkeyHex == pubkeyHex }?.fingerprint
        }

    private fun rotate(
        record: GroupRecord,
        members: List<GroupMember>,
        admins: List<String>,
        invited: Set<String> = emptySet()
    ): GroupRecord? {
        val ownFingerprint = environment.myFingerprint() ?: return null
        val rotated = store.rotate(
            record.group.peerID,
            environment.withKnownRoutes(members, record),
            admins,
            ownFingerprint,
            invited
        ) ?: return null
        crewRadar.retainMembers(
            rotated.group.peerID, rotated.group.members.mapTo(HashSet()) { it.fingerprint }
        )
        keys.onRosterChanged(rotated.group)
        keys.flush(rotated.group.peerID)
        messages.flush()
        return rotated
    }

    private fun forget(
        group: BitchatGroup,
        throughEpoch: Long,
        isRemoteRemoval: Boolean = false
    ): Boolean {
        val conversationID = group.peerID
        if (!store.remove(conversationID, throughEpoch, isRemoteRemoval)) return false
        environment.cancelPendingNostr(conversationID)
        messages.removeGroup(conversationID)
        keys.removeGroup(conversationID)
        inbox.removeGroup(conversationID)
        crewRadar.removeGroup(conversationID)
        environment.deleteConversation(conversationID)
        return true
    }

    private fun inviteProblem(contact: GroupContact, group: BitchatGroup): String? = when {
        group.isMember(contact.fingerprint) ->
            environment.text(GroupText.ALREADY_MEMBER, contact.nickname)
        contact.groupSupport == GroupSupport.UNSUPPORTED ->
            environment.text(GroupText.NOT_SUPPORTED, contact.nickname)
        contact.groupSupport == GroupSupport.UNKNOWN || contact.signingKey?.size != 32 ->
            environment.text(GroupText.SUPPORT_UNKNOWN, contact.nickname)
        !contact.isReachable ->
            environment.text(GroupText.NOT_REACHABLE, contact.nickname)
        else -> null
    }

    private fun asAdmin(
        conversationID: String?,
        action: (GroupRecord) -> GroupCommandResult
    ): GroupCommandResult = whenReady {
        val record = conversationID?.let(store::record)
            ?: return@whenReady error(GroupText.OPEN_FIRST)
        val ownFingerprint = environment.myFingerprint()
            ?: return@whenReady error(GroupText.IDENTITY_NOT_READY)
        if (!record.group.isAdmin(ownFingerprint)) {
            return@whenReady error(GroupText.ADMINS_ONLY)
        }
        action(record)
    }

    private fun whenReady(action: () -> GroupCommandResult): GroupCommandResult =
        if (load()) action() else error(GroupText.STILL_LOADING)

    private fun whenLoaded(action: () -> Unit) {
        if (load()) return action()
        if (deferred.size >= MAX_DEFERRED) deferred.removeFirst()
        deferred.addLast(action)
    }

    private fun success(id: GroupText, vararg arguments: Any) =
        GroupCommandResult(true, environment.text(id, *arguments))

    private fun error(id: GroupText, vararg arguments: Any) =
        GroupCommandResult(false, environment.text(id, *arguments))

    private fun BitchatGroup.matchesSameKeyState(other: BitchatGroup): Boolean =
        name == other.name.trim() &&
            adminFingerprints == other.adminFingerprints &&
            crewModeEnabled == other.crewModeEnabled &&
            members.size == other.members.size &&
            members.zip(other.members).all { (a, b) ->
                a.fingerprint == b.fingerprint &&
                    a.signingKey.contentEquals(b.signingKey) &&
                    a.nickname == b.nickname
            }

    private companion object {
        const val MAX_DEFERRED = 64
    }
}

/** `@name` or `@name#suffix`, for telling apart people who use the same name. */
class MemberSelector private constructor(val nickname: String, private val suffix: String) {
    fun matches(nickname: String, fingerprint: String): Boolean =
        nickname.equals(this.nickname, ignoreCase = true) && fingerprint.endsWith(suffix)

    companion object {
        private val SUFFIX = Regex("^[0-9a-f]{4,64}$")

        fun parse(raw: String): MemberSelector? {
            val text = raw.trim().removePrefix("@")
            val nickname = text.substringBeforeLast('#')
            val suffix = text.substringAfterLast('#', "").lowercase()
            if (nickname.isEmpty()) return null
            if ('#' in text && !SUFFIX.matches(suffix)) return null
            return MemberSelector(nickname, suffix)
        }

        fun choices(people: List<Pair<String, String>>): String =
            people.joinToString { (nickname, fingerprint) -> "@$nickname#${fingerprint.takeLast(8)}" }
    }
}
