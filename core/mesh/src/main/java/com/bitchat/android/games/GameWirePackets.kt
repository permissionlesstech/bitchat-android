package com.bitchat.android.games

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cross-client (Android / iOS) wire codecs for Mesh Games v1.
 *
 * All TLV payloads use `type(1) || length(2, big-endian) || value(length)`.
 * Unknown TLV types are skipped for forward compatibility; duplicate known TLVs,
 * unknown versions, truncated lengths, or oversized fields fail closed.
 *
 * See `docs/MESH_GAMES_V1.md`.
 */
object GameWireConstants {
    const val PROTOCOL_VERSION: Byte = 0x01
    const val MATCH_ID_BYTES = 16
    const val SHA256_BYTES = 32
    const val SHA256_PREFIX_BYTES = 8
    const val NONCE_BYTES = 12
    const val ROOM_KEY_BYTES = 32
    const val COMMITMENT_BYTES = 32
    const val PROXIMITY_TOKEN_BYTES = 8
    const val PROXIMITY_MAC_BYTES = 16
    const val MAX_SLUG_BYTES = 64
    const val MAX_MODE_BYTES = 32
    const val MAX_REASON_BYTES = 64
    const val MAX_EVENT_JSON_BYTES = 4_096
    const val MAX_BEAM_CHUNK_BYTES = 1_024
    const val MAX_BEAM_TOTAL_BYTES = 65_536
    const val MAX_BEAM_CHUNKS = 64
    const val MAX_BEACON_ENTRIES = 8
    const val MAX_CATALOG_ENTRIES = 16
    const val MAX_ROSTER_PLAYERS = 8
    const val BROADCAST_FRESHNESS_WINDOW_MS = 30_000L
    const val MAX_ROOM_CIPHERTEXT_BYTES = 3_800
    val SLUG_REGEX = Regex("^[a-z0-9][a-z0-9-]{0,63}$")
    private val ROOM_AAD_PREFIX = "bitchat-game-v1".toByteArray(Charsets.UTF_8)

    fun roomAad(matchId: ByteArray, seq: Int): ByteArray {
        val out = ByteArray(ROOM_AAD_PREFIX.size + matchId.size + 4)
        ROOM_AAD_PREFIX.copyInto(out, 0)
        matchId.copyInto(out, ROOM_AAD_PREFIX.size)
        ByteBuffer.wrap(out, ROOM_AAD_PREFIX.size + matchId.size, 4)
            .order(ByteOrder.BIG_ENDIAN)
            .putInt(seq)
        return out
    }

    fun encryptRoomFrame(roomKey: ByteArray, matchId: ByteArray, seq: Int, nonce: ByteArray, plaintext: ByteArray): ByteArray? {
        if (roomKey.size != ROOM_KEY_BYTES || matchId.size != MATCH_ID_BYTES || nonce.size != NONCE_BYTES) return null
        return runCatching {
            val cipher = Cipher.getInstance("ChaCha20-Poly1305")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(roomKey, "ChaCha20"), IvParameterSpec(nonce))
            cipher.updateAAD(roomAad(matchId, seq))
            cipher.doFinal(plaintext)
        }.getOrNull()
    }

    fun decryptRoomFrame(roomKey: ByteArray, matchId: ByteArray, seq: Int, nonce: ByteArray, ciphertext: ByteArray): ByteArray? {
        if (roomKey.size != ROOM_KEY_BYTES || matchId.size != MATCH_ID_BYTES || nonce.size != NONCE_BYTES) return null
        return runCatching {
            val cipher = Cipher.getInstance("ChaCha20-Poly1305")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(roomKey, "ChaCha20"), IvParameterSpec(nonce))
            cipher.updateAAD(roomAad(matchId, seq))
            cipher.doFinal(ciphertext)
        }.getOrNull()
    }

    fun proximityPingMac(roomKey: ByteArray, matchId: ByteArray, playerToken: ByteArray, epochSec: Long): ByteArray? {
        if (roomKey.size != ROOM_KEY_BYTES || matchId.size != MATCH_ID_BYTES || playerToken.size != PROXIMITY_TOKEN_BYTES) {
            return null
        }
        return runCatching {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(roomKey, "HmacSHA256"))
            mac.update(ROOM_AAD_PREFIX)
            mac.update(matchId)
            mac.update(playerToken)
            val epochBytes = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(epochSec).array()
            mac.update(epochBytes)
            mac.doFinal().copyOf(PROXIMITY_MAC_BYTES)
        }.getOrNull()
    }
}

