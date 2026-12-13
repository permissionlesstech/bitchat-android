package com.bitchat.android.model

import com.bitchat.android.crypto.PeerIdRotation
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import java.nio.ByteBuffer

/** A direct, non-authoritative presence hint scoped to one authenticated Noise session. */
internal class RotatingPresence(
    val epoch: UInt,
    val outgoing: BitchatPacket,
    private val remoteAlias: ByteArray,
    private val expectedTag: ByteArray
) {
    fun matches(packet: BitchatPacket, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (packet.type != MessageType.ANNOUNCE_V2.value || packet.version.toInt() != 1 ||
            packet.ttl.toInt() != 1 || packet.recipientID != null || packet.signature != null ||
            packet.route != null || !packet.senderID.contentEquals(remoteAlias) ||
            !PeerIdRotation.isEpochAccepted(epoch, epochAt(nowMs)) ||
            packet.timestamp / 3_600_000uL != epoch.toULong() || packet.payload.size != 76
        ) return false
        val presence = AnnounceV2.decode(packet.payload) ?: return false
        return presence.epoch == epoch && presence.capabilities == PeerCapabilities.PEER_ID_ROTATION &&
            presence.bridgeGeohash == null && PeerIdRotation.tagBlockContains(presence.recognitionTags, expectedTag)
    }

    companion object {
        // Enable only in coordinated interoperability builds. v1 is still linkable.
        const val enabled = false

        fun epochAt(nowMs: Long = System.currentTimeMillis()): UInt =
            PeerIdRotation.epoch(nowMs.coerceAtLeast(0) / 1_000)

        fun binding(
            localPrivate: ByteArray, localPublic: ByteArray, sign: (ByteArray) -> ByteArray?,
            nowMs: Long = System.currentTimeMillis()
        ): ByteArray? {
            val epoch = epochAt(nowMs)
            val alias = PeerIdRotation.peerId(PeerIdRotation.rotationSecret(localPrivate), epoch)
            val signature = sign(PeerIdRotation.bindingMessage(epoch, alias, localPublic)) ?: return null
            if (signature.size != 64) return null
            return ByteBuffer.allocate(76).putInt(epoch.toInt()).put(alias).put(signature).array()
        }

        // The caller supplies the exact authenticated session's remote static and Ed25519 keys.
        fun verify(
            binding: ByteArray, remoteStatic: ByteArray, signingKey: ByteArray,
            localPrivate: ByteArray, localPublic: ByteArray, nowMs: Long = System.currentTimeMillis()
        ): RotatingPresence? {
            if (binding.size != 76 || remoteStatic.size != 32 || signingKey.size != 32) return null
            val epoch = ByteBuffer.wrap(binding).int.toUInt()
            val current = epochAt(nowMs)
            if (!PeerIdRotation.isEpochAccepted(epoch, current)) return null
            val alias = binding.copyOfRange(4, 12)
            val key = try {
                if (!PeerIdRotation.verifyBindingSignature(
                        binding.copyOfRange(12, 76), signingKey, epoch, alias, remoteStatic
                    )
                ) return null
                PeerIdRotation.recognitionKey(PeerIdRotation.x25519SharedSecret(localPrivate, remoteStatic))
            } catch (_: IllegalArgumentException) {
                return null
            } catch (_: IllegalStateException) {
                return null
            }
            val localAlias = PeerIdRotation.peerId(PeerIdRotation.rotationSecret(localPrivate), current)
            val tag = PeerIdRotation.recognitionTag(key, current, localPublic, remoteStatic, localAlias)
            val payload = AnnounceV2(
                current, PeerIdRotation.paddedTagBlock(listOf(tag)), PeerCapabilities.PEER_ID_ROTATION
            ).encode()
            val outgoing = BitchatPacket(
                type = MessageType.ANNOUNCE_V2.value, senderID = localAlias,
                timestamp = nowMs.coerceAtLeast(0).toULong(), payload = payload, ttl = 1u
            )
            return RotatingPresence(
                epoch, outgoing, alias,
                PeerIdRotation.recognitionTag(key, epoch, remoteStatic, localPublic, alias)
            )
        }
    }
}
