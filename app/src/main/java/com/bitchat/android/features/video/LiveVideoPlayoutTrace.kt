package com.bitchat.android.features.video

/**
 * Diagnostics for Mesh Lab: when each unit of a stream was released, shown and heard.
 * Every entry starts with the unit's stream time in ms; the other values are `System.nanoTime()`.
 */
class LiveVideoPlayoutTrace {
    /** `[ptsMs, released by the assembler]` */
    val videoUnits = ArrayList<LongArray>()
    val audioUnits = ArrayList<LongArray>()
    /** `[ptsMs, handed to the display, render timestamp asked for or 0]` */
    val videoFrames = ArrayList<LongArray>()
    /** `[ptsMs, reaches the speaker]` */
    val audioPlayed = ArrayList<LongArray>()
    /** `[wire sequence, arrival nanoTime, arrival wall clock ms, sender's packet timestamp ms]` */
    val packets = ArrayList<LongArray>()

    @Synchronized
    fun add(list: ArrayList<LongArray>, vararg values: Long) {
        if (list.size < MAX_ENTRIES) list.add(values)
    }

    @Synchronized
    fun copy(list: ArrayList<LongArray>): List<LongArray> = list.toList()

    private companion object {
        const val MAX_ENTRIES = 20_000
    }
}

/** The traces of the latest streams, by stream ID. A stream that reopens goes on with its own. */
internal class LiveVideoPlayoutTraces {
    @Volatile var enabled = false
    private val traces = object : LinkedHashMap<String, LiveVideoPlayoutTrace>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, LiveVideoPlayoutTrace>?) =
            size > MAX_STREAMS
    }

    /** The trace to record [streamID] in, or null while tracing is off. */
    fun recorderFor(streamID: String): LiveVideoPlayoutTrace? =
        if (!enabled) null else synchronized(traces) { traces.getOrPut(streamID, ::LiveVideoPlayoutTrace) }

    fun find(streamID: String): LiveVideoPlayoutTrace? = synchronized(traces) { traces[streamID] }

    private companion object {
        const val MAX_STREAMS = 4
    }
}