/** Compact game summary advertised inside Open-to-Play beacons and catalog replies. */
data class GameCatalogWireEntry(
    val slug: String,
    val sha256Prefix: ByteArray, // 8 bytes
    val openToPlay: Boolean = true
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is GameCatalogWireEntry &&
            slug == other.slug &&
            sha256Prefix.contentEquals(other.sha256Prefix) &&
            openToPlay == other.openToPlay)

    override fun hashCode(): Int {
        var result = slug.hashCode()
        result = 31 * result + sha256Prefix.contentHashCode()
        result = 31 * result + openToPlay.hashCode()
        return result
    }
}

/** Roster mapping from opaque in-match token (`p1`..`p8`) to 8-byte mesh peer ID. */
data class GameRosterWireEntry(
    val playerToken: String,
    val peerIdBytes: ByteArray // 8 bytes
) {
    override fun equals(other: Any?): Boolean =
        this === other || (other is GameRosterWireEntry &&
            playerToken == other.playerToken &&
            peerIdBytes.contentEquals(other.peerIdBytes))

    override fun hashCode(): Int = 31 * playerToken.hashCode() + peerIdBytes.contentHashCode()
}

/**
 * Directed Noise payload (`NoisePayloadType.GAME_SIGNAL`, `0x22`).
 */
