package com.bitchat.watch.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect

/** A take does not outlive the screen it was recorded on. */
@Composable
internal fun DiscardVoiceNoteOnLeave(discard: () -> Unit) {
    DisposableEffect(discard) { onDispose { discard() } }
}
