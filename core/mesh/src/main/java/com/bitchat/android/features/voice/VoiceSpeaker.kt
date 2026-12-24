package com.bitchat.android.features.voice

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager

/**
 * The speaker while a voice note plays on it, on the phone and the watch alike.
 *
 * Whoever plays a recording takes it first and lets go afterwards. Losing it means the recording
 * has to pause: another sound took over, ours or another app's, or the headphones are gone and
 * everyone around would hear the rest.
 */
object VoiceSpeaker {
    val Attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Runs [onLost] on the main thread, at most until the returned function is called. */
    fun take(context: Context, onLost: () -> Unit): () -> Unit {
        val audio = context.getSystemService(AudioManager::class.java)
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(Attributes)
            .setOnAudioFocusChangeListener { change -> if (change < 0) onLost() }
            .build()
        val stopWatching = onHeadphonesRemoved(context, onLost)
        audio?.requestAudioFocus(request)
        return {
            stopWatching()
            audio?.abandonAudioFocusRequest(request)
        }
    }
}

/**
 * Runs [action] on the main thread whenever wired, USB or Bluetooth headphones go away and sound is
 * about to move to the loudspeaker, until the returned function is called.
 */
internal fun onHeadphonesRemoved(context: Context, action: () -> Unit): () -> Unit {
    val app = context.applicationContext
    val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) action()
        }
    }
    // Only the system can send this one, so it needs no export flag.
    app.registerReceiver(receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY))
    return { app.unregisterReceiver(receiver) }
}
