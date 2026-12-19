package com.bitchat.android.groups

import com.bitchat.android.util.dataFromHexString
import com.bitchat.android.util.hexEncodedString
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest

internal class GroupTlvValueTooLongException :
    IllegalArgumentException("group TLV value exceeds UInt16")

/** `type(1) ‖ length(2, big endian) ‖ value` fields shared by every group payload. */
internal object GroupTlv {
    class Field(val type: Int, val value: ByteArray)

    fun encode(fields: List<Pair<Int, ByteArray>>): ByteArray {
        val output = ByteArrayOutputStream()
        fields.forEach { (type, value) ->
            if (value.size > 0xffff) throw GroupTlvValueTooLongException()
            output.write(type)
            output.write(value.size ushr 8)
            output.write(value.size)
            output.write(value)
        }
        return output.toByteArray()
    }

    fun parse(data: ByteArray): List<Field>? {
        val fields = mutableListOf<Field>()
        var offset = 0
        while (offset < data.size) {
            if (offset + 3 > data.size) return null
            val type = data[offset].toInt() and 0xff
            val length = ((data[offset + 1].toInt() and 0xff) shl 8) or
                (data[offset + 2].toInt() and 0xff)
            offset += 3
            if (offset + length > data.size) return null
            fields += Field(type, data.copyOfRange(offset, offset + length))
            offset += length
        }
        return fields
    }

    fun epochData(epoch: Long): ByteArray {
        require(epoch in 0..0xffff_ffffL)
        return uint32(epoch.toInt())
    }

    fun epoch(data: ByteArray): Long? =
        if (data.size == 4) ByteBuffer.wrap(data).int.toLong() and 0xffff_ffffL else null

    fun uint32(value: Int): ByteArray = ByteBuffer.allocate(4).putInt(value).array()

    fun timestampData(timestampMs: Long): ByteArray =
        ByteBuffer.allocate(8).putLong(timestampMs).array()

    /** Values above [Long.MAX_VALUE] come back negative. Callers reject them as out of range. */
    fun timestamp(data: ByteArray): Long? =
        if (data.size == 8) ByteBuffer.wrap(data).long else null

    fun strictUtf8(data: ByteArray): String? = try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(data))
            .toString()
    } catch (_: java.nio.charset.CharacterCodingException) {
        null
    }
}

/** `count ‖ (fingerprint(32) ‖ signingKey(32) ‖ nicknameLength ‖ nickname)*` */
internal object GroupRosterCoding {
    private const val MAX_NICKNAME_BYTES = 64

    fun encode(members: List<GroupMember>): ByteArray? {
        if (members.size > BitchatGroup.MAX_MEMBERS) return null
        val output = ByteArrayOutputStream()
        output.write(members.size)
        members.forEach { member ->
            val fingerprint = fixedHex(member.fingerprint) ?: return null
            if (member.signingKey.size != 32) return null
            val nickname = truncatedNickname(member.nickname)
            output.write(fingerprint)
            output.write(member.signingKey)
            output.write(nickname.size)
            output.write(nickname)
        }
        return output.toByteArray()
    }

    fun decode(data: ByteArray): List<GroupMember>? {
        if (data.isEmpty()) return null
        val count = data[0].toInt() and 0xff
        if (count > BitchatGroup.MAX_MEMBERS) return null
        val members = ArrayList<GroupMember>(count)
        var offset = 1
        repeat(count) {
            if (offset + 65 > data.size) return null
            val fingerprint = data.copyOfRange(offset, offset + 32).hexEncodedString()
            val signingKey = data.copyOfRange(offset + 32, offset + 64)
            val nicknameLength = data[offset + 64].toInt() and 0xff
            offset += 65
            if (offset + nicknameLength > data.size) return null
            val nickname = GroupTlv.strictUtf8(data.copyOfRange(offset, offset + nicknameLength))
                ?: return null
            offset += nicknameLength
            members += GroupMember(fingerprint, signingKey, nickname)
        }
        return members.takeIf { offset == data.size }
    }

    private fun truncatedNickname(nickname: String): ByteArray {
        val output = ByteArrayOutputStream()
        var offset = 0
        while (offset < nickname.length) {
            val codePoint = nickname.codePointAt(offset)
            val bytes = String(Character.toChars(codePoint)).toByteArray(Charsets.UTF_8)
            if (output.size() + bytes.size > MAX_NICKNAME_BYTES) break
            output.write(bytes)
            offset += Character.charCount(codePoint)
        }
        return output.toByteArray()
    }
}

/** Decodes exactly 32 bytes of hex, or returns null. */
internal fun fixedHex(hex: String?): ByteArray? {
    if (hex == null || hex.length != 64) return null
    return hex.dataFromHexString()?.takeIf { it.size == 32 }
}

internal fun sha256(data: ByteArray): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(data)

internal fun concat(vararg arrays: ByteArray): ByteArray {
    val output = ByteArrayOutputStream(arrays.sumOf(ByteArray::size))
    arrays.forEach(output::write)
    return output.toByteArray()
}