data class GameSignalPacket(
    val subtype: Subtype,
    val matchId: ByteArray? = null,
    val gameSlug: String? = null,
    val scriptSha256: ByteArray? = null,
    val mode: String? = null,
    val seq: Int? = null,
    val prevHash: ByteArray? = null,
    val payloadBytes: ByteArray? = null,
    val commitment: ByteArray? = null,
    val revealNonce: ByteArray? = null,
    val roomKey: ByteArray? = null,
    val reasonOrVersion: String? = null,
    val catalogEntries: List<GameCatalogWireEntry> = emptyList(),
    val chunkIndex: Int? = null,
    val totalChunks: Int? = null,
    val totalBytes: Int? = null,
    val authorPubkey: ByteArray? = null,
    val roster: List<GameRosterWireEntry> = emptyList()
) {
    enum class Subtype(val value: Byte) {
        CATALOG_QUERY(0x01),
        CATALOG_REPLY(0x02),
        CHALLENGE_OFFER(0x03),
        CHALLENGE_ACCEPT(0x04),
        CHALLENGE_DECLINE(0x05),
        CHALLENGE_CANCEL(0x06),
        GAME_EVENT(0x07),
        SYNC_REQUEST(0x08),
        SYNC_RESPONSE(0x09),
        SCRIPT_BEAM_OFFER(0x0A),
        SCRIPT_BEAM_ACCEPT(0x0B),
        SCRIPT_BEAM_CHUNK(0x0C);

        companion object {
            fun fromValue(v: Byte): Subtype? = entries.find { it.value == v }
        }
    }

    private object TLV {
        const val MATCH_ID: Byte = 0x01
        const val GAME_SLUG: Byte = 0x02
        const val SCRIPT_SHA256: Byte = 0x03
        const val MODE: Byte = 0x04
        const val SEQ: Byte = 0x05
        const val PREV_HASH: Byte = 0x06
        const val PAYLOAD: Byte = 0x07
        const val COMMITMENT: Byte = 0x08
        const val REVEAL_NONCE: Byte = 0x09
        const val ROOM_KEY: Byte = 0x0A
        const val REASON_OR_VERSION: Byte = 0x0B
        const val CATALOG_ENTRIES: Byte = 0x0C
        const val CHUNK_META: Byte = 0x0D
        const val AUTHOR_PUBKEY: Byte = 0x0E
        const val ROSTER: Byte = 0x0F
    }

    fun encode(): ByteArray? {
        val out = ByteArrayOutputStream()
        out.write(GameWireConstants.PROTOCOL_VERSION.toInt())
        out.write(subtype.value.toInt())

        matchId?.let {
            if (it.size != GameWireConstants.MATCH_ID_BYTES) return null
            writeTlv(out, TLV.MATCH_ID, it)
        }
        gameSlug?.let {
            val bytes = it.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > GameWireConstants.MAX_SLUG_BYTES || !GameWireConstants.SLUG_REGEX.matches(it)) {
                return null
            }
            writeTlv(out, TLV.GAME_SLUG, bytes)
        }
        scriptSha256?.let {
            if (it.size != GameWireConstants.SHA256_BYTES) return null
            writeTlv(out, TLV.SCRIPT_SHA256, it)
        }
        mode?.let {
            val bytes = it.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > GameWireConstants.MAX_MODE_BYTES) return null
            writeTlv(out, TLV.MODE, bytes)
        }
        seq?.let {
            if (it < 0) return null
            writeTlv(out, TLV.SEQ, intToBe4(it))
        }
        prevHash?.let {
            if (it.size != GameWireConstants.SHA256_BYTES) return null
            writeTlv(out, TLV.PREV_HASH, it)
        }
        payloadBytes?.let {
            val cap = if (subtype == Subtype.SCRIPT_BEAM_CHUNK) {
                GameWireConstants.MAX_BEAM_CHUNK_BYTES
            } else {
                GameWireConstants.MAX_EVENT_JSON_BYTES
            }
            if (it.size > cap) return null
            writeTlv(out, TLV.PAYLOAD, it)
        }
        commitment?.let {
            if (it.size != GameWireConstants.COMMITMENT_BYTES) return null
            writeTlv(out, TLV.COMMITMENT, it)
        }
        revealNonce?.let {
            if (it.size != GameWireConstants.COMMITMENT_BYTES) return null
            writeTlv(out, TLV.REVEAL_NONCE, it)
        }
        roomKey?.let {
            if (it.size != GameWireConstants.ROOM_KEY_BYTES) return null
            writeTlv(out, TLV.ROOM_KEY, it)
        }
        reasonOrVersion?.let {
            val bytes = it.toByteArray(Charsets.UTF_8)
            if (bytes.size > GameWireConstants.MAX_REASON_BYTES) return null
            writeTlv(out, TLV.REASON_OR_VERSION, bytes)
        }
        if (catalogEntries.isNotEmpty()) {
            val encoded = encodeCatalogEntries(catalogEntries, GameWireConstants.MAX_CATALOG_ENTRIES) ?: return null
            writeTlv(out, TLV.CATALOG_ENTRIES, encoded)
        }
        if (chunkIndex != null || totalChunks != null || totalBytes != null) {
            val ci = chunkIndex ?: 0
            val tc = totalChunks ?: 0
            val tb = totalBytes ?: 0
            if (ci !in 0..GameWireConstants.MAX_BEAM_CHUNKS ||
                tc !in 0..GameWireConstants.MAX_BEAM_CHUNKS ||
                tb !in 0..GameWireConstants.MAX_BEAM_TOTAL_BYTES
            ) return null
            val meta = ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN)
                .putShort(ci.toShort())
                .putShort(tc.toShort())
                .putInt(tb)
                .array()
            writeTlv(out, TLV.CHUNK_META, meta)
        }
        authorPubkey?.let {
            if (it.size != GameWireConstants.SHA256_BYTES) return null
            writeTlv(out, TLV.AUTHOR_PUBKEY, it)
        }
        if (roster.isNotEmpty()) {
            val encoded = encodeRoster(roster) ?: return null
            writeTlv(out, TLV.ROSTER, encoded)
        }
        return out.toByteArray()
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is GameSignalPacket) return false
        return subtype == other.subtype &&
            matchId.contentEqualsNullable(other.matchId) &&
            gameSlug == other.gameSlug &&
            scriptSha256.contentEqualsNullable(other.scriptSha256) &&
            mode == other.mode &&
            seq == other.seq &&
            prevHash.contentEqualsNullable(other.prevHash) &&
            payloadBytes.contentEqualsNullable(other.payloadBytes) &&
            commitment.contentEqualsNullable(other.commitment) &&
            revealNonce.contentEqualsNullable(other.revealNonce) &&
            roomKey.contentEqualsNullable(other.roomKey) &&
            reasonOrVersion == other.reasonOrVersion &&
            catalogEntries == other.catalogEntries &&
            chunkIndex == other.chunkIndex &&
            totalChunks == other.totalChunks &&
            totalBytes == other.totalBytes &&
            authorPubkey.contentEqualsNullable(other.authorPubkey) &&
            roster == other.roster
    }

    override fun hashCode(): Int {
        var result = subtype.hashCode()
        result = 31 * result + (matchId?.contentHashCode() ?: 0)
        result = 31 * result + (gameSlug?.hashCode() ?: 0)
        result = 31 * result + (scriptSha256?.contentHashCode() ?: 0)
        result = 31 * result + (mode?.hashCode() ?: 0)
        result = 31 * result + (seq ?: 0)
        result = 31 * result + (prevHash?.contentHashCode() ?: 0)
        result = 31 * result + (payloadBytes?.contentHashCode() ?: 0)
        result = 31 * result + (commitment?.contentHashCode() ?: 0)
        result = 31 * result + (revealNonce?.contentHashCode() ?: 0)
        result = 31 * result + (roomKey?.contentHashCode() ?: 0)
        result = 31 * result + (reasonOrVersion?.hashCode() ?: 0)
        result = 31 * result + catalogEntries.hashCode()
        result = 31 * result + (chunkIndex ?: 0)
        result = 31 * result + (totalChunks ?: 0)
        result = 31 * result + (totalBytes ?: 0)
        result = 31 * result + (authorPubkey?.contentHashCode() ?: 0)
        result = 31 * result + roster.hashCode()
        return result
    }

    companion object {
        fun decode(data: ByteArray): GameSignalPacket? {
            if (data.size < 2) return null
            if (data[0] != GameWireConstants.PROTOCOL_VERSION) return null
            val subtype = Subtype.fromValue(data[1]) ?: return null

            var offset = 2
            val seen = mutableSetOf<Byte>()
            var matchId: ByteArray? = null
            var gameSlug: String? = null
            var scriptSha256: ByteArray? = null
            var mode: String? = null
            var seq: Int? = null
            var prevHash: ByteArray? = null
            var payloadBytes: ByteArray? = null
            var commitment: ByteArray? = null
            var revealNonce: ByteArray? = null
            var roomKey: ByteArray? = null
            var reasonOrVersion: String? = null
            var catalogEntries: List<GameCatalogWireEntry> = emptyList()
            var chunkIndex: Int? = null
            var totalChunks: Int? = null
            var totalBytes: Int? = null
            var authorPubkey: ByteArray? = null
            var roster: List<GameRosterWireEntry> = emptyList()

            while (offset < data.size) {
                if (offset + 3 > data.size) return null
                val type = data[offset]
                val length = ((data[offset + 1].toInt() and 0xFF) shl 8) or (data[offset + 2].toInt() and 0xFF)
                offset += 3
                if (offset + length > data.size) return null
                val value = data.copyOfRange(offset, offset + length)
                offset += length

                when (type) {
                    TLV.MATCH_ID -> {
                        if (!seen.add(type) || value.size != GameWireConstants.MATCH_ID_BYTES) return null
                        matchId = value
                    }
                    TLV.GAME_SLUG -> {
                        if (!seen.add(type) || value.isEmpty() || value.size > GameWireConstants.MAX_SLUG_BYTES) return null
                        val s = decodeUtf8Strict(value) ?: return null
                        if (!GameWireConstants.SLUG_REGEX.matches(s)) return null
                        gameSlug = s
                    }
                    TLV.SCRIPT_SHA256 -> {
                        if (!seen.add(type) || value.size != GameWireConstants.SHA256_BYTES) return null
                        scriptSha256 = value
                    }
                    TLV.MODE -> {
                        if (!seen.add(type) || value.isEmpty() || value.size > GameWireConstants.MAX_MODE_BYTES) return null
                        mode = decodeUtf8Strict(value) ?: return null
                    }
                    TLV.SEQ -> {
                        if (!seen.add(type) || value.size != 4) return null
                        val parsed = be4ToInt(value)
                        if (parsed < 0) return null
                        seq = parsed
                    }
                    TLV.PREV_HASH -> {
                        if (!seen.add(type) || value.size != GameWireConstants.SHA256_BYTES) return null
                        prevHash = value
                    }
                    TLV.PAYLOAD -> {
                        val cap = if (subtype == Subtype.SCRIPT_BEAM_CHUNK) {
                            GameWireConstants.MAX_BEAM_CHUNK_BYTES
                        } else {
                            GameWireConstants.MAX_EVENT_JSON_BYTES
                        }
                        if (!seen.add(type) || value.size > cap) return null
                        payloadBytes = value
                    }
                    TLV.COMMITMENT -> {
                        if (!seen.add(type) || value.size != GameWireConstants.COMMITMENT_BYTES) return null
                        commitment = value
                    }
                    TLV.REVEAL_NONCE -> {
                        if (!seen.add(type) || value.size != GameWireConstants.COMMITMENT_BYTES) return null
                        revealNonce = value
                    }
                    TLV.ROOM_KEY -> {
                        if (!seen.add(type) || value.size != GameWireConstants.ROOM_KEY_BYTES) return null
                        roomKey = value
                    }
                    TLV.REASON_OR_VERSION -> {
                        if (!seen.add(type) || value.size > GameWireConstants.MAX_REASON_BYTES) return null
                        reasonOrVersion = decodeUtf8Strict(value) ?: return null
                    }
                    TLV.CATALOG_ENTRIES -> {
                        if (!seen.add(type)) return null
                        catalogEntries = decodeCatalogEntries(value, GameWireConstants.MAX_CATALOG_ENTRIES) ?: return null
                    }
                    TLV.CHUNK_META -> {
                        if (!seen.add(type) || value.size != 8) return null
                        val buf = ByteBuffer.wrap(value).order(ByteOrder.BIG_ENDIAN)
                        val ci = buf.short.toInt() and 0xFFFF
                        val tc = buf.short.toInt() and 0xFFFF
                        val tb = buf.int
                        if (ci > GameWireConstants.MAX_BEAM_CHUNKS ||
                            tc > GameWireConstants.MAX_BEAM_CHUNKS ||
                            tb !in 0..GameWireConstants.MAX_BEAM_TOTAL_BYTES
                        ) return null
                        chunkIndex = ci
                        totalChunks = tc
                        totalBytes = tb
                    }
                    TLV.AUTHOR_PUBKEY -> {
                        if (!seen.add(type) || value.size != GameWireConstants.SHA256_BYTES) return null
                        authorPubkey = value
                    }
                    TLV.ROSTER -> {
                        if (!seen.add(type)) return null
                        roster = decodeRoster(value) ?: return null
                    }
                    else -> Unit // Skip unknown TLVs for forward compatibility
                }
            }

            return GameSignalPacket(
                subtype = subtype,
                matchId = matchId,
                gameSlug = gameSlug,
                scriptSha256 = scriptSha256,
                mode = mode,
                seq = seq,
                prevHash = prevHash,
                payloadBytes = payloadBytes,
                commitment = commitment,
                revealNonce = revealNonce,
                roomKey = roomKey,
                reasonOrVersion = reasonOrVersion,
                catalogEntries = catalogEntries,
                chunkIndex = chunkIndex,
                totalChunks = totalChunks,
                totalBytes = totalBytes,
                authorPubkey = authorPubkey,
                roster = roster
            )
        }
    }
}

