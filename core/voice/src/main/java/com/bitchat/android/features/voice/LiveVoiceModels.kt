package com.bitchat.android.features.voice

enum class LiveVoiceScope { DIRECT_MESSAGE, PUBLIC_MESH, GROUP }

enum class LiveVoiceTransport { MESH, INTERNET }

/** Someone whose live burst is arriving right now. */
data class LiveTalker(
    val peerID: String,
    val nickname: String,
    val scope: LiveVoiceScope,
    /** The group's conversation ID in [LiveVoiceScope.GROUP]. */
    val groupConversationID: String? = null,
    val transport: LiveVoiceTransport = LiveVoiceTransport.MESH
)

sealed interface LiveVoiceEvent {
    val peerID: String
    val burstID: String
    val scope: LiveVoiceScope

    data class Started(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope
    ) : LiveVoiceEvent

    data class Finished(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope,
        val dataPackets: Int,
        val frames: Int,
        val bytes: Int,
        val expectedPackets: Int?,
        val missingPackets: Int,
        val path: String
    ) : LiveVoiceEvent

    data class Canceled(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope
    ) : LiveVoiceEvent

    data class Absorbed(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope,
        val finalizedPath: String
    ) : LiveVoiceEvent

    data class InternetPlayed(
        override val peerID: String,
        override val burstID: String,
        override val scope: LiveVoiceScope,
        val conversationID: String,
        val path: String,
        val durationMs: Long
    ) : LiveVoiceEvent
}
