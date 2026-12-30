package com.bitchat.android.nostr.relay

import android.content.Context
import com.bitchat.android.mesh.bluetooth.PowerManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What the relay layer knows of the app around it. Without a context the app counts as foreground. */
internal class RelayAppEnvironment(private val backgroundStateFlow: StateFlow<Boolean>?) {
    @Volatile var appContext: Context? = null

    val powerManager: PowerManager?
        get() = appContext?.let { PowerManager.getInstance(it) }

    val backgroundChanges: Flow<Boolean>?
        get() = backgroundStateFlow
            ?: powerManager?.profile?.map { it.isBackground }?.distinctUntilChanged()

    fun isAppBackgrounded(): Boolean =
        backgroundStateFlow?.value ?: (powerManager?.profile?.value?.isBackground == true)
}
