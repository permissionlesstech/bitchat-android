package com.bitchat.watch.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

/** A take does not outlive the screen it was recorded on. */
@Composable
internal fun DiscardVoiceNoteOnLeave(discard: () -> Unit) {
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, discard) {
        // The watch going to sleep stops the activity and leaves the composition in place.
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) discard()
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            discard()
        }
    }
}
