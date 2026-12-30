package com.bitchat.android.features.voice

import com.bitchat.android.model.OutgoingMediaFileName

/** How the recordings of a burst are named, which is how a finished note finds its live row. */
internal object VoiceBurstFileName {
    private const val PREFIX = "voice_"
    private const val PARTIAL_PREFIX = "voice_live_"

    fun burstID(fileName: String): String? {
        if (!fileName.startsWith(PREFIX)) return null
        val id = fileName.removePrefix(PREFIX).take(16)
        return id.takeIf { value ->
            value.length == 16 && value.all { it.digitToIntOrNull(16) != null }
        }?.lowercase()
    }

    fun outgoingNote(localFileName: String): String =
        localFileName.takeIf { burstID(it) != null } ?: OutgoingMediaFileName.voiceNote()

    /** The recording that grows while the burst comes in. */
    fun partial(key: VoiceBurstKey): String =
        "$PARTIAL_PREFIX${key.burstID}_${key.peerID}_${key.fileSuffix}.aac"

    fun isPartial(fileName: String): Boolean = fileName.startsWith(PARTIAL_PREFIX)

    fun finished(key: VoiceBurstKey): String =
        "$PREFIX${key.burstID}_${key.peerID}_${key.fileSuffix}.aac"
}
