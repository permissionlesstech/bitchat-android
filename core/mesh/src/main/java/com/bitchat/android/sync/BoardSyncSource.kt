package com.bitchat.android.sync

import com.bitchat.android.protocol.BitchatPacket
import com.bitchat.android.protocol.MessageType
import com.bitchat.android.protocol.sync.PacketIdUtil
import com.bitchat.android.protocol.sync.SyncTypeFlags
import com.bitchat.android.util.toHexString

/** Notices that take part in sync. They are kept in [com.bitchat.android.board.BoardStore]. */
internal class BoardSyncSource(private val livePackets: (() -> List<BitchatPacket>)?) {
    /** False on devices that keep no notices, which then ask for none. */
    val isKept: Boolean get() = livePackets != null

    fun candidates(types: SyncTypeFlags): List<Pair<String, BitchatPacket>> {
        if (!types.contains(MessageType.BOARD_POST)) return emptyList()
        return livePackets?.invoke().orEmpty()
            .map { PacketIdUtil.computeIdBytes(it).toHexString() to it }
    }
}