/**
 * Signed ephemeral broadcast packet (`MessageType.GAME_BROADCAST`, `0x2E`).
 */
sealed class GameBroadcastPacket {
    abstract fun encode(): ByteArray?

    data class OpenToPlayBeacon(
        val entries: List<GameCatalogWireEntry>,
        val expiresAtMs: Long
    ) : GameBroadcastPacket() {
        override fun encode(): ByteArray? {
            if (entries.isEmpty() || entries.size > GameWireConstants.MAX_BEACON_ENTRIES || expiresAtMs <= 0L) {
                return null
            }
            val encodedEntries = encodeCatalogEntries(entries, GameWireConstants.MAX_BEACON_ENTRIES) ?: return null
            val out = ByteArrayOutputStream()
            out.write(GameWireConstants.PROTOCOL_VERSION.toInt())
            out.write(KIND_BEACON.toInt())
            writeTlv(out, TLV_ENTRIES, encodedEntries)
            writeTlv(out, TLV_EXPIRES_AT, longToBe8(expiresAtMs))
            return out.toByteArray()
        }
    }

    data class RoomFrame(
        val matchId: ByteArray,
        val seq: Int,
        val nonce: ByteArray,
        val ciphertext: ByteArray
    ) : GameBroadcastPacket() {
        override fun encode(): ByteArray? {
            if (matchId.size != GameWireConstants.MATCH_ID_BYTES ||
                seq < 0 ||
                nonce.size != GameWireConstants.NONCE_BYTES ||
                ciphertext.isEmpty() ||
                ciphertext.size > GameWireConstants.MAX_ROOM_CIPHERTEXT_BYTES
            ) return null
            val out = ByteArrayOutputStream()
            out.write(GameWireConstants.PROTOCOL_VERSION.toInt())
            out.write(KIND_ROOM_FRAME.toInt())
            writeTlv(out, TLV_MATCH_ID, matchId)
            writeTlv(out, TLV_SEQ, intToBe4(seq))
            writeTlv(out, TLV_NONCE, nonce)
            writeTlv(out, TLV_CIPHERTEXT, ciphertext)
            return out.toByteArray()
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is RoomFrame &&
                matchId.contentEquals(other.matchId) &&
                seq == other.seq &&
                nonce.contentEquals(other.nonce) &&
                ciphertext.contentEquals(other.ciphertext))

        override fun hashCode(): Int {
            var r = matchId.contentHashCode()
            r = 31 * r + seq
            r = 31 * r + nonce.contentHashCode()
            r = 31 * r + ciphertext.contentHashCode()
            return r
        }
    }

