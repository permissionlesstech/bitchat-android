package com.bitchat.android.language

import android.app.Service
import android.content.res.Resources
import android.os.Build

/** A service whose texts are in the language chosen in the app; see [LocalizedApplication]. */
abstract class LocalizedService : Service() {
    override fun getResources(): Resources =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            super.getResources()
        } else {
            applicationContext.resources
        }
}
