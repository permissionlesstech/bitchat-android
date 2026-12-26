package com.bitchat.android.ui.walkie

/**
 * The recent past of one channel as a strip of fixed-width time columns, for the walkie-talkie's
 * shared waveform. Every voice draws into the same strip, so who spoke when reads left to right.
 *
 * Each column spans [columnMs] and holds at most two voices at once: you, and whoever is playing
 * (live playback only ever has one voice aloud). Each keeps its loudest level in that span.
 * Columns the clock skips over are silent. Voices are small ints from [voiceId].
 *
 * Not thread-safe: the screen records and draws from the main thread.
 */
class WalkieRiverBuffer(
    val capacity: Int = DEFAULT_CAPACITY,
    val columnMs: Long = DEFAULT_COLUMN_MS
) {
    /** A stretch of one voice, oldest to newest column inclusive. */
    data class Run(val voice: Int, val oldestColumn: Long, val newestColumn: Long)

    private val stamp = LongArray(capacity) { -1L }
    private val voiceA = IntArray(capacity) { NONE }
    private val levelA = FloatArray(capacity)
    private val voiceB = IntArray(capacity) { NONE }
    private val levelB = FloatArray(capacity)

    /** When each column was last audible, so that [lastSoundMs] can be worked out again. */
    private val heardAt = LongArray(capacity) { Long.MIN_VALUE }
    private val keys = ArrayList<String>()

    /** The newest column recorded, or -1 before the first sample. */
    var newestColumn: Long = -1L
        private set

    /** When anything was last audible, in the clock [record] is given. */
    var lastSoundMs: Long = Long.MIN_VALUE
        private set

    fun voiceId(key: String): Int {
        val existing = keys.indexOf(key)
        if (existing >= 0) return existing
        keys += key
        return keys.lastIndex
    }

    fun voiceKey(id: Int): String? = keys.getOrNull(id)

    fun columnAt(timeMs: Long): Long = Math.floorDiv(timeMs, columnMs)

    /** Moves the strip up to [nowMs], leaving every newly reached column silent. */
    fun advance(nowMs: Long) {
        val column = columnAt(nowMs)
        if (column <= newestColumn) return
        val first = maxOf(newestColumn + 1, column - capacity + 1)
        for (c in first..column) {
            val slot = slotOf(c)
            stamp[slot] = c
            voiceA[slot] = NONE
            levelA[slot] = 0f
            voiceB[slot] = NONE
            levelB[slot] = 0f
            heardAt[slot] = Long.MIN_VALUE
        }
        newestColumn = column
    }

    /**
     * Records [voice] at [level] (0..1) at [timeMs], keeping the loudest level per column. A
     * time older than the whole strip is dropped; anything newer moves the strip forward.
     */
    fun record(timeMs: Long, voice: Int, level: Float) {
        if (voice == NONE) return
        advance(timeMs)
        val slot = liveSlot(columnAt(timeMs)) ?: return
        val clamped = level.coerceIn(0f, 1f)
        when {
            voiceA[slot] == voice -> levelA[slot] = maxOf(levelA[slot], clamped)
            voiceB[slot] == voice -> levelB[slot] = maxOf(levelB[slot], clamped)
            voiceA[slot] == NONE -> { voiceA[slot] = voice; levelA[slot] = clamped }
            voiceB[slot] == NONE -> { voiceB[slot] = voice; levelB[slot] = clamped }
            // A third voice in one column: keep the two loudest.
            levelA[slot] < levelB[slot] && clamped > levelA[slot] -> { voiceA[slot] = voice; levelA[slot] = clamped }
            clamped > levelB[slot] -> { voiceB[slot] = voice; levelB[slot] = clamped }
        }
        if (clamped > 0f) {
            heardAt[slot] = maxOf(heardAt[slot], timeMs)
            lastSoundMs = maxOf(lastSoundMs, timeMs)
        }
    }

    /**
     * Records a voice that was audible all the way from [fromMs] to [toMs], filling every column in
     * between (at most [MAX_FILL_COLUMNS]), so a slow frame never leaves holes in a continuous voice.
     */
    fun recordSpan(fromMs: Long, toMs: Long, voice: Int, level: Float) {
        val last = columnAt(toMs)
        val first = maxOf(columnAt(fromMs) + 1, last - MAX_FILL_COLUMNS + 1)
        for (column in first until last) record(column * columnMs, voice, level)
        record(toMs, voice, level)
    }

    /** The voice in [column]'s first (0) or second (1) place, or [NONE]. */
    fun voiceAt(column: Long, place: Int): Int {
        val slot = liveSlot(column) ?: return NONE
        return if (place == 0) voiceA[slot] else voiceB[slot]
    }

    fun levelAt(column: Long, place: Int): Float {
        val slot = liveSlot(column) ?: return 0f
        return if (place == 0) levelA[slot] else levelB[slot]
    }

    /**
     * Wipes [voice] from every column, as if it had never spoken: a take that was too short to
     * send leaves no trace. Whoever shared a column with it keeps their place.
     */
    fun erase(voice: Int) {
        if (voice == NONE) return
        for (slot in 0 until capacity) {
            if (voiceA[slot] == voice) {
                voiceA[slot] = voiceB[slot]
                levelA[slot] = levelB[slot]
                voiceB[slot] = NONE
                levelB[slot] = 0f
            } else if (voiceB[slot] == voice) {
                voiceB[slot] = NONE
                levelB[slot] = 0f
            }
            if (levelA[slot] <= 0f && levelB[slot] <= 0f) heardAt[slot] = Long.MIN_VALUE
        }
        lastSoundMs = heardAt.maxOrNull() ?: Long.MIN_VALUE
    }

    /** True when nothing has been audible for [windowMs] before [nowMs]. */
    fun isQuiet(nowMs: Long, windowMs: Long): Boolean =
        lastSoundMs == Long.MIN_VALUE || nowMs - lastSoundMs > windowMs

    /**
     * Each voice's stretches from the newest column back to [oldestColumn], newest first. Pauses
     * of up to [mergeGap] columns stay inside one stretch, so a sentence keeps one label.
     */
    fun runs(oldestColumn: Long, mergeGap: Int): List<Run> {
        if (newestColumn < 0) return emptyList()
        val floor = maxOf(oldestColumn, newestColumn - capacity + 1)
        val openNewest = HashMap<Int, Long>()
        val openOldest = HashMap<Int, Long>()
        val result = ArrayList<Run>()
        var column = newestColumn
        while (column >= floor) {
            for (place in 0..1) {
                val voice = voiceAt(column, place)
                if (voice == NONE) continue
                val oldest = openOldest[voice]
                if (oldest != null && oldest - column - 1 > mergeGap) {
                    result += Run(voice, oldest, openNewest.getValue(voice))
                    openNewest[voice] = column
                } else if (oldest == null) {
                    openNewest[voice] = column
                }
                openOldest[voice] = column
            }
            column--
        }
        openOldest.forEach { (voice, oldest) -> result += Run(voice, oldest, openNewest.getValue(voice)) }
        return result.sortedByDescending { it.newestColumn }
    }

    private fun slotOf(column: Long): Int = Math.floorMod(column, capacity.toLong()).toInt()

    private fun liveSlot(column: Long): Int? {
        if (column < 0 || column > newestColumn || column <= newestColumn - capacity) return null
        val slot = slotOf(column)
        return slot.takeIf { stamp[it] == column }
    }

    companion object {
        const val NONE = -1
        const val DEFAULT_CAPACITY = 512
        const val DEFAULT_COLUMN_MS = 110L
        const val MAX_FILL_COLUMNS = 12
    }
}
