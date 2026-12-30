package com.bitchat.android.features.walkie

import com.bitchat.android.features.voice.LiveTalker
import com.bitchat.android.features.voice.LiveVoiceScope
import kotlin.math.log10
import kotlin.math.roundToInt

/** The conversation a walkie-talkie session talks into. It never changes while the screen is open. */
sealed interface WalkieTarget {
    /** Conversation ID of a direct message or private group, or null for the public `#mesh` channel. */
    val peerIDOrNull: String?

    data object PublicMesh : WalkieTarget {
        override val peerIDOrNull: String? = null
    }

    data class Direct(
        /** The conversation ID the voice note is sent to. */
        val peerID: String,
        /** The mesh peer ID live bursts from this person arrive under. */
        val meshPeerID: String,
        val displayName: String
    ) : WalkieTarget {
        override val peerIDOrNull: String = peerID
    }

    /** A private group: live to the members in range, and a voice note for all of them. */
    data class Group(val conversationID: String, val name: String) : WalkieTarget {
        override val peerIDOrNull: String = conversationID
    }
}

/**
 * A stable identity for a channel, so the phone's tuner can stay on it while the list around it
 * changes (people arrive and leave, nicknames change).
 */
val WalkieTarget.channelKey: String
    get() = when (this) {
        WalkieTarget.PublicMesh -> "#mesh"
        is WalkieTarget.Direct -> "dm:" + meshPeerID.lowercase()
        is WalkieTarget.Group -> "group:" + conversationID.lowercase()
    }

/** What a hold on the pad will do right now, before anyone presses it. */
enum class WalkieReadiness {
    /** Audio streams to listeners as it is spoken; a voice note follows on release. */
    LIVE,

    /** No BLE peers are in range, so the hold streams as an internet walkie clip on release. */
    INTERNET,

    /** Live voice is unavailable on this route, so a hold records a voice note. */
    VOICE_NOTE,

    /** The user switched live push-to-talk off in settings; a hold records a voice note. */
    LIVE_OFF
}

/** Pure rules behind the walkie-talkie screen, kept apart from Compose so they can be tested. */
object WalkieTalkieRules {
    /** Longest single transmission. Matches a radio's "keep it short" etiquette, well under iOS's cap. */
    const val MAX_TRANSMISSION_MS = 60_000L

    /** Shorter holds are discarded rather than sent; the live capture applies the same floor. */
    const val MIN_TRANSMISSION_MS = 600L

    /** Audio kept after release so the last syllable is not clipped. */
    const val RELEASE_TAIL_MS = 300L

    /** The final stretch in which the progress ring warns that the cap is near. */
    const val WARNING_WINDOW_MS = 10_000L

    /** How long an outcome ("sent", "canceled") stays on screen before the status returns. */
    const val OUTCOME_VISIBLE_MS = 1_400L

    @JvmOverloads
    fun readiness(
        liveVoiceEnabled: Boolean,
        canStreamLive: Boolean,
        canReachInternet: Boolean = false
    ): WalkieReadiness = when {
        !liveVoiceEnabled -> WalkieReadiness.LIVE_OFF
        canStreamLive -> WalkieReadiness.LIVE
        canReachInternet -> WalkieReadiness.INTERNET
        else -> WalkieReadiness.VOICE_NOTE
    }

    /** True while a hold streams to listeners as it is spoken, its release tail included. */
    fun isStreamingLive(state: WalkieTransmitState): Boolean = when (state) {
        is WalkieTransmitState.OnAir -> state.isLive
        is WalkieTransmitState.Sending -> state.isLive
        else -> false
    }

    /** The person currently talking into [target], if any. The newest talker wins. */
    fun talkerFor(target: WalkieTarget, talkers: List<LiveTalker>): LiveTalker? = when (target) {
        WalkieTarget.PublicMesh -> talkers.lastOrNull { it.scope == LiveVoiceScope.PUBLIC_MESH }
        is WalkieTarget.Direct -> talkers.lastOrNull {
            it.scope == LiveVoiceScope.DIRECT_MESSAGE &&
                (it.peerID.equals(target.meshPeerID, ignoreCase = true) ||
                    it.peerID.equals(target.peerID, ignoreCase = true))
        }
        is WalkieTarget.Group -> talkers.lastOrNull {
            it.scope == LiveVoiceScope.GROUP &&
                it.groupConversationID.equals(target.conversationID, ignoreCase = true)
        }
    }

