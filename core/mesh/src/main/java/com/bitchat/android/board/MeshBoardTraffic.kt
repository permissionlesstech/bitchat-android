package com.bitchat.android.board

import com.bitchat.android.mesh.BroadcastPacketPolicy
import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType

/** Receives `BOARD_POST` packets from every mesh transport. */
object MeshBoardTraffic {
    /** Null in apps that only relay notices and do not keep them, such as Wear. */
    @Volatile
    var store: BoardStore? = null

    /** An unsigned packet from us, now. */
    fun createPacket(payload: ByteArray, senderID: ByteArray, ttl: UByte): BitchatPacket = BitchatPacket(
        type = MessageType.BOARD_POST.value,
        senderID = senderID,
        timestamp = System.currentTimeMillis().toULong(),
        payload = payload,
        ttl = ttl
    )

    /** Checks and keeps a packet from the mesh or from us. Returns whether [packet] may be relayed. */
    fun receive(packet: BitchatPacket, nowMs: Long): Boolean {
        if (!BroadcastPacketPolicy.isBroadcast(packet)) return false
        if ((packet.wirePayload?.bytes?.size ?: 0) > BoardWire.MAX_PAYLOAD_BYTES) return false
        val wire = BoardWire.decode(packet.payload)?.takeIf { it.hasValidSignature() } ?: return false
        val store = store ?: return wire !is BoardPost || BoardStore.isCredible(wire, nowMs)
        return store.ingest(wire, packet) != BoardIngestResult.REJECTED
    }
}
