package com.bitchat.android.mesh

import android.content.Context
import android.content.pm.ApplicationInfo
import android.util.Log
import com.bitchat.android.model.RotatingPresence

/** Trial diagnostics never include packet data, peer keys or link identifiers. */
internal object PresenceTrial {
    @Volatile private var debug = false

    fun configure(context: Context) {
        debug = RotatingPresence.enabled && (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
    }

    fun log(epoch: UInt?, outcome: String) {
        if (debug && RotatingPresence.enabled) {
            Log.d("PresenceTrial", "epoch=${epoch ?: "-"} outcome=$outcome")
        }
    }
}
