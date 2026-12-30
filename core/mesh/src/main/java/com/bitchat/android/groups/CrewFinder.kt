package com.bitchat.android.groups

import com.bitchat.android.mesh.HeardCrewBeacon
import java.security.SecureRandom
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What [CrewFinder] needs of the device. Called on the thread that owns the group state. */
interface CrewFinderDevice {
    val isSuspended: Boolean
    fun myFingerprint(): String?
    fun sign(data: ByteArray): ByteArray?
    fun isBlocked(fingerprint: String, nostrPubkeyHex: String? = null): Boolean
    fun batteryPercent(): Int?
    fun broadcast(beacon: ByteArray, senderID: ByteArray)

    /** Leaves [beacon] with the relays, where the crew looks for reports. */
    fun report(beacon: ByteArray, conversationID: String, epoch: Long)

    /** Drops queued self-reports for [conversationID]. */
    fun discardReports(conversationID: String) = Unit

    /** Our last fix and its age, without reading the location for it. */
    fun knownPosition(): KnownPosition?

    /** Reads the location if ours is older than [maxAgeMs]. Returns whether [knownPosition] has something new. */
    suspend fun refreshPosition(maxAgeMs: Long): Boolean
}

class KnownPosition(val position: CrewFindPosition, val ageMs: Long)

/**
 * Finds members who are away, as described in `docs/CREW_FIND_MY.md`.
 *
 * Sends our beacons for every crew that may find us or that we share our live location with, needing
 * neither a location nor a connection of our own, and understands those of others: heard here, or reported by someone else's phone. What
 * they tell us goes to [radar], and to a sealed file so that it is still there after a restart.
 *
 * Runs on [scope], whose thread owns the group state.
 */
