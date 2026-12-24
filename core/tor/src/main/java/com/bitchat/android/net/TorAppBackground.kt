package com.bitchat.android.net

import android.app.Application
import kotlinx.coroutines.flow.Flow

/**
 * Supplies whether the app is currently in the background so :core:tor stays a leaf module
 * without depending on :core:mesh's PowerManager.
 */
fun interface TorAppBackground {
    fun isBackground(application: Application): Flow<Boolean>
}
