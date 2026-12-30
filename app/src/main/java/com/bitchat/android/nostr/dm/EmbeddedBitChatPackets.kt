package com.bitchat.android.nostr.dm

import com.bitchat.android.protocol.BitchatPacket

/** Decodes the packet in the `bitchat1:` text that BitChat clients send inside Nostr DMs. */
internal fun decodeEmbeddedBitChatPacket(content: String): BitchatPacket? {
    val base64Content = content.removePrefix("bitchat1:")
    val packetData = NostrEmbeddedPacketDecoder.decodeBounded(base64Content) ?: return null
    return BitchatPacket.fromBinaryData(packetData)
}
