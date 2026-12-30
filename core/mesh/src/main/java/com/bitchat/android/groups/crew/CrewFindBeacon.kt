package com.bitchat.android.groups.crew

import com.bitchat.android.groups.GroupCrypto
import com.bitchat.android.groups.GroupTlv
import com.bitchat.android.groups.concat
import com.bitchat.android.groups.toHexKey
import com.bitchat.android.mesh.MeshCrewBeacons
import com.bitchat.android.util.dataFromHexString
import java.nio.ByteBuffer
import java.security.SecureRandom
import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.KeyParameter

/** A place as beacons and reports carry it, 10 bytes, in microdegrees like a [CrewLocationBeacon]. */
data class CrewFindPosition(
    val latitudeMicrodegrees: Int,
    val longitudeMicrodegrees: Int,
    val accuracyMeters: Int
) {
    val isValid: Boolean
        get() = latitudeMicrodegrees in -90_000_000..90_000_000 &&
            longitudeMicrodegrees in -180_000_000..180_000_000

    /** As the radar shows it, [extraMeters] less certain. */
    fun toLocation(extraMeters: Int = 0): CrewLocationBeacon = CrewLocationBeacon(
        latitudeMicrodegrees,
        longitudeMicrodegrees,
        (accuracyMeters + extraMeters).coerceAtMost(0xFFFF),
        headingDegrees = null,
        batteryPercent = null,
        ttlSeconds = CrewLocationBeacon.DEFAULT_TTL_SECONDS
    )

    companion object {
        fun of(fix: CrewFix): CrewFindPosition? = fix.toBeacon(batteryPercent = null)?.let {
            CrewFindPosition(it.latitudeMicrodegrees, it.longitudeMicrodegrees, it.accuracyMeters)
        }
    }
}

internal fun ByteBuffer.putPosition(position: CrewFindPosition?): ByteBuffer = apply {
    putInt(position?.latitudeMicrodegrees ?: 0)
    putInt(position?.longitudeMicrodegrees ?: 0)
    putShort((position?.accuracyMeters ?: 0).toShort())
}

internal fun ByteBuffer.readPosition(): CrewFindPosition =
    CrewFindPosition(getInt(), getInt(), getShort().toInt() and 0xFFFF)

/**
 * What a member says to be found: who they are, when, and where if their device knows. Sealed for
 * the crew and signed by the member. Its size never tells whether it has a position.
 */