    /**
     * Maps a raw 16-bit peak amplitude to 0..1 on a log scale, so quiet speech still moves the
     * meter while shouting does not pin it.
     */
    fun micLevel(peakAmplitude: Int): Float {
        if (peakAmplitude <= 0) return 0f
        val db = log10(peakAmplitude.toDouble())
        // ~200 (room noise) reads as silence, ~20 000 (loud speech) as full scale.
        return ((db - 2.3) / 2.0).coerceIn(0.0, 1.0).toFloat()
    }

    /** True once the finger has travelled far enough from the pad's centre to mean "cancel". */
    fun isCancelGesture(distanceFromCenterPx: Float, padRadiusPx: Float): Boolean =
        distanceFromCenterPx > padRadiusPx * CANCEL_DISTANCE_FACTOR

    /** Fraction of the transmission budget used, for the progress ring. */
    fun progress(elapsedMs: Long): Float =
        (elapsedMs.toFloat() / MAX_TRANSMISSION_MS).coerceIn(0f, 1f)

    fun isNearLimit(elapsedMs: Long): Boolean =
        elapsedMs >= MAX_TRANSMISSION_MS - WARNING_WINDOW_MS

    /** `m:ss`, the way a radio's display would show it. */
    fun clockLabel(elapsedMs: Long): String {
        val totalSeconds = (elapsedMs.coerceAtLeast(0L) / 1_000L)
        return String.format(java.util.Locale.ROOT, "%d:%02d", totalSeconds / 60, totalSeconds % 60)
    }

    /**
     * True once the finger has left a rectangular talk key by more than [slopPx] on any side.
     * The phone's key spans the bottom of the screen, so in practice this means sliding up off
     * it, into the tape above.
     */
    fun isCancelGestureOffKey(x: Float, y: Float, width: Float, height: Float, slopPx: Float): Boolean =
        x < -slopPx || y < -slopPx || x > width + slopPx || y > height + slopPx

    /**
     * Every channel the tuner offers, in a fixed order so stations never jump under the needle:
     * `#mesh` first, then the private [groups], then one DM per connected mesh peer, each
     * alphabetically. The [selected] channel is always kept, even after its peer drops off or we
     * leave the group, so the target never silently becomes another one mid-conversation.
     */
    fun channels(
        selected: WalkieTarget,
        connectedPeerIDs: List<String>,
        myPeerID: String,
        nicknames: Map<String, String>,
        groups: List<WalkieTarget.Group> = emptyList()
    ): List<WalkieTarget> {
        val direct = linkedMapOf<String, WalkieTarget.Direct>()
        connectedPeerIDs
            .filter { it.isNotBlank() && !it.equals(myPeerID, ignoreCase = true) }
            .forEach { peerID ->
                val name = nicknames[peerID]?.takeIf { it.isNotBlank() } ?: peerID.take(8)
                val channel = WalkieTarget.Direct(peerID = peerID, meshPeerID = peerID, displayName = name)
                direct[channel.channelKey] = channel
            }
        // The opened DM keeps its own conversation ID, which may differ from the mesh peer ID.
        if (selected is WalkieTarget.Direct) {
            direct[selected.channelKey] = direct[selected.channelKey]
                ?.let { selected.copy(displayName = it.displayName) }
                ?: selected
        }
        val sorted = direct.values.sortedWith(
            compareBy<WalkieTarget.Direct, String>(String.CASE_INSENSITIVE_ORDER) { it.displayName }
                .thenBy { it.meshPeerID.lowercase() }
        )
        val joined = if (
            selected is WalkieTarget.Group && groups.none { it.channelKey == selected.channelKey }
        ) groups + selected else groups
        val sortedGroups = joined.sortedWith(
            compareBy<WalkieTarget.Group, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
                .thenBy { it.conversationID }
        )
        return listOf(WalkieTarget.PublicMesh) + sortedGroups + sorted
    }

    /** The station nearest a tuner scroll offset, where station `i` sits at `i * spacingPx`. */
    fun nearestStation(offsetPx: Float, spacingPx: Float, count: Int): Int {
        if (count <= 0 || spacingPx <= 0f) return 0
        return (offsetPx / spacingPx).roundToInt().coerceIn(0, count - 1)
    }

    /** Slide this many pad radii from the centre to arm cancel. */
    private const val CANCEL_DISTANCE_FACTOR = 1.6f
}
