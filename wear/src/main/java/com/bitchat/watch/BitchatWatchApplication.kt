package com.bitchat.watch

import android.app.Application
import com.bitchat.android.mesh.bluetooth.PowerManager
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.ui.people.WearPeerIdentityState
import dagger.hilt.android.HiltAndroidApp

@HiltAndroidApp
class BitchatWatchApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        PowerManager.getInstance(applicationContext).start()
        WearNotificationCoordinator.getInstance(applicationContext)
        WearPeerIdentityState.initialize(applicationContext)
    }
}
