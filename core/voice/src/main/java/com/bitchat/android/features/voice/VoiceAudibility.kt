package com.bitchat.android.features.voice

import android.content.Context
import com.bitchat.android.conversations.AppStateStore

/**
 * Which voices may play aloud by themselves: those of the channel the walkie-talkie is tuned to, or
 * else of the conversation on screen. Guarded by the lock of [LiveVoiceManager], except where
 * volatile.
 */
internal class VoiceAudibility(private val context: Context) {
    @Volatile var appForeground = false
    @Volatile private var visibleScope: LiveVoiceScope? = null
    @Volatile private var visiblePeerID: String? = null
    @Volatile private var tunedScope: LiveVoiceScope? = null
    @Volatile private var tunedPeerID: String? = null
    /** Bursts that were cut off when the headphones went. They only play again if asked to. */
    private val silencedBursts = linkedSetOf<VoiceBurstKey>()

    /** Live voice is on and the app is in front. */
    val isListening: Boolean get() = LiveVoicePreferences.isEnabled(context) && appForeground

    fun show(scope: LiveVoiceScope?, conversationID: String?) {
        visibleScope = scope
        visiblePeerID = conversationID
    }

    fun tune(scope: LiveVoiceScope, conversationID: String?) {
        tunedPeerID = conversationID
        tunedScope = scope
    }

    fun clearTuning() {
        tunedScope = null
        tunedPeerID = null
    }

    fun isTunedToGroup(conversationID: String): Boolean =
        isListening &&
            tunedScope == LiveVoiceScope.GROUP &&
            tunedPeerID.equals(conversationID, ignoreCase = true)

    fun canAutoplay(key: VoiceBurstKey): Boolean = isListening && !isSilenced(key) && isAudible(key)

    fun isAudible(key: VoiceBurstKey): Boolean = isAudible(key.scope, key.privateConversationID)

    fun isAudible(scope: LiveVoiceScope, conversationID: String?): Boolean {
        val tuned = tunedScope ?: return isVisible(scope, conversationID)
        return tuned == scope && (scope == LiveVoiceScope.PUBLIC_MESH ||
            tunedPeerID.equals(conversationID, ignoreCase = true))
    }

    fun isVisible(scope: LiveVoiceScope, conversationID: String?): Boolean =
        appForeground &&
            visibleScope == scope &&
            (scope == LiveVoiceScope.PUBLIC_MESH || visiblePeerID == conversationID)

    /**
     * Separate from [isVisible]/[isAudible]: audio may keep playing on Info/Shared Media pages,
     * while private messages are only marked read when the thread or tuned walkie is active.
     */
    fun shouldMarkPrivateRead(scope: LiveVoiceScope, conversationID: String): Boolean =
        AppStateStore.isViewingPrivateConversation(conversationID) ||
            (appForeground && tunedScope == scope && tunedPeerID.equals(conversationID, ignoreCase = true))

    fun isSilenced(key: VoiceBurstKey): Boolean = key in silencedBursts

    fun silence(keys: Set<VoiceBurstKey>) {
        silencedBursts += keys
        while (silencedBursts.size > SILENCED_CAP) silencedBursts.remove(silencedBursts.first())
    }

    fun forgetSilencedInGroup(conversationID: String) {
        silencedBursts.removeAll { it.isInGroup(conversationID) }
    }

    fun forgetSilenced() = silencedBursts.clear()

    private companion object {
        const val SILENCED_CAP = 64
    }
}