    data class ProximityPing(
        val matchId: ByteArray,
        val playerToken: ByteArray,
        val epochSec: Long,
        val mac: ByteArray
    ) : GameBroadcastPacket() {
        override fun encode(): ByteArray? {
            if (matchId.size != GameWireConstants.MATCH_ID_BYTES ||
                playerToken.size != GameWireConstants.PROXIMITY_TOKEN_BYTES ||
                epochSec <= 0L ||
                mac.size != GameWireConstants.PROXIMITY_MAC_BYTES
            ) return null
            val out = ByteArrayOutputStream()
            out.write(GameWireConstants.PROTOCOL_VERSION.toInt())
            out.write(KIND_PROXIMITY_PING.toInt())
            writeTlv(out, TLV_MATCH_ID, matchId)
            writeTlv(out, TLV_PLAYER_TOKEN, playerToken)
            writeTlv(out, TLV_EPOCH_SEC, longToBe8(epochSec))
            writeTlv(out, TLV_MAC, mac)
            return out.toByteArray()
        }

        override fun equals(other: Any?): Boolean =
            this === other || (other is ProximityPing &&
                matchId.contentEquals(other.matchId) &&
                playerToken.contentEquals(other.playerToken) &&
                epochSec == other.epochSec &&
                mac.contentEquals(other.mac))

        override fun hashCode(): Int {
            var r = matchId.contentHashCode()
            r = 31 * r + playerToken.contentHashCode()
            r = 31 * r + epochSec.hashCode()
            r = 31 * r + mac.contentHashCode()
            return r
        }
    }

