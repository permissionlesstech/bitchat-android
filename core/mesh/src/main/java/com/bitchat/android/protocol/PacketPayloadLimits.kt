package com.bitchat.android.protocol

/**
 * Receive-side ceilings on how large a packet's payload may be, per type.
 *
 * A compressed frame declares its original size, and raw DEFLATE lets ~1 KB on
 * air stand for ~1 MB decoded; fragment reassembly lets a large uncompressed
 * frame arrive as a stream of small, compressed fragments. Accepted packets are
 * then held at their decoded size, relayed, and re-served by gossip sync, so a
 * single frame-wide ceiling turns airtime into memory on every node.
 * [BinaryProtocol] enforces these caps on every decoded payload, compressed or
 * not. Only the types that carry media keep the framed-file ceiling; every other
 * type is capped at no less than twice the largest payload any shipping iOS or
 * Android encoder produces for it. Media-carrying types also use iOS's tighter
 * 32:1 deflate expansion cap. Other senders are unchanged; media senders leave a
 * payload uncompressed when compression would exceed that cap.
 *
 * Values match iOS `PacketPayloadLimits` (bitchat#1719), except that media types
 * keep Android's own [com.bitchat.android.util.AppConstants.Protocol.MAX_PAYLOAD_LENGTH].
 *
 * | Type                           | Largest legitimate payload                           | Cap                |
 * |--------------------------------|------------------------------------------------------|--------------------|
 * | FILE_TRANSFER, NOISE_ENCRYPTED | file + name/MIME TLVs (+ Noise framing for private)  | MAX_PAYLOAD_LENGTH |
 * | MESSAGE, group message         | 65,535 B: public messages are v1 frames              | 128 KiB            |
 * | courier envelope, Nostr carrier| 16 KiB ciphertext/event + TLVs (iOS only)            | 64 KiB             |
 * | REQUEST_SYNC                   | ~2.1 KB: 1,024 B GCS filter + fragment-ID filter     | 8 KiB              |
 * | FRAGMENT                       | <= 513 B: 13 B header + chunk                        | 1,280 B            |
 * | ANNOUNCE, LEAVE, NOISE_HANDSHAKE, VOICE_FRAME, VIDEO_FRAME, BOARD_POST, CREW_BEACON, prekey bundle, ping, pong | <= ~750 B | 4 KiB |
 * | unknown / future types         | a v1 frame (65,535 B) stays relayable                | 128 KiB            |
 *
 * A future type that needs more than a v1 frame must be added here before it
 * ships, or current receivers will drop it at decode.
 */
object PacketPayloadLimits {
    /**
     * Raw DEFLATE's hard expansion ceiling: every 258-byte match costs at least a
     * 1-bit length code plus a 1-bit distance code. A declared original size
     * beyond this multiple of the compressed bytes cannot be produced by any
     * stream, so it is rejected before the output buffer is allocated.
     */
    const val MAX_DEFLATE_RATIO = 1032

    /**
     * Tighter expansion ceiling for media-class frames: legitimate media is
     * already compressed and Noise ciphertext is incompressible, so a higher
     * ratio only admits decompression bombs. Matches iOS.
     */
    const val MAX_MEDIA_DEFLATE_RATIO = 32

    /** Largest deflate expansion accepted for a packet of [type]. */
    fun maxDeflateRatio(type: UByte): Int = when (MessageType.fromValue(type)) {
        MessageType.FILE_TRANSFER, MessageType.NOISE_ENCRYPTED -> MAX_MEDIA_DEFLATE_RATIO
        else -> MAX_DEFLATE_RATIO
    }

    private const val FRAGMENT_BYTES = 1_280
    private const val CONTROL_BYTES = 4 * 1024
    private const val REQUEST_SYNC_BYTES = 8 * 1024
    private const val ENVELOPE_BYTES = 64 * 1024
    private const val TWICE_V1_FRAME_BYTES = 128 * 1024

    /**
     * Worst-case framed file payload size matching iOS `FileTransferLimits.maxFramedFileBytes`:
     * 1 MiB file + max fileName/mimeType TLVs (18 + 2 * 65,535) +
     * v2 header, sender, recipient, and signature (16 + 8 + 8 + 64) = 1,179,760 bytes.
     */
    const val MAX_FRAMED_FILE_BYTES =
        (1 * 1024 * 1024) + (18 + 2 * 65_535) + (16 + 8 + 8 + 64)

    /**
     * Everything an outer frame can carry besides its payload: v2 header (16),
     * sender (8), recipient (8), widest route (1 + 255 * 8), compressed-size
     * field (4), signature (64), and maximum MessagePadding (255). Matches iOS.
     */
    const val MAX_FRAME_OVERHEAD_BYTES = 16 + 8 + 8 + (1 + 255 * 8) + 4 + 64 + 255

    // iOS-only types this client does not decode yet; capped the same way iOS caps them
    // so they stay relayable without becoming a memory amplifier.
    private const val COURIER_ENVELOPE: UByte = 0x04u
    private const val PREKEY_BUNDLE: UByte = 0x24u
    private const val PING: UByte = 0x26u
    private const val PONG: UByte = 0x27u

    /** Largest decoded payload accepted for a packet of [type], whether it arrived compressed or not. */
    fun maxPayloadBytes(type: UByte): Int {
        when (MessageType.fromValue(type)) {
            MessageType.FILE_TRANSFER, MessageType.NOISE_ENCRYPTED ->
                return com.bitchat.android.util.AppConstants.Protocol.MAX_PAYLOAD_LENGTH
            MessageType.MESSAGE, MessageType.GROUP_MESSAGE, MessageType.CASHU_REQUEST ->
                return TWICE_V1_FRAME_BYTES
            MessageType.NOSTR_CARRIER -> return ENVELOPE_BYTES
            MessageType.REQUEST_SYNC -> return REQUEST_SYNC_BYTES
            MessageType.FRAGMENT -> return FRAGMENT_BYTES
            MessageType.ANNOUNCE, MessageType.LEAVE, MessageType.NOISE_HANDSHAKE,
            MessageType.VOICE_FRAME, MessageType.VIDEO_FRAME, MessageType.CASHU_CANCEL,
            MessageType.BOARD_POST, MessageType.CREW_BEACON -> return CONTROL_BYTES
            null -> Unit
        }
        return when (type) {
            COURIER_ENVELOPE -> ENVELOPE_BYTES
            PREKEY_BUNDLE, PING, PONG -> CONTROL_BYTES
            else -> TWICE_V1_FRAME_BYTES
        }
    }

    /**
     * Largest encoded frame, padding included, that fragment reassembly will
     * buffer for a stream claiming [type]. Matches iOS `PacketPayloadLimits.maxFrameBytes`.
     *
     * Media types (`FILE_TRANSFER`, `NOISE_ENCRYPTED`) use iOS's framed-file
     * ceiling (`MAX_FRAMED_FILE_BYTES + MAX_FRAME_OVERHEAD_BYTES = 1,182,156 B`)
     * so mesh reassembly stays bounded and interoperable with iOS.
     */
    fun maxFrameBytes(type: UByte): Int {
        val payloadCap = when (MessageType.fromValue(type)) {
            MessageType.FILE_TRANSFER, MessageType.NOISE_ENCRYPTED -> MAX_FRAMED_FILE_BYTES
            else -> maxPayloadBytes(type)
        }
        return payloadCap + MAX_FRAME_OVERHEAD_BYTES
    }
}
