package com.bitchat.android.groups

import com.bitchat.android.util.hexEncodedString
import java.io.ByteArrayOutputStream

/**
 * Admin-signed snapshot of a group: key, epoch, roster, admins and Nostr routes. Sent to one
 * member at a time, over a Noise session or a Nostr gift wrap.
 *
 * Authenticity rests only on signature v3, which covers every field. See [IosLegacySignatures]
 * for the older signature in field 0x07.
 */
class GroupStatePayload private constructor(
    val group: BitchatGroup,
    val key: ByteArray,
    /** The admin who signed this state. */
    val signerFingerprint: String,
    private val iosLegacySignature: ByteArray?,
    private val signature: ByteArray
) {
    fun encode(): ByteArray? {
        val roster = GroupRosterCoding.encode(group.members) ?: return null
        val creator = fixedHex(group.creatorFingerprint) ?: return null
        val legacySignature = iosLegacySignature ?: return null
        val fields = mutableListOf(
            FIELD_GROUP_ID to group.groupID,
            FIELD_NAME to group.name.toByteArray(),
            FIELD_KEY to key,
            FIELD_EPOCH to GroupTlv.epochData(group.epoch),
            FIELD_ROSTER to roster,
            FIELD_CREATOR to creator,
            FIELD_IOS_LEGACY_SIGNATURE to legacySignature
        )
        encodeRouting(group.members)?.let { fields += FIELD_ROUTING to it }
        if (carriesAdminFields(group, signerFingerprint)) {
            fields += FIELD_ADMINS to (encodeAdmins(group.adminFingerprints) ?: return null)
            fields += FIELD_SIGNER to (fixedHex(signerFingerprint) ?: return null)
            fields += FIELD_CREW_MODE to byteArrayOf(if (group.crewModeEnabled) 1 else 0)
        }
        fields += FIELD_SIGNATURE_V3 to signature
        return try {
            GroupTlv.encode(fields)
        } catch (_: GroupTlvValueTooLongException) {
            null
        }
    }

    /**
     * Verifies that an admin signed this exact state.
     *
     * For a group that is already stored, pass it as [existing]. The signer must then be an admin
     * of the stored group and use the signing key stored for them, so a state cannot grant its own
     * author any authority.
     */
    fun verify(existing: BitchatGroup?): Boolean {
        val authority = existing ?: group
        if (!authority.isAdmin(signerFingerprint)) return false
        val signer = group.member(signerFingerprint) ?: return false
        if (existing != null) {
            val stored = existing.member(signerFingerprint) ?: return false
            if (!stored.signingKey.contentEquals(signer.signingKey)) return false
        }
        val content = signingContent(group, key, signerFingerprint) ?: return false
        return GroupCrypto.verify(signature, content, signer.signingKey)
    }

    companion object {
        private const val FIELD_GROUP_ID = 0x01
        private const val FIELD_NAME = 0x02
        private const val FIELD_KEY = 0x03
        private const val FIELD_EPOCH = 0x04
        private const val FIELD_ROSTER = 0x05
        private const val FIELD_CREATOR = 0x06
        private const val FIELD_IOS_LEGACY_SIGNATURE = 0x07
        private const val FIELD_ROUTING = 0x08
        private const val FIELD_ADMINS = 0x09
        private const val FIELD_SIGNER = 0x0a
        private const val FIELD_CREW_MODE = 0x0b
        private const val FIELD_SIGNATURE_V3 = 0x0c

        private val SIGNING_DOMAIN = "bitchat-group-v3".toByteArray()

        fun makeSigned(
            group: BitchatGroup,
            key: ByteArray,
            signerFingerprint: String,
            sign: (ByteArray) -> ByteArray?
        ): GroupStatePayload? {
            val roster = GroupRosterCoding.encode(group.members) ?: return null
            val content = signingContent(group, key, signerFingerprint) ?: return null
            val signature = sign(content)?.takeIf { it.size == 64 } ?: return null
            val legacy = sign(
                IosLegacySignatures.stateContent(group, key, roster, signerFingerprint)
            )?.takeIf { it.size == 64 } ?: return null
            return GroupStatePayload(group, key, signerFingerprint, legacy, signature)
        }

        fun decode(data: ByteArray): GroupStatePayload? {
            val fields = GroupTlv.parse(data) ?: return null
            // A repeated known field would make the signed content ambiguous.
            val known = fields.filter { it.type in FIELD_GROUP_ID..FIELD_SIGNATURE_V3 }
            if (known.distinctBy { it.type }.size != known.size) return null
            val values = known.associate { it.type to it.value }

            val groupID = values[FIELD_GROUP_ID] ?: return null
            val name = values[FIELD_NAME]?.let(GroupTlv::strictUtf8) ?: return null
            val key = values[FIELD_KEY]
                ?.takeIf { it.size == BitchatGroup.KEY_LENGTH && it.any { byte -> byte != 0.toByte() } }
                ?: return null
            val epoch = values[FIELD_EPOCH]?.let(GroupTlv::epoch) ?: return null
            val creator = values[FIELD_CREATOR]?.takeIf { it.size == 32 }?.hexEncodedString()
                ?: return null
            val signature = values[FIELD_SIGNATURE_V3]?.takeIf { it.size == 64 } ?: return null
            var members = values[FIELD_ROSTER]?.let(GroupRosterCoding::decode) ?: return null
            values[FIELD_ROUTING]?.let { raw ->
                val routes = decodeRouting(raw) ?: return null
                members = members.map { it.copy(nostrPubkeyHex = routes[it.fingerprint]) }
                // Rejects repeated, unknown or reordered entries.
                if (encodeRouting(members)?.contentEquals(raw) != true) return null
            }
            val admins = values[FIELD_ADMINS]?.let { decodeAdmins(it) ?: return null }
                ?: listOf(creator)
            val signer = values[FIELD_SIGNER]?.let {
                if (it.size != 32) return null
                it.hexEncodedString()
            } ?: creator
            val crewMode = values[FIELD_CREW_MODE]?.let {
                if (it.size != 1) return null
                it[0] == 1.toByte()
            } ?: false

            val group = BitchatGroup(
                groupID, name, epoch, members, creator, admins.distinct(), crewMode
            )
            if (!group.isWellFormed) return null
            return GroupStatePayload(group, key, signer, null, signature)
        }

        internal fun carriesAdminFields(group: BitchatGroup, signerFingerprint: String): Boolean =
            signerFingerprint != group.creatorFingerprint ||
                group.adminFingerprints != listOf(group.creatorFingerprint) ||
                group.crewModeEnabled

        internal fun adminDigest(admins: List<String>): ByteArray =
            sha256(admins.sorted().joinToString(",").toByteArray())

        internal fun signingContent(
            group: BitchatGroup,
            key: ByteArray,
            signerFingerprint: String
        ): ByteArray? {
            val roster = GroupRosterCoding.encode(group.members) ?: return null
            return concat(
                SIGNING_DOMAIN,
                group.groupID,
                GroupTlv.epochData(group.epoch),
                sha256(key),
                sha256(roster),
                sha256(group.name.toByteArray()),
                sha256(group.creatorFingerprint.toByteArray()),
                adminDigest(group.adminFingerprints),
                sha256(signerFingerprint.toByteArray()),
                byteArrayOf(if (group.crewModeEnabled) 1 else 0),
                sha256(encodeRouting(group.members) ?: ByteArray(0))
            )
        }

        private fun encodeAdmins(admins: List<String>): ByteArray? {
            if (admins.isEmpty() || admins.size > BitchatGroup.MAX_MEMBERS) return null
            val output = ByteArrayOutputStream()
            output.write(admins.size)
            admins.forEach { output.write(fixedHex(it) ?: return null) }
            return output.toByteArray()
        }

        private fun decodeAdmins(data: ByteArray): List<String>? {
            val count = data.firstOrNull()?.toInt()?.and(0xff) ?: return null
            if (count !in 1..BitchatGroup.MAX_MEMBERS || data.size != 1 + count * 32) return null
            return List(count) { index ->
                data.copyOfRange(1 + index * 32, 33 + index * 32).hexEncodedString()
            }
        }

        /** `count ‖ (fingerprint ‖ nostrPubkey)*` in roster order, or null when no route is known. */
        private fun encodeRouting(members: List<GroupMember>): ByteArray? {
            val routes = members.mapNotNull { member ->
                val pubkey = fixedHex(member.nostrPubkeyHex) ?: return@mapNotNull null
                val fingerprint = fixedHex(member.fingerprint) ?: return@mapNotNull null
                fingerprint + pubkey
            }
            if (routes.isEmpty() || routes.size > BitchatGroup.MAX_MEMBERS) return null
            return concat(byteArrayOf(routes.size.toByte()), *routes.toTypedArray())
        }

        private fun decodeRouting(data: ByteArray): Map<String, String>? {
            val count = data.firstOrNull()?.toInt()?.and(0xff) ?: return null
            if (count !in 1..BitchatGroup.MAX_MEMBERS || data.size != 1 + count * 64) return null
            return (0 until count).associate { index ->
                val start = 1 + index * 64
                data.copyOfRange(start, start + 32).hexEncodedString() to
                    data.copyOfRange(start + 32, start + 64).hexEncodedString()
            }
        }
    }
}