    companion object {
        const val KIND_BEACON: Byte = 0x01
        const val KIND_ROOM_FRAME: Byte = 0x02
        const val KIND_PROXIMITY_PING: Byte = 0x03

        private const val TLV_MATCH_ID: Byte = 0x01
        private const val TLV_ENTRIES: Byte = 0x02
        private const val TLV_EXPIRES_AT: Byte = 0x03
        private const val TLV_SEQ: Byte = 0x04
        private const val TLV_NONCE: Byte = 0x05
        private const val TLV_CIPHERTEXT: Byte = 0x06
        private const val TLV_PLAYER_TOKEN: Byte = 0x07
        private const val TLV_EPOCH_SEC: Byte = 0x08
        private const val TLV_MAC: Byte = 0x09

        fun decode(data: ByteArray): GameBroadcastPacket? {
            if (data.size < 2 || data.size > 4_096) return null
            if (data[0] != GameWireConstants.PROTOCOL_VERSION) return null
            val kind = data[1]

            var offset = 2
            val seen = mutableSetOf<Byte>()
            val fields = mutableMapOf<Byte, ByteArray>()
            while (offset < data.size) {
                if (offset + 3 > data.size) return null
                val type = data[offset]
                val length = ((data[offset + 1].toInt() and 0xFF) shl 8) or (data[offset + 2].toInt() and 0xFF)
                offset += 3
                if (offset + length > data.size) return null
                val value = data.copyOfRange(offset, offset + length)
                offset += length
                if (type in TLV_MATCH_ID..TLV_MAC) {
                    if (!seen.add(type)) return null
                    fields[type] = value
                }
            }

            return when (kind) {
                KIND_BEACON -> {
                    val entriesBytes = fields[TLV_ENTRIES] ?: return null
                    val expiresBytes = fields[TLV_EXPIRES_AT]?.takeIf { it.size == 8 } ?: return null
                    val entries = decodeCatalogEntries(entriesBytes, GameWireConstants.MAX_BEACON_ENTRIES)
                        ?.takeIf { it.isNotEmpty() } ?: return null
                    val expiresAtMs = be8ToLong(expiresBytes)
                    if (expiresAtMs <= 0L) return null
                    OpenToPlayBeacon(entries = entries, expiresAtMs = expiresAtMs)
                }
                KIND_ROOM_FRAME -> {
                    val matchId = fields[TLV_MATCH_ID]?.takeIf { it.size == GameWireConstants.MATCH_ID_BYTES } ?: return null
                    val seqBytes = fields[TLV_SEQ]?.takeIf { it.size == 4 } ?: return null
                    val nonce = fields[TLV_NONCE]?.takeIf { it.size == GameWireConstants.NONCE_BYTES } ?: return null
                    val ciphertext = fields[TLV_CIPHERTEXT]
                        ?.takeIf { it.isNotEmpty() && it.size <= GameWireConstants.MAX_ROOM_CIPHERTEXT_BYTES }
                        ?: return null
                    val seq = be4ToInt(seqBytes)
                    if (seq < 0) return null
                    RoomFrame(matchId = matchId, seq = seq, nonce = nonce, ciphertext = ciphertext)
                }
                KIND_PROXIMITY_PING -> {
                    val matchId = fields[TLV_MATCH_ID]?.takeIf { it.size == GameWireConstants.MATCH_ID_BYTES } ?: return null
                    val token = fields[TLV_PLAYER_TOKEN]?.takeIf { it.size == GameWireConstants.PROXIMITY_TOKEN_BYTES } ?: return null
                    val epochBytes = fields[TLV_EPOCH_SEC]?.takeIf { it.size == 8 } ?: return null
                    val mac = fields[TLV_MAC]?.takeIf { it.size == GameWireConstants.PROXIMITY_MAC_BYTES } ?: return null
                    val epochSec = be8ToLong(epochBytes)
                    if (epochSec <= 0L) return null
                    ProximityPing(matchId = matchId, playerToken = token, epochSec = epochSec, mac = mac)
                }
                else -> null
            }
        }
    }
}

