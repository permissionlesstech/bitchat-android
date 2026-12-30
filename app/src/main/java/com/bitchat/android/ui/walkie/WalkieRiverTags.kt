package com.bitchat.android.ui.walkie

import androidx.compose.animation.core.FastOutSlowInEasing
import com.bitchat.android.ui.theme.BitchatMotion

/**
 * Lets the name tags glide: they fade in and out, and move aside for a newer one instead of jumping
 * there. Kept by stretch of a voice, whose ends move as it is spoken and scrolls away.
 */
internal class RiverTags {
    /** A tag as last drawn. */
    class Tag(val voice: Int, var oldestColumn: Long, var newestColumn: Long) {
        var x = 0f
            internal set
        var alpha = 0f
            internal set
        internal var hasPlace = false
        internal var isAside = false
        internal var detour = 0f
        internal var movedAtMs = 0L
        internal var isSeen = true
    }

    private val tags = ArrayList<Tag>()
    private var lastMs = 0L
    private var isFirst = true

    /** The system's animation speed; with 0 everything is at its place at once. */
    var durationScale = 1f

    /** Since the last frame. */
    private var stepMs = 0L

    /** To be called before the tags of a frame at [nowMs]. */
    fun begin(nowMs: Long) {
        stepMs = (nowMs - lastMs).coerceAtLeast(0L)
        lastMs = nowMs
        tags.forEach { it.isSeen = false }
    }

    /**
     * The tag of [run], which belongs at [place], or nowhere for want of room when that is null.
     * [isAside] says that it made way for a newer tag there.
     */
    fun tagOf(run: WalkieRiverBuffer.Run, place: Float?, isAside: Boolean): Tag {
        val known = tags.firstOrNull {
            !it.isSeen && it.voice == run.voice &&
                it.oldestColumn <= run.newestColumn && it.newestColumn >= run.oldestColumn
        }
        val tag = known ?: Tag(run.voice, run.oldestColumn, run.newestColumn).also { tags += it }
        tag.isSeen = true
        tag.oldestColumn = run.oldestColumn
        tag.newestColumn = run.newestColumn
        val isInstant = isFirst || durationScale <= 0f
        if (place != null) {
            if (tag.hasPlace && tag.alpha > 0f && tag.isAside != isAside) {
                tag.detour = tag.x - place
                tag.movedAtMs = lastMs
            } else if (!tag.hasPlace) {
                tag.detour = 0f
            }
            val passed = (lastMs - tag.movedAtMs) / (BitchatMotion.STANDARD_MS * durationScale)
            val left = if (isInstant || passed >= 1f) 0f else 1f - FastOutSlowInEasing.transform(passed)
            tag.x = place + tag.detour * left
            tag.isAside = isAside
        }
        tag.hasPlace = place != null
        tag.alpha = when {
            isInstant -> if (place != null) 1f else 0f
            // Not by the time since the last frame, which is long after a pause.
            known == null -> 0f
            place != null -> tag.alpha + stepMs / (BitchatMotion.STANDARD_MS * durationScale)
            else -> tag.alpha - stepMs / (BitchatMotion.QUICK_MS * durationScale)
        }.coerceIn(0f, 1f)
        return tag
    }

    /** To be called after the tags of a frame: forgets those that scrolled away. */
    fun end() {
        tags.removeAll { !it.isSeen }
        isFirst = false
    }
}
