package com.bitchat.android.features.video

/** Destination for one live stream's packets. Calls come from the capture's sender thread. */
fun interface LiveVideoTarget {
    fun send(packet: ByteArray)

    /** Packets queued on the busiest outbound link (0 when unknown); drives congestion control. */
    fun backlog(): Int = 0

    /** Packets per second the route carries before any viewer has reported on it. */
    fun packetBudgetPerSecond(): Int = 24

    /** The one peer a private stream goes to; null for the public mesh. */
    val peerID: String? get() = null

    companion object {
        fun of(
            send: (ByteArray) -> Unit,
            backlog: () -> Int,
            packetBudget: () -> Int,
            peerID: String? = null
        ): LiveVideoTarget = object : LiveVideoTarget {
            override fun send(packet: ByteArray) = send(packet)
            override fun backlog(): Int = backlog()
            override fun packetBudgetPerSecond(): Int = packetBudget()
            override val peerID: String? = peerID
        }
    }
}