private fun writeTlv(out: ByteArrayOutputStream, type: Byte, value: ByteArray) {
    out.write(type.toInt())
    out.write((value.size ushr 8) and 0xFF)
    out.write(value.size and 0xFF)
    out.write(value)
}

private fun intToBe4(value: Int): ByteArray =
    ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(value).array()

private fun be4ToInt(bytes: ByteArray): Int =
    ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).int

private fun longToBe8(value: Long): ByteArray =
    ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putLong(value).array()

private fun be8ToLong(bytes: ByteArray): Long =
    ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).long

private fun decodeUtf8Strict(bytes: ByteArray): String? = runCatching {
    bytes.decodeToString(throwOnInvalidSequence = true)
}.getOrNull()

private fun encodeCatalogEntries(entries: List<GameCatalogWireEntry>, maxEntries: Int): ByteArray? {
    if (entries.size > maxEntries) return null
    val out = ByteArrayOutputStream()
    for (entry in entries) {
        val slugBytes = entry.slug.toByteArray(Charsets.UTF_8)
        if (slugBytes.isEmpty() ||
            slugBytes.size > GameWireConstants.MAX_SLUG_BYTES ||
            !GameWireConstants.SLUG_REGEX.matches(entry.slug) ||
            entry.sha256Prefix.size != GameWireConstants.SHA256_PREFIX_BYTES
        ) return null
        out.write(slugBytes.size)
        out.write(slugBytes)
        out.write(entry.sha256Prefix)
        out.write(if (entry.openToPlay) 1 else 0)
    }
    return out.toByteArray()
}

