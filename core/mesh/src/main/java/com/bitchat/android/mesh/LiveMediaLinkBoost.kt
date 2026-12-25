package com.bitchat.android.mesh

/**
 * Requests for fast BLE connection intervals while live media flows.
 *
 * The default balanced interval carries only a handful of 512-byte writes per second per link;
 * live video needs several times that. Holders (a live capture, a stream being watched) acquire
 * and release; the BLE transport applies the change to its client links.
 *
 * A hold names the peer the media flows to or from when there is one. Speeding up every link at
 * once makes them compete for the same radio time, so the transport speeds up only the named
 * peers' links while every hold names one.
 */
object LiveMediaLinkBoost {
    class Hold internal constructor(internal val peerID: String?)

    private val holds = ArrayList<Hold>()
    @Volatile private var active = false
    @Volatile private var targetPeers: Set<String>? = null

    /** Called with `true` whenever the wanted links change, and with `false` when no hold is left. */
    @Volatile var applier: ((Boolean) -> Unit)? = null

    /** Takes no lock, because the transport asks while it holds its own and [applier] needs that one. */
    val isActive: Boolean get() = active

    /** Peers whose links should be fast, or null for every link. Meaningless unless [isActive]. */
    fun targets(): Set<String>? = targetPeers

    /** [peerID] null asks for every link (a public stream reaches all neighbors). */
    @Synchronized
    fun acquire(peerID: String? = null): Hold {
        val hold = Hold(peerID)
        holds += hold
        refresh()
        return hold
    }

    @Synchronized
    fun release(hold: Hold) {
        if (holds.remove(hold)) refresh()
    }

    private fun refresh() {
        val wasActive = active
        val before = targetPeers
        val after = if (holds.any { it.peerID == null }) null else holds.mapNotNullTo(HashSet()) { it.peerID }
        targetPeers = after
        active = holds.isNotEmpty()
        if (active != wasActive || (active && before != after)) runCatching { applier?.invoke(active) }
    }
}
