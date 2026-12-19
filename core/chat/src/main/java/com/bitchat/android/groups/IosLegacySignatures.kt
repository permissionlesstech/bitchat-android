package com.bitchat.android.groups

/**
 * Write-only support for the older group signatures that iOS still insists on.
 *
 * Android authenticates group messages with message signature v2 and group states with state
 * signature v3. It never reads or trusts the older ones. Every iOS release that understands the
 * new signatures also rejects a payload whose old signature is missing or wrong, so Android has
 * to send both. Delete this file and its two callers once iOS stops requiring them.
 */
internal object IosLegacySignatures {
    private val MESSAGE_V1 = "bitchat-group-msg-v1".toByteArray()
    private val STATE_V1 = "bitchat-group-v1".toByteArray()
    private val STATE_V2 = "bitchat-group-v2".toByteArray()

    fun messageContent(
        groupID: ByteArray,
        epoch: Long,
        messageID: String,
        timestampMs: Long,
        content: String
    ): ByteArray = concat(
        MESSAGE_V1,
        groupID,
        GroupTlv.epochData(epoch),
        messageID.toByteArray(),
        GroupTlv.timestampData(timestampMs),
        content.toByteArray()
    )

    /** iOS picks the state v2 bytes only when a state carries co-admin or crew information. */
    fun stateContent(
        group: BitchatGroup,
        key: ByteArray,
        rosterBlob: ByteArray,
        signerFingerprint: String
    ): ByteArray {
        val common = concat(
            group.groupID,
            GroupTlv.epochData(group.epoch),
            sha256(key),
            sha256(rosterBlob),
            sha256(group.name.toByteArray())
        )
        if (!GroupStatePayload.carriesAdminFields(group, signerFingerprint)) {
            return concat(STATE_V1, common)
        }
        return concat(
            STATE_V2,
            common,
            GroupStatePayload.adminDigest(group.adminFingerprints),
            sha256(signerFingerprint.toByteArray()),
            byteArrayOf(if (group.crewModeEnabled) 1 else 0)
        )
    }
}