private fun decodeCatalogEntries(data: ByteArray, maxEntries: Int): List<GameCatalogWireEntry>? {
    val result = mutableListOf<GameCatalogWireEntry>()
    var offset = 0
    while (offset < data.size) {
        if (result.size >= maxEntries) return null
        val slugLen = data[offset++].toInt() and 0xFF
        if (slugLen == 0 || slugLen > GameWireConstants.MAX_SLUG_BYTES) return null
        if (offset + slugLen + GameWireConstants.SHA256_PREFIX_BYTES + 1 > data.size) return null
        val slug = decodeUtf8Strict(data.copyOfRange(offset, offset + slugLen)) ?: return null
        if (!GameWireConstants.SLUG_REGEX.matches(slug)) return null
        offset += slugLen
        val shaPrefix = data.copyOfRange(offset, offset + GameWireConstants.SHA256_PREFIX_BYTES)
        offset += GameWireConstants.SHA256_PREFIX_BYTES
        val flags = data[offset++].toInt() and 0xFF
        result += GameCatalogWireEntry(slug = slug, sha256Prefix = shaPrefix, openToPlay = (flags and 0x01) != 0)
    }
    return result
}

private fun encodeRoster(roster: List<GameRosterWireEntry>): ByteArray? {
    if (roster.size > GameWireConstants.MAX_ROSTER_PLAYERS) return null
    val out = ByteArrayOutputStream()
    for (entry in roster) {
        val tokenBytes = entry.playerToken.toByteArray(Charsets.UTF_8)
        if (tokenBytes.isEmpty() || tokenBytes.size > 16 || entry.peerIdBytes.size != 8) return null
        out.write(tokenBytes.size)
        out.write(tokenBytes)
        out.write(entry.peerIdBytes)
    }
    return out.toByteArray()
}

private fun decodeRoster(data: ByteArray): List<GameRosterWireEntry>? {
    val result = mutableListOf<GameRosterWireEntry>()
    var offset = 0
    while (offset < data.size) {
        if (result.size >= GameWireConstants.MAX_ROSTER_PLAYERS) return null
        val tokenLen = data[offset++].toInt() and 0xFF
        if (tokenLen == 0 || tokenLen > 16 || offset + tokenLen + 8 > data.size) return null
        val token = decodeUtf8Strict(data.copyOfRange(offset, offset + tokenLen)) ?: return null
        offset += tokenLen
        val peerBytes = data.copyOfRange(offset, offset + 8)
        offset += 8
        result += GameRosterWireEntry(playerToken = token, peerIdBytes = peerBytes)
    }
    return result
}

private fun ByteArray?.contentEqualsNullable(other: ByteArray?): Boolean = when {
    this == null && other == null -> true
    this == null || other == null -> false
    else -> this.contentEquals(other)
}