class CrewFinder internal constructor(
    private val scope: CoroutineScope,
    private val store: GroupStore,
    private val radar: CrewRadarStore,
    private val vault: GroupVault,
    private val device: CrewFinderDevice,
    private val clock: () -> Long = System::currentTimeMillis
) {
    private val keyring = CrewFindKeyring()
    private val random = SecureRandom()

    private class Sender(val hour: Long, val id: ByteArray, val hasPosition: Boolean)

    /** One random sender ID per crew and hour, so that a phone nearby can tell beacons apart. */
    private val senders = HashMap<String, Sender>()

    /** Crews that got beacons because we share with them, to be told when that ends. */
    private val sharesTold = HashSet<String>()

    private class Reported(val atMs: Long, val hasPosition: Boolean)

    /** When we last reported ourselves, by conversation ID. */
    private val reported = HashMap<String, Reported>()
    private var saved = CrewLastSeenSnapshot()

    /** Holds something once somebody new can hear us. */
    private val newLinks = Channel<Unit>(Channel.CONFLATED)
    private var sentAtMs: Long? = null

    /** Starts once the groups are loaded. */
    @OptIn(FlowPreview::class)
    fun start() {
        restore()
        scope.launch {
            combine(store.findableGroupIDs, radar.sharing) { findable, sharing ->
                findable to sharing.keys
            }.distinctUntilChanged().collectLatest { (findable, sharing) ->
                val crews = findable + sharing
                forgetEndedShares(findable, sharing)
                if (crews.isEmpty()) return@collectLatest
                coroutineScope {
                    launch { sendToNewLinks(crews) }
                    while (true) {
                        sendWithNewPosition(crews)
                        delay(BEACON_INTERVAL_MS)
                    }
                }
            }
        }
        scope.launch {
            combine(radar.pins, radar.forgotten) { _, _ -> radar.lastSeenSnapshot() }
                .distinctUntilChanged()
                .debounce(SAVE_DELAY_MS)
                .collect(::save)
        }
    }

    /** Someone nearby can hear us from now on. Safe to call from any thread. */
    fun onLinkReady() {
        newLinks.trySend(Unit)
    }

    /**
     * Someone who passes by may be gone before the next beacon is due, so they get one at once. It has
     * the position we know, and leaves reading the location to the regular ones.
     */
    private suspend fun sendToNewLinks(crews: Set<String>) {
        newLinks.tryReceive()
        while (true) {
            newLinks.receive()
            var isServed = false
            while (!isServed) {
                val lastMs = sentAtMs
                val waitMs = lastMs?.let { (it + MIN_BEACON_GAP_MS - clock()).coerceIn(0, MIN_BEACON_GAP_MS) } ?: 0
                if (waitMs == 0L) break
                delay(waitMs)
                // A regular beacon went out meanwhile, unless someone came who may have missed it.
                isServed = sentAtMs != lastMs && newLinks.tryReceive().isFailure
            }
            if (isServed) continue
            // Whoever came while this waited hears the same one.
            newLinks.tryReceive()
            sendBeacons(crews)
        }
    }

    /** Waits a moment for a position that is due. One that takes longer is told once it is there. */
    private suspend fun sendWithNewPosition(crews: Set<String>) = coroutineScope {
        val eligible = crews.filterTo(LinkedHashSet(), ::canBroadcastTo)
        if (eligible.isEmpty()) return@coroutineScope
        val isSharing = eligible.any { it in radar.sharing.value }
        val maxAgeMs = if (isSharing) SHARE_POSITION_MAX_AGE_MS else CrewFindLocation.OWN_INTERVAL_MS
        val reading = async { device.refreshPosition(maxAgeMs) }
        val isDone = withTimeoutOrNull(POSITION_WAIT_MS) { reading.join() } != null
        sendBeacons(eligible)
        if (!isDone && reading.await()) sendBeacons(eligible)
    }

    /** True while [conversationID] has another member and none of its other members are blocked. */
    fun canBroadcastTo(conversationID: String): Boolean {
        val record = store.record(conversationID) ?: return false
        val fingerprint = device.myFingerprint()?.takeIf(record.group::isMember) ?: return false
        val others = record.group.members.filter { it.fingerprint != fingerprint }
        return others.isNotEmpty() && others.none { isMemberBlocked(record, it) }
    }

    /** True while [conversationID] is still at [epoch] and safe to broadcast to. */
    fun canBroadcastEpoch(conversationID: String?, epoch: Long?): Boolean =
        conversationID != null && epoch != null &&
            store.record(conversationID)?.group?.epoch == epoch &&
            canBroadcastTo(conversationID)

    private fun isMemberBlocked(record: GroupRecord, member: GroupMember): Boolean =
        device.isBlocked(member.fingerprint, record.verifiedNostrPubkeyHex(member))

    /**
     * The last place of a share stays with the crew if it breaks off. Once the user stops it or its
     * time is up, it is not kept any longer than its last pin, unless that crew may find us anyway.
     */
    private fun forgetEndedShares(findable: Set<String>, sharing: Set<String>) {
        val ended = sharesTold - sharing
        (ended - findable).forEach(::askToForget)
        sharesTold.clear()
        sharesTold += sharing
    }

    internal fun sendBeacons(crews: Set<String>) {
        val eligible = crews.filter(::canBroadcastTo)
        if (eligible.isEmpty()) return
        sentAtMs = clock()
        eligible.forEach { sendBeacon(it, CrewFindBeacon.MAX_KEEP_MINUTES) }
    }

    /** Tells the crew to forget where we have been, when we no longer want to be found. */
    fun askToForget(conversationID: String) {
        senders.remove(conversationID)
        reported.remove(conversationID)
        if (!device.isSuspended) device.discardReports(conversationID)
        sendBeacon(conversationID, keepMinutes = 0)
        // Used once: whoever wants to be found again soon would be taken for just reported as well.
        senders.remove(conversationID)
    }

    private fun sendBeacon(conversationID: String, keepMinutes: Int) {
        if (device.isSuspended) return
        val canBroadcast = canBroadcastTo(conversationID)
        if (!canBroadcast && keepMinutes > 0) return
        val record = store.record(conversationID) ?: return
        val fingerprint = device.myFingerprint()?.takeIf(record.group::isMember) ?: return
        if (record.group.members.none { it.fingerprint != fingerprint }) return
        val nowMs = clock()
        val known = device.knownPosition()?.takeIf { keepMinutes > 0 }
        val beacon = CrewFindBeacon(
            fingerprint.take(CrewFindBeacon.MEMBER_ID_BYTES * 2),
            nowMs,
            device.batteryPercent(),
            keepMinutes,
            known?.position,
            ((known?.ageMs ?: 0) / 1000).toInt()
        )
        val slot = keyring.current(record, nowMs)
        val sealed = beacon.seal(slot, sign = device::sign) ?: return
        // Where we were before a share must not keep where we are now from being reported.
        val hasPosition = known != null &&
            (conversationID !in radar.sharing.value || known.ageMs <= SHARE_POSITION_MAX_AGE_MS)
        if (canBroadcast) {
            device.broadcast(sealed, senderID(conversationID, slot.keys.hour, hasPosition))
        }
        if (keepMinutes == 0 || isReportDue(conversationID, hasPosition)) {
            device.report(sealed, conversationID, record.group.epoch)
        }
    }

    /**
     * While we share, members who are away should find our last place as well, should the share break
     * off. Someone who only lets the crew find them leaves that to the phones nearby.
     */
    private fun isReportDue(conversationID: String, hasPosition: Boolean): Boolean {
        if (conversationID !in radar.sharing.value) return false
        val nowMs = clock()
        val last = reported[conversationID]
        if (last != null && nowMs - last.atMs in 0 until REPORT_INTERVAL_MS && (last.hasPosition || !hasPosition)) {
            return false
        }
        reported[conversationID] = Reported(nowMs, hasPosition)
        return true
    }

    /** New as well once we know where we are, or phones that just reported us would not report that. */
    private fun senderID(conversationID: String, hour: Long, hasPosition: Boolean): ByteArray {
        val last = senders[conversationID]?.takeIf { it.hour == hour && (it.hasPosition || !hasPosition) }
        val id = last?.id ?: ByteArray(SENDER_ID_BYTES).also(random::nextBytes)
        senders[conversationID] = Sender(hour, id, hasPosition)
        return id
    }

    /** Learns from a beacon heard over the mesh, unless it is of a crew we are not in. */
    fun onBeacon(heard: HeardCrewBeacon) {
        val nowMs = clock()
        val hour = CrewFindKeys.hourOf(nowMs)
        store.records.forEach { record ->
            keyring.slots(record, hour - 1..hour + 1).forEach { slot ->
                val beacon = open(heard.payload, record, slot) ?: return@forEach
                val here = device.knownPosition()?.takeIf { it.ageMs <= MAX_NEARBY_FIX_AGE_MS }?.position
                learn(record, beacon, heard.heardAtMs, here, heard.hops)
                return
            }
        }
    }

    /** The keys under which reports about [conversationID] may be waiting, the latest first. */
    fun lookupSlots(conversationID: String): List<CrewFindSlot> {
        val record = store.record(conversationID) ?: return emptyList()
        val hour = CrewFindKeys.hourOf(clock())
        // One hour ahead, for a member whose clock is.
        return keyring.slots(record, hour - LOOKUP_HOURS..hour + 1)
    }

    /** Learns from a report found under [slot]. Whoever sent it may have lied about their place. */
    fun onReport(slot: CrewFindSlot, data: ByteArray) {
        val report = CrewFindReport.decode(data) ?: return
        val record = store.record(slot.conversationID) ?: return
        if (CrewFindBeacon.publicKey(report.beacon)?.contentEquals(slot.keys.publicKey) != true) return
        val beacon = open(report.beacon, record, slot) ?: return
        learn(record, beacon, report.heardAtMs, report.position, report.hops)
    }

    private fun open(payload: ByteArray, record: GroupRecord, slot: CrewFindSlot): CrewFindBeacon? =
        CrewFindBeacon.open(payload, slot) { memberID -> member(record, memberID)?.signingKey }

    private fun member(record: GroupRecord, memberID: String): GroupMember? =
        record.group.members.firstOrNull { it.fingerprint.startsWith(memberID) }

    private fun learn(
        record: GroupRecord,
        beacon: CrewFindBeacon,
        heardAtMs: Long,
        nearby: CrewFindPosition?,
        hops: Int
    ) {
        val member = member(record, beacon.memberID) ?: return
        if (device.isSuspended || member.fingerprint == device.myFingerprint()) return
        if (isMemberBlocked(record, member) || beacon.sentAtMs > clock() + MAX_CLOCK_SKEW_MS) return
        // A beacon that was recorded and played again later tells nothing about where they are.
        if (heardAtMs - beacon.sentAtMs !in -MAX_CLOCK_SKEW_MS..MAX_HEARD_AFTER_MS) return
        val conversationID = record.group.peerID
        if (beacon.keepMinutes == 0) return radar.forgetSeen(conversationID, member.fingerprint, beacon.sentAtMs)
        val own = beacon.position?.let {
            CrewSighting(
                it.toLocation(),
                beacon.sentAtMs - beacon.positionAgeSeconds * 1000L,
                beacon.expiresAtMs,
                isOwn = true
            )
        }
        val near = nearby?.let {
            val extraMeters = RADIO_RANGE_METERS * (hops.coerceAtMost(MAX_COUNTED_HOPS) + 1)
            CrewSighting(it.toLocation(extraMeters), beacon.sentAtMs, beacon.expiresAtMs, isOwn = false)
        }
        radar.recordSeen(
            conversationID,
            member.fingerprint,
            member.nickname,
            CrewLastSeen(
                beacon.sentAtMs,
                beacon.expiresAtMs,
                beacon.batteryPercent,
                if (own != null && near != null) own.betterOf(near) else own ?: near
            )
        )
    }

    private fun restore() {
        val contents = vault.load() as? GroupVault.Contents.Data ?: return
        saved = CrewLastSeenSnapshot.decode(contents.bytes)
        radar.restoreLastSeen(saved) { conversationID, fingerprint ->
            store.group(conversationID)?.member(fingerprint)?.nickname
        }
    }

    private fun save(snapshot: CrewLastSeenSnapshot) {
        if (device.isSuspended || snapshot == saved) return
        if (vault.save(snapshot.encode())) saved = snapshot
    }

    /** Forgets everything for a panic wipe. */
    fun wipe(): Boolean {
        keyring.clear()
        senders.clear()
        sharesTold.clear()
        reported.clear()
        saved = CrewLastSeenSnapshot()
        return vault.wipe()
    }

    companion object {
        const val BEACON_INTERVAL_MS = 60_000L

        /** However many people come near, there are no more beacons for them than this. */
        const val MIN_BEACON_GAP_MS = 10_000L

        /** How often we report ourselves while we share, as often as a helper would. */
        const val REPORT_INTERVAL_MS = 5 * 60_000L

        /** While we share, our beacons say where we are now rather than where we were before. */
        const val SHARE_POSITION_MAX_AGE_MS = 2 * 60_000L

        /** How long a beacon waits for a position. Longer than receivers want between two of them. */
        const val POSITION_WAIT_MS = 10_000L

        /** How far back reports are looked up. */
        const val LOOKUP_HOURS = 24L

        /** How far away a device that is heard directly may be, and each one that passes it on. */
        const val RADIO_RANGE_METERS = 100
        private const val MAX_COUNTED_HOPS = 4
        private const val MAX_NEARBY_FIX_AGE_MS = 2 * 60_000L
        private const val MAX_CLOCK_SKEW_MS = 2 * 60_000L
        private const val MAX_HEARD_AFTER_MS = 5 * 60_000L
        private const val SENDER_ID_BYTES = 8
        private const val SAVE_DELAY_MS = 5_000L
    }
}
