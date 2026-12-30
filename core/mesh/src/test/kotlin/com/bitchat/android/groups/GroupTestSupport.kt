package com.bitchat.android.groups

import com.bitchat.android.model.BitchatMessage
import com.bitchat.android.model.DeliveryStatus
import com.bitchat.android.nostr.NostrCrypto
import com.bitchat.android.nostr.NostrKeys
import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import kotlinx.coroutines.test.TestScope
import org.bouncycastle.crypto.signers.Ed25519Signer

private class TestNostrKeys(
    override val privateKeyHex: String,
    override val publicKeyHex: String
) : NostrKeys

/** Synthetic person with keys derived from a small number, the same way as in the iOS vectors. */
internal class TestPerson(val number: Int) {
    private val privateKey = Ed25519PrivateKeyParameters(ByteArray(32) { number.toByte() }, 0)
    val signingKey: ByteArray = privateKey.generatePublicKey().encoded
    val fingerprint: String = sha256(ByteArray(32) { (number + 0x80).toByte() }).hexEncodedString()
    val nickname = "member-$number"
    val nostr: NostrKeys = ByteArray(32) { (number + 0x10).toByte() }.hexEncodedString().let {
        TestNostrKeys(it, NostrCrypto.derivePublicKey(it))
    }

    fun member(withRoute: Boolean = false) = GroupMember(
        fingerprint, signingKey, nickname, nostr.publicKeyHex.takeIf { withRoute }
    )

    fun sign(data: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, privateKey)
        update(data, 0, data.size)
        generateSignature()
    }
}

internal fun iosVector(name: String): ByteArray = requireNotNull(
    TestPerson::class.java.getResource("/groups/ios-$name.hex")
).readText().trim().dataFromHexString()!!

internal class MemoryVault : GroupVault {
    var bytes: ByteArray? = null
    var isAvailable = true
    var failsWrites = false
    var writes = 0

    override fun load(): GroupVault.Contents = when {
        !isAvailable -> GroupVault.Contents.Unavailable
        else -> bytes?.let { GroupVault.Contents.Data(it) } ?: GroupVault.Contents.Empty
    }

    override fun save(bytes: ByteArray): Boolean {
        if (!isAvailable || failsWrites) return false
        this.bytes = bytes
        writes += 1
        return true
    }

    override fun wipe(): Boolean {
        bytes = null
        return true
    }
}

/**
 * Several phones with a shared clock. Mesh links and relay connections can be switched on and off.
 * Nothing is delivered until [run], so that callbacks arrive later, as they do in the app.
 */
internal class TestNetwork {
    var nowMs = 1_700_000_000_000L
    private val queue = ArrayDeque<() -> Unit>()
    private val timers = mutableListOf<Pair<Long, () -> Unit>>()
    private val links = mutableSetOf<Set<TestPhone>>()
    val phones = mutableListOf<TestPhone>()

    /** Phones whose mesh session went stale: what is sent to them over it is lost. */
    val staleSessions = mutableSetOf<TestPhone>()

    /** Phones whose link drops whatever is broadcast to them. */
    val lossyLinks = mutableSetOf<TestPhone>()

    /** Whether relays accept events. A refused event is not delivered. */
    var relaysAccept = true
    /** Relays keep events for phones that are offline. */
    private val mailbox = mutableListOf<Pair<String, (TestPhone) -> Unit>>()

    fun phone(number: Int, onNostr: Boolean = false) =
        TestPhone(this, TestPerson(number)).also {
            it.isOnNostr = onNostr
            phones += it
        }

    fun later(action: () -> Unit) = queue.addLast(action)

    fun run() {
        while (true) (queue.removeFirstOrNull() ?: break)()
    }

    fun schedule(delayMs: Long, action: () -> Unit): GroupEnvironment.Cancellable {
        val timer = nowMs + delayMs to action
        timers += timer
        return GroupEnvironment.Cancellable { timers.removeAll { it === timer } }
    }

    fun advance(durationMs: Long) {
        val endMs = nowMs + durationMs
        while (true) {
            val next = timers.filter { it.first <= endMs }.minByOrNull { it.first } ?: break
            timers.remove(next)
            nowMs = next.first
            next.second()
            run()
        }
        nowMs = endMs
    }

    fun link(a: TestPhone, b: TestPhone) {
        links += setOf(a, b)
        a.coordinator.onPeerConnected(b.person.fingerprint)
        b.coordinator.onPeerConnected(a.person.fingerprint)
        run()
    }

