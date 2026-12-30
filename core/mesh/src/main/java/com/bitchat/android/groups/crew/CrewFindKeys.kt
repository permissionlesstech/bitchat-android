package com.bitchat.android.groups.crew

import com.bitchat.android.groups.GroupKey
import com.bitchat.android.groups.GroupRecord
import com.bitchat.android.groups.GroupTlv
import com.bitchat.android.groups.concat
import com.bitchat.android.groups.fixedHex
import com.bitchat.android.nostr.protocol.NostrCrypto
import com.bitchat.android.util.hexEncodedString
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * The keys a crew uses to find its members during one hour. Every member derives the same ones from
 * the group key; to everyone else the public key is random and tells nothing about the next hour's.
 * See `docs/CREW_FIND_MY.md`.
 */
class CrewFindKeys(groupKey: ByteArray, groupID: ByteArray, epoch: Long, val hour: Long) {
    private val root = hmac(SALT, groupKey)
    private val context = concat(groupID, GroupTlv.epochData(epoch), GroupTlv.epochData(hour))

    /** Seals beacons, so that only the crew can tell whose they are. */
    val sealKey: ByteArray = expand(concat(SEAL_LABEL, context))

    /** Opens what a stranger's phone reports about a beacon. A secp256k1 scalar. */
    val privateKey: ByteArray by lazy {
        // A hash that is no valid scalar will not be seen in practice; all clients skip it alike.
        (0..0xff).firstNotNullOf { counter ->
            expand(concat(REPORT_LABEL, context, byteArrayOf(counter.toByte())))
                .takeIf { NostrCrypto.isValidPrivateKey(it.hexEncodedString()) }
        }
    }

    /** The x-only public key of [privateKey], sent in the clear with every beacon. */
    val publicKeyHex: String by lazy { NostrCrypto.derivePublicKey(privateKey.hexEncodedString()) }
    val publicKey: ByteArray get() = requireNotNull(fixedHex(publicKeyHex))

    /** HKDF-Expand for one block of SHA-256. */
    private fun expand(info: ByteArray): ByteArray = hmac(root, info + 1)

    companion object {
        const val HOUR_MS = 60 * 60_000L
        private val SALT = "bitchat-crew-find-v1".toByteArray()
        private val SEAL_LABEL = "seal".toByteArray()
        private val REPORT_LABEL = "report".toByteArray()

        fun hourOf(timeMs: Long): Long = Math.floorDiv(timeMs, HOUR_MS)

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, algorithm))
            doFinal(data)
        }
    }
}

/** The keys of one crew for one hour, under the group key of [epoch]. */
class CrewFindSlot(
    val conversationID: String,
    val groupID: ByteArray,
    val epoch: Long,
    val keys: CrewFindKeys
)

/**
 * The keys that may open beacons and reports of our crews. A member who was away while the group key
 * changed still sends under the old one, so [GroupRecord.retiredKeys] count as well.
 *
 * Safe to use from any thread.
 */
internal class CrewFindKeyring {
    private data class Id(val conversationID: String, val key: GroupKey, val epoch: Long, val hour: Long)

    private val slots = object : LinkedHashMap<Id, CrewFindSlot>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Id, CrewFindSlot>?) = size > MAX_SLOTS
    }

    /** The slot we send under. */
    fun current(record: GroupRecord, nowMs: Long): CrewFindSlot =
        slot(record, record.key, record.group.epoch, CrewFindKeys.hourOf(nowMs))

    /** Every slot of [record] for the hours [hours], the newest key and hour first. */
    fun slots(record: GroupRecord, hours: LongRange): List<CrewFindSlot> {
        val keys = listOf(record.group.epoch to record.key) + record.retiredKeys.map { it.epoch to it.key }
        return hours.reversed().flatMap { hour -> keys.map { (epoch, key) -> slot(record, key, epoch, hour) } }
    }

    fun clear() = synchronized(slots) { slots.clear() }

    private fun slot(record: GroupRecord, key: GroupKey, epoch: Long, hour: Long): CrewFindSlot =
        synchronized(slots) {
            slots.getOrPut(Id(record.group.peerID, key, epoch, hour)) {
                CrewFindSlot(
                    record.group.peerID,
                    record.group.groupID,
                    epoch,
                    CrewFindKeys(key.bytes, record.group.groupID, epoch, hour)
                )
            }
        }

    private companion object {
        const val MAX_SLOTS = 1_024
    }
}
