package com.bitchat.android.ui.chat

import android.app.Application
import com.bitchat.android.chat.media.MediaSendingManager
import com.bitchat.android.features.media.remote.WalkieMediaSendOptions
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.features.voice.LiveVoicePreferences
import com.bitchat.android.features.voice.VoiceBurstPacket
import com.bitchat.android.features.voice.VoiceRecorder
import com.bitchat.android.features.walkie.WalkieRecordedClip
import com.bitchat.android.groups.GroupIds
import com.bitchat.android.groups.WalkiePttPayload
import dagger.hilt.android.scopes.ActivityRetainedScoped
import java.io.File
import javax.inject.Inject

/**
 * Records and sends voice notes. In a private group a recording is also a walkie-talkie burst, so
 * the note says which burst it repeats and whether members already heard it live.
 */
@ActivityRetainedScoped
class VoiceNoteSender @Inject constructor(
    private val application: Application,
    private val liveMediaRoutes: LiveMediaRoutes,
    private val mediaSendingManager: MediaSendingManager
) {
    // Tracks recent group voice recorders by burst ID so composer inline mic holds preserve exact
    // duration and whether BLE live frames were actually emitted during the hold. Bounded to 8
    // entries; each recorder holds only applicationContext once stopped.
    private val groupRecordersByBurstID = object : LinkedHashMap<String, VoiceRecorder>() {
        override fun removeEldestEntry(
            eldest: MutableMap.MutableEntry<String, VoiceRecorder>?
        ): Boolean = size > 8
    }

    fun createVoiceRecorder(toPeerIDOrNull: String?, channelOrNull: String?): VoiceRecorder {
        val context = application.applicationContext
        val liveTarget = liveMediaRoutes.liveVoiceTarget(toPeerIDOrNull, channelOrNull)
        val burstID = if (GroupIds.isGroup(toPeerIDOrNull) && LiveVoicePreferences.isEnabled(context)) {
            VoiceBurstPacket.makeBurstID()
        } else {
            null
        }
        return VoiceRecorder(context, liveTarget, burstID = burstID).also { recorder ->
            if (burstID != null) {
                val hex = VoiceBurstPacket.burstIDHex(burstID)
                synchronized(groupRecordersByBurstID) {
                    groupRecordersByBurstID[hex] = recorder
                }
            }
        }
    }

    /** [onDone] runs once the voice note is on screen, or cannot be sent. */
    fun sendVoiceNote(
        toPeerIDOrNull: String?, channelOrNull: String?, filePath: String, onDone: () -> Unit = {}
    ) {
        val context = application.applicationContext
        val walkieOptions = if (
            GroupIds.isGroup(toPeerIDOrNull) &&
            LiveVoicePreferences.isEnabled(context)
        ) {
            LiveVoiceManager.burstIDFromVoiceFileName(File(filePath).name)?.let { burstIDHex ->
                val recorder = synchronized(groupRecordersByBurstID) {
                    groupRecordersByBurstID.remove(burstIDHex)
                }
                WalkieMediaSendOptions(
                    walkiePtt = WalkiePttPayload.fromBurstIdHex(
                        burstIDHex,
                        durationMs = recorder?.lastDurationMs ?: 0L
                    ),
                    streamedLiveOverMesh = recorder?.streamedLiveOverMesh ?: false
                )
            }
        } else {
            null
        }
        mediaSendingManager.sendVoiceNote(toPeerIDOrNull, channelOrNull, filePath, walkieOptions, onDone)
    }

    fun sendWalkieVoiceClip(
        toPeerIDOrNull: String?,
        channelOrNull: String?,
        clip: WalkieRecordedClip
    ) {
        val context = application.applicationContext
        val burstIDHex = clip.burstIDHex
        if (burstIDHex != null) {
            synchronized(groupRecordersByBurstID) { groupRecordersByBurstID.remove(burstIDHex) }
        }
        val walkieOptions = if (
            GroupIds.isGroup(toPeerIDOrNull) &&
            LiveVoicePreferences.isEnabled(context) &&
            burstIDHex != null
        ) {
            val ptt = WalkiePttPayload.fromBurstIdHex(burstIDHex, clip.durationMs)
            WalkieMediaSendOptions(
                walkiePtt = ptt,
                streamedLiveOverMesh = clip.streamedLiveOverMesh
            )
        } else {
            null
        }
        mediaSendingManager.sendVoiceNote(toPeerIDOrNull, channelOrNull, clip.filePath, walkieOptions)
    }
}
