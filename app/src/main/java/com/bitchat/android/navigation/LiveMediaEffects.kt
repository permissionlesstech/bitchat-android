package com.bitchat.android.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager

/** Tells live voice and video whether the app is in front. */
@Composable
internal fun AppForegroundEffect(
    liveVoiceManager: LiveVoiceManager,
    liveVideoManager: LiveVideoManager
) {
    val processLifecycleOwner = remember { ProcessLifecycleOwner.get() }
    DisposableEffect(processLifecycleOwner, liveVoiceManager, liveVideoManager) {
        val lifecycle = processLifecycleOwner.lifecycle
        val observer = object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) {
                liveVoiceManager.setAppForeground(true)
                liveVideoManager.setAppForeground(true)
            }

            override fun onStop(owner: LifecycleOwner) {
                liveVoiceManager.setAppForeground(false)
                liveVideoManager.setAppForeground(false)
            }
        }
        lifecycle.addObserver(observer)
        val started = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        liveVoiceManager.setAppForeground(started)
        liveVideoManager.setAppForeground(started)
        onDispose {
            lifecycle.removeObserver(observer)
        }
    }
}