    fun unlink(a: TestPhone, b: TestPhone) {
        links -= setOf(a, b)
    }

    fun isLinked(a: TestPhone, fingerprint: String) =
        links.any { pair -> a in pair && pair.any { it !== a && it.person.fingerprint == fingerprint } }

    fun neighbours(phone: TestPhone) = phones.filter { setOf(phone, it) in links }

    fun publish(
        pubkeyHex: String,
        onResult: (Boolean) -> Unit,
        deliveryGuard: () -> Boolean = { true },
        deliver: (TestPhone) -> Unit
    ) {
        val isAccepted = relaysAccept
        if (isAccepted) {
            val recipient = phones.firstOrNull {
                it.person.nostr.publicKeyHex == pubkeyHex && it.isOnNostr
            }
            if (recipient != null) {
                later { if (deliveryGuard()) deliver(recipient) }
            } else {
                mailbox += pubkeyHex to deliver
            }
        }
        later { onResult(isAccepted && deliveryGuard()) }
    }

    fun connectRelays(phone: TestPhone) {
        phone.isOnNostr = true
        val mine = mailbox.filter { it.first == phone.person.nostr.publicKeyHex }
        mailbox -= mine.toSet()
        mine.forEach { later { it.second(phone) } }
        phone.coordinator.flush()
        run()
    }

    fun disconnectRelays(phone: TestPhone) {
        phone.isOnNostr = false
        phone.coordinator.onRelaysDisconnected()
        run()
    }

    /** Creates a relay-connected group founded by [founder] with mutual-favorite [members]. */
    fun relayTrip(founder: TestPhone, vararg members: TestPhone): String {
        (listOf(founder) + members).forEach(::connectRelays)
        members.forEach {
            founder.environment.favorites += it.person.fingerprint
            it.environment.favorites += founder.person.fingerprint
        }
        val group = requireNotNull(founder.coordinator.createGroup("Trip").conversationID)
        check(founder.coordinator.invite(group, members.map { it.person.fingerprint }).success)
        run()
        return group
    }
}

internal class TestPhone(private val network: TestNetwork, val person: TestPerson) {
    val groupVault = MemoryVault()
    val outboxVault = MemoryVault()
    val environment = TestEnvironment(network, this)
    var isOnNostr = false
    lateinit var store: GroupStore
        private set
    lateinit var outbox: GroupOutbox
        private set
    lateinit var coordinator: GroupCoordinator
        private set
    /** Its expiry timer never runs here: what has expired is left out when read. */
    lateinit var crewRadar: CrewRadarStore
        private set

    init {
        restart()
    }

    /** Drops everything that is only in memory. Messages are kept by another part of the app. */
    fun restart() {
        store = GroupStore(groupVault)
        outbox = GroupOutbox(outboxVault)
        crewRadar = CrewRadarStore(TestScope(), clock = { network.nowMs })
        coordinator = GroupCoordinator(store, outbox, environment, crewRadar)
        coordinator.load()
    }

    val group: BitchatGroup get() = store.groups.value.single()
    val record: GroupRecord get() = requireNotNull(store.record(group.peerID))

    fun knows(vararg others: TestPhone) = apply {
        others.forEach { other ->
            environment.people[other.person.fingerprint] = other.person
        }
    }

    fun texts(conversationID: String): List<String> = environment.messages[conversationID]
        .orEmpty().filter { !it.isAppNotice }.map { it.content }

    fun status(content: String): DeliveryStatus? = environment.messages.values.flatten()
        .first { it.content == content }
        .let { environment.statuses[it.id] ?: it.deliveryStatus }
}

internal class SentState(val kind: PendingState, val payload: ByteArray, val to: String)

internal data class GroupInviteNotification(
    val conversationID: String,
    val groupName: String,
    val notice: String
)

internal data class GroupRemovedNotification(
    val conversationID: String,
    val groupName: String
)

internal data class GroupAdminNotification(
    val conversationID: String,
    val groupName: String,
    val isNowAdmin: Boolean
)

internal data class CrewCheckInNotification(
    val conversationID: String,
    val groupName: String,
    val senderNickname: String,
    val senderFingerprint: String,
    val checkIn: CrewCheckInPayload,
    val hasLocation: Boolean
)

internal data class InternetWalkieVoiceEvent(
    val conversationID: String,
    val groupName: String,
    val message: BitchatMessage,
    val walkiePtt: WalkiePttPayload?,
    val viaNostr: Boolean,
    val isUnsolicitedGroup: Boolean,
    val senderFingerprint: String? = null
)

