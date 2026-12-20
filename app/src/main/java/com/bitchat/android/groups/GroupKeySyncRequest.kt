package com.bitchat.android.groups

import com.bitchat.android.util.hexEncodedString

/**
 * Member-signed request for the current group state, sent to an admin after seeing a message the
 * member cannot open. Travels as a key update. Its magic prefix keeps it from parsing as a state.
 */
class GroupKeySyncRequest private constructor(
    val groupID: ByteArray,
    val currentEpoch: Long,
    val observedEpoch: Long,
    val requesterFingerprint: String,
    val timestampMs: Long,
    private val signature: ByteArray
) {
    fun encode(): ByteArray = concat(
        MAGIC,
        GroupTlv.encode(
            listOf(
                FIELD_GROUP_ID to groupID,
                FIELD_CURRENT_EPOCH to GroupTlv.epochData(currentEpoch),
                FIELD_OBSERVED_EPOCH to GroupTlv.epochData(observedEpoch),
                FIELD_REQUESTER to requireNotNull(fixedHex(requesterFingerprint)),
                FIELD_TIMESTAMP to GroupTlv.timestampData(timestampMs),
                FIELD_SIGNATURE to signature
            )
        )
    )

    fun verify(signingKey: ByteArray): Boolean {
        val requester = fixedHex(requesterFingerprint) ?: return false
        return GroupCrypto.verify(
            signature,
            signingContent(groupID, currentEpoch, observedEpoch, requester, timestampMs),
            signingKey
        )
    }

    companion object {
        private const val FIELD_GROUP_ID = 0x01
        private const val FIELD_CURRENT_EPOCH = 0x02
        private const val FIELD_OBSERVED_EPOCH = 0x03
        private const val FIELD_REQUESTER = 0x04
        private const val FIELD_TIMESTAMP = 0x05
        private const val FIELD_SIGNATURE = 0x06
        private val MAGIC = "BCKS1\u0000".toByteArray()
        private val SIGNING_DOMAIN = "bitchat-group-keysync-v1".toByteArray()

        fun makeSigned(
            groupID: ByteArray,
            currentEpoch: Long,
            observedEpoch: Long,
            requesterFingerprint: String,
            timestampMs: Long,
            sign: (ByteArray) -> ByteArray?
        ): GroupKeySyncRequest? {
            val requester = fixedHex(requesterFingerprint) ?: return null
            val signature = sign(
                signingContent(groupID, currentEpoch, observedEpoch, requester, timestampMs)
            )?.takeIf { it.size == 64 } ?: return null
            return GroupKeySyncRequest(
                groupID, currentEpoch, observedEpoch, requesterFingerprint, timestampMs, signature
            )
        }

        fun decode(data: ByteArray): GroupKeySyncRequest? {
            if (data.size < MAGIC.size || !data.copyOf(MAGIC.size).contentEquals(MAGIC)) return null
            val values = GroupTlv.parse(data.copyOfRange(MAGIC.size, data.size))
                ?.associate { it.type to it.value } ?: return null
            return GroupKeySyncRequest(
                values[FIELD_GROUP_ID]?.takeIf { it.size == BitchatGroup.GROUP_ID_LENGTH }
                    ?: return null,
                values[FIELD_CURRENT_EPOCH]?.let(GroupTlv::epoch) ?: return null,
                values[FIELD_OBSERVED_EPOCH]?.let(GroupTlv::epoch) ?: return null,
                values[FIELD_REQUESTER]?.takeIf { it.size == 32 }?.hexEncodedString()
                    ?: return null,
                values[FIELD_TIMESTAMP]?.let(GroupTlv::timestamp) ?: return null,
                values[FIELD_SIGNATURE]?.takeIf { it.size == 64 } ?: return null
            )
        }

        private fun signingContent(
            groupID: ByteArray,
            currentEpoch: Long,
            observedEpoch: Long,
            requester: ByteArray,
            timestampMs: Long
        ): ByteArray = concat(
            SIGNING_DOMAIN,
            groupID,
            GroupTlv.epochData(currentEpoch),
            GroupTlv.epochData(observedEpoch),
            requester,
            GroupTlv.timestampData(timestampMs)
        )
    }
}
