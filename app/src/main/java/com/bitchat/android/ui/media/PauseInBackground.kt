package com.bitchat.android.ui.media

import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner

/** Silences a voice note once no screen of the app is showing. */
internal class PauseInBackground(private val pause: () -> Unit) : DefaultLifecycleObserver {
    override fun onStop(owner: LifecycleOwner) = pause()
}