data class CrewFindBeacon(
    /** The first 8 bytes of the member's fingerprint, in hex. */
    val memberID: String,
    val sentAtMs: Long,
    val batteryPercent: Int?,
    /** For how long the crew may keep what it learns from this. Zero: forget everything so far. */
    val keepMinutes: Int,
    val position: CrewFindPosition?,
    /** How old [position] was when this was sent. */
    val positionAgeSeconds: Int = 0
) {
    val expiresAtMs: Long get() = sentAtMs + keepMinutes * 60_000L

    /** Seals this under [slot], which must be of the hour of [sentAtMs]. Null if signing failed. */
    internal fun seal(
        slot: CrewFindSlot,
        nonce: ByteArray = ByteArray(NONCE_BYTES).also(SecureRandom()::nextBytes),
        sign: (ByteArray) -> ByteArray?
    ): ByteArray? {
        require(CrewFindKeys.hourOf(sentAtMs) == slot.keys.hour)
        val publicKey = slot.keys.publicKey
        val body = encodeBody()
        val signature = sign(signingContent(slot, publicKey, body))?.takeIf { it.size == 64 } ?: return null
        val header = concat(byteArrayOf(MeshCrewBeacons.VERSION), publicKey)
        return concat(header, nonce, requireNotNull(crypt(true, slot.keys.sealKey, nonce, header, body + signature)))
    }

    private fun encodeBody(): ByteArray = ByteBuffer.allocate(BODY_BYTES)
        .put((if (position != null) FLAG_POSITION else 0).toByte())
        .put(memberID.hexBytes(MEMBER_ID_BYTES))
        .putLong(sentAtMs)
        .put((batteryPercent?.coerceIn(0, 100) ?: NO_BATTERY).toByte())
        .putShort(keepMinutes.coerceIn(0, MAX_KEEP_MINUTES).toShort())
        .putPosition(position)
        .putShort((if (position != null) positionAgeSeconds.coerceIn(0, 0xFFFF) else 0).toShort())
        .array()

    companion object {
        /** A day: as long as the crew may look for someone, and as relays keep the reports. */
        const val MAX_KEEP_MINUTES = 24 * 60
        const val MEMBER_ID_BYTES = 8
        internal const val NONCE_BYTES = 12
        private const val PUBLIC_KEY_BYTES = 32
        private const val HEADER_BYTES = 1 + PUBLIC_KEY_BYTES
        private const val BODY_BYTES = 32
        private const val FLAG_POSITION = 0x01
        private const val NO_BATTERY = 0xFF
        private val SIGNING_DOMAIN = "bitchat-crew-beacon-v1".toByteArray()

        /** The hourly public key of a beacon, which is all that a stranger can read. */
        fun publicKey(payload: ByteArray): ByteArray? =
            payload.takeIf { it.size == MeshCrewBeacons.PAYLOAD_BYTES && it[0] == MeshCrewBeacons.VERSION }
                ?.copyOfRange(1, HEADER_BYTES)

        /**
         * Opens a beacon with the keys of [slot], or returns null if it is not of that crew and hour,
         * or not signed by the member it names. [signingKeyOf] looks a member ID up in the roster.
         */
        internal fun open(
            payload: ByteArray,
            slot: CrewFindSlot,
            signingKeyOf: (memberID: String) -> ByteArray?
        ): CrewFindBeacon? {
            val publicKey = publicKey(payload) ?: return null
            val header = payload.copyOf(HEADER_BYTES)
            val nonce = payload.copyOfRange(HEADER_BYTES, HEADER_BYTES + NONCE_BYTES)
            val sealed = payload.copyOfRange(HEADER_BYTES + NONCE_BYTES, payload.size)
            val plaintext = crypt(false, slot.keys.sealKey, nonce, header, sealed) ?: return null
            val body = plaintext.copyOf(BODY_BYTES)
            val beacon = decodeBody(body) ?: return null
            if (CrewFindKeys.hourOf(beacon.sentAtMs) != slot.keys.hour) return null
            val signingKey = signingKeyOf(beacon.memberID) ?: return null
            val signature = plaintext.copyOfRange(BODY_BYTES, plaintext.size)
            return beacon.takeIf {
                GroupCrypto.verify(signature, signingContent(slot, publicKey, body), signingKey)
            }
        }

        private fun decodeBody(body: ByteArray): CrewFindBeacon? {
            val buffer = ByteBuffer.wrap(body)
            val hasPosition = buffer.get().toInt() and FLAG_POSITION != 0
            val memberID = ByteArray(MEMBER_ID_BYTES).also(buffer::get).toHexKey()
            val sentAtMs = buffer.getLong()
            val battery = (buffer.get().toInt() and 0xFF).takeIf { it != NO_BATTERY }?.coerceAtMost(100)
            val keepMinutes = buffer.getShort().toInt() and 0xFFFF
            val position = buffer.readPosition()
            val ageSeconds = buffer.getShort().toInt() and 0xFFFF
            if (sentAtMs < 0 || hasPosition && !position.isValid) return null
            return CrewFindBeacon(
                memberID,
                sentAtMs,
                battery,
                keepMinutes.coerceAtMost(MAX_KEEP_MINUTES),
                position.takeIf { hasPosition },
                if (hasPosition) ageSeconds else 0
            )
        }

        private fun signingContent(slot: CrewFindSlot, publicKey: ByteArray, body: ByteArray) =
            concat(SIGNING_DOMAIN, slot.groupID, GroupTlv.epochData(slot.epoch), publicKey, body)

        private fun crypt(
            encrypt: Boolean,
            key: ByteArray,
            nonce: ByteArray,
            header: ByteArray,
            input: ByteArray
        ): ByteArray? = try {
            val cipher = ChaCha20Poly1305()
            cipher.init(encrypt, AEADParameters(KeyParameter(key), 128, nonce, header))
            val output = ByteArray(cipher.getOutputSize(input.size))
            val length = cipher.processBytes(input, 0, input.size, output, 0)
            cipher.doFinal(output, length)
            output
        } catch (_: InvalidCipherTextException) {
            null
        }
    }
}

/**
 * What a phone near a beacon tells the crew: where it was when it heard it, and the beacon itself.
 * Encrypted to the hourly key of the beacon, so that not even that phone can read it again.
 */
class CrewFindReport(
    val heardAtMs: Long,
    /** Where the phone that heard it was, or null when it does not know. */
    val position: CrewFindPosition?,
    /** How many devices passed the beacon on before that phone. */
    val hops: Int,
    val beacon: ByteArray
) {
    fun encode(): ByteArray = ByteBuffer.allocate(SIZE)
        .put(VERSION)
        .put((if (position != null) FLAG_POSITION else 0).toByte())
        .putLong(heardAtMs)
        .putPosition(position)
        .put(hops.coerceIn(0, 0xFF).toByte())
        .put(beacon)
        .array()

    companion object {
        const val SIZE = 21 + MeshCrewBeacons.PAYLOAD_BYTES
        private const val VERSION: Byte = 1
        private const val FLAG_POSITION = 0x01

        fun decode(data: ByteArray): CrewFindReport? {
            if (data.size != SIZE || data[0] != VERSION) return null
            val buffer = ByteBuffer.wrap(data, 1, SIZE - 1)
            val hasPosition = buffer.get().toInt() and FLAG_POSITION != 0
            val heardAtMs = buffer.getLong()
            val position = buffer.readPosition()
            val hops = buffer.get().toInt() and 0xFF
            if (hasPosition && !position.isValid) return null
            return CrewFindReport(
                heardAtMs,
                position.takeIf { hasPosition },
                hops,
                ByteArray(MeshCrewBeacons.PAYLOAD_BYTES).also(buffer::get)
            )
        }
    }
}

/** Decodes exactly [size] bytes of hex. */
private fun String.hexBytes(size: Int): ByteArray =
    requireNotNull(dataFromHexString()?.takeIf { it.size == size })