internal class TestEnvironment(
    private val network: TestNetwork,
    private val phone: TestPhone
) : GroupEnvironment {
    val people = linkedMapOf<String, TestPerson>()
    val groupSupport = mutableMapOf<String, GroupSupport>()
    /** Fingerprints of favorites, whose Nostr key is known without any group. */
    val favorites = mutableSetOf<String>()
    /** Fingerprints of people who answered an invite and are no favorites. */
    val inviteReplies = mutableSetOf<String>()
    val blocked = mutableSetOf<String>()
    val blockedNostrPubkeys = mutableSetOf<String>()
    val messages = mutableMapOf<String, MutableList<BitchatMessage>>()
    val statuses = mutableMapOf<String, DeliveryStatus>()
    val systemMessages = mutableListOf<String>()
    val notifications = mutableListOf<String>()
    val groupInviteNotifications = mutableListOf<GroupInviteNotification>()
    val groupRemovedNotifications = mutableListOf<GroupRemovedNotification>()
    val groupAdminNotifications = mutableListOf<GroupAdminNotification>()
    val crewCheckInNotifications = mutableListOf<CrewCheckInNotification>()
    val internetWalkieVoices = mutableListOf<InternetWalkieVoiceEvent>()
    val sentStates = mutableListOf<SentState>()
    val broadcasts = mutableListOf<ByteArray>()
    val gossipRecorded = mutableListOf<Boolean>()
    val nostrMessages = mutableListOf<ByteArray>()
    val requestedSessions = mutableListOf<String>()
    var openConversation: String? = null
    /** Voice messages heard live, by the ID that their finalized message will have. */
    val heardLive = mutableSetOf<String>()
    /** Voice messages heard live with packet loss; absorption triggers incomplete recovery. */
    val heardLiveIncomplete = mutableSetOf<String>()
    var hasIdentity = true
    var signingWorks = true

    override val nowMs get() = network.nowMs
    override val nickname get() = phone.person.nickname
    override val myPeerID get() = phone.person.fingerprint.take(16)
    override fun myFingerprint() = phone.person.fingerprint.takeIf { hasIdentity }
    override fun mySigningKey() = phone.person.signingKey.takeIf { hasIdentity }
    override fun sign(data: ByteArray) = phone.person.sign(data).takeIf { signingWorks }
    override fun myNostrIdentity() = phone.person.nostr

    override fun contacts() = people.values.map {
        GroupContact(
            it.fingerprint,
            it.signingKey,
            it.nickname,
            groupSupport[it.fingerprint] ?: GroupSupport.SUPPORTED,
            network.isLinked(phone, it.fingerprint),
            favoriteNostrPubkeyHex(it.fingerprint),
            isInviteReply = it.fingerprint in inviteReplies
        )
    }

    override fun connectedPeerID(fingerprint: String) =
        fingerprint.take(16).takeIf { network.isLinked(phone, fingerprint) }

    override fun requestSession(fingerprint: String) {
        requestedSessions += fingerprint
    }

    override fun isBlocked(fingerprint: String, nostrPubkeyHex: String?): Boolean =
        fingerprint in blocked ||
            nostrPubkeyHex?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }?.let { it in blockedNostrPubkeys } == true ||
            favoriteNostrPubkeyHex(fingerprint)?.lowercase()?.let { it in blockedNostrPubkeys } == true

    override fun favoriteNostrPubkeyHex(fingerprint: String) =
        people[fingerprint]?.nostr?.publicKeyHex?.takeIf { fingerprint in favorites }

    override fun sendState(payload: ByteArray, kind: PendingState, peerID: String) {
        sentStates += SentState(kind, payload, peerID)
        val recipient = network.neighbours(phone).single { it.environment.myPeerID == peerID }
        if (recipient in network.staleSessions) return
        network.later {
            recipient.coordinator.onState(
                GroupStateSender(phone.person.fingerprint), kind, payload
            )
        }
    }

    override fun broadcastMessage(payload: ByteArray, recordForGossip: Boolean) {
        broadcasts += payload
        gossipRecorded += recordForGossip
        network.neighbours(phone).filterNot { it in network.lossyLinks }.forEach {
            network.later { it.coordinator.onMessage(payload, viaNostr = false) }
        }
    }

    override val isNostrConnected get() = phone.isOnNostr

    override fun sendStateViaNostr(
        payload: ByteArray,
        kind: PendingState,
        pubkeyHex: String,
        conversationID: String?,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) {
        sentStates += SentState(kind, payload, pubkeyHex)
        network.publish(
            pubkeyHex,
            onResult,
            deliveryGuard = { isNostrRecipientAllowed(recipientFingerprint, pubkeyHex) }
        ) { recipient ->
            val known = recipient.environment.favorites.firstOrNull {
                it == phone.person.fingerprint
            }
            recipient.coordinator.onState(
                GroupStateSender(known, phone.person.nostr.publicKeyHex), kind, payload
            )
        }
    }

    override fun sendMessageViaNostr(
        payload: ByteArray,
        pubkeyHex: String,
        conversationID: String?,
        recipientFingerprint: String,
        onResult: (Boolean) -> Unit
    ) {
        nostrMessages += payload
        network.publish(
            pubkeyHex,
            onResult,
            deliveryGuard = { isNostrRecipientAllowed(recipientFingerprint, pubkeyHex) }
        ) { it.coordinator.onMessage(payload, viaNostr = true) }
    }

    override fun appendMessage(conversationID: String, message: BitchatMessage): Boolean {
        val conversation = messages.getOrPut(conversationID) { mutableListOf() }
        if (conversation.any { it.id == message.id }) return false
        return conversation.add(message)
    }

    override fun absorbLiveVoice(conversationID: String, message: BitchatMessage) =
        heardLive.remove(message.id)

    override fun absorbLiveVoice(
        conversationID: String,
        message: BitchatMessage,
        onIncompleteRecovery: ((BitchatMessage) -> Unit)?
    ): Boolean {
        if (heardLiveIncomplete.remove(message.id)) {
            onIncompleteRecovery?.invoke(message)
            return true
        }
        return absorbLiveVoice(conversationID, message)
    }

    override fun onInternetWalkieVoice(
        conversationID: String,
        groupName: String,
        message: BitchatMessage,
        walkiePtt: WalkiePttPayload?,
        viaNostr: Boolean,
        isUnsolicitedGroup: Boolean,
        senderFingerprint: String?
    ) {
        internetWalkieVoices += InternetWalkieVoiceEvent(
            conversationID = conversationID,
            groupName = groupName,
            message = message,
            walkiePtt = walkiePtt,
            viaNostr = viaNostr,
            isUnsolicitedGroup = isUnsolicitedGroup,
            senderFingerprint = senderFingerprint
        )
    }

    override fun conversation(conversationID: String): List<BitchatMessage> =
        messages[conversationID].orEmpty().toList()

    override fun setDeliveryStatus(messageID: String, status: DeliveryStatus) {
        statuses[messageID] = status
    }

    override fun deleteConversation(conversationID: String) {
        messages.remove(conversationID)
    }

    override fun addSystemMessage(text: String) {
        systemMessages += text
    }

    override fun isViewing(conversationID: String) = openConversation == conversationID

    override fun notify(conversationID: String, title: String, text: String) {
        notifications += text
    }

    override fun notifyGroupInvite(conversationID: String, groupName: String, notice: String) {
        groupInviteNotifications += GroupInviteNotification(conversationID, groupName, notice)
    }

    override fun notifyGroupRemoved(conversationID: String, groupName: String) {
        groupRemovedNotifications += GroupRemovedNotification(conversationID, groupName)
    }

    override fun notifyGroupAdminChanged(
        conversationID: String,
        groupName: String,
        isNowAdmin: Boolean
    ) {
        groupAdminNotifications += GroupAdminNotification(conversationID, groupName, isNowAdmin)
    }

    override fun notifyCrewCheckIn(
        conversationID: String,
        groupName: String,
        senderNickname: String,
        senderFingerprint: String,
        checkIn: CrewCheckInPayload,
        hasLocation: Boolean
    ) {
        crewCheckInNotifications += CrewCheckInNotification(
            conversationID = conversationID,
            groupName = groupName,
            senderNickname = senderNickname,
            senderFingerprint = senderFingerprint,
            checkIn = checkIn,
            hasLocation = hasLocation
        )
    }

    override fun text(id: GroupText, vararg arguments: Any) =
        (listOf("text", id) + arguments).joinToString("|")

    override fun schedule(delayMs: Long, action: () -> Unit) = network.schedule(delayMs, action)
}

/** The pins of [conversationID] that have not expired, the most recently updated first. */
internal fun CrewRadarStore.activePins(conversationID: String): List<CrewMemberPin> {
    pruneExpired()
    return CrewRadarStore.byRecency(pins.value[conversationID])
}
