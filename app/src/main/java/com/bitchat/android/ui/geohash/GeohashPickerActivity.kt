package com.bitchat.android.ui.geohash

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.bitchat.android.core.ui.OrientationAwareActivity
import com.bitchat.android.geohash.Geohash
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.nostr.geohash.GeohashActivityMonitor
import com.bitchat.android.ui.theme.BitchatTheme

class GeohashPickerActivity : OrientationAwareActivity() {

    companion object {
        const val EXTRA_INITIAL_GEOHASH = "initial_geohash"
        const val EXTRA_RESULT_GEOHASH = "result_geohash"
    }

    private val activityMonitor by lazy { GeohashActivityMonitor(applicationContext) }

    override fun onStart() {
        super.onStart()
        if (com.bitchat.android.panic.StartupWipe.isIncompleteOnLaunch) {
            finish()
            return
        }
        activityMonitor.start()
    }

    override fun onStop() {
        if (!com.bitchat.android.panic.StartupWipe.isIncompleteOnLaunch) {
            activityMonitor.stop()
        }
        super.onStop()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        if (com.bitchat.android.panic.StartupWipe.isIncompleteOnLaunch) {
            finish()
            return
        }

        val (targetLat, targetLon) = openingCenter(intent.getStringExtra(EXTRA_INITIAL_GEOHASH)?.trim()?.lowercase())

        setContent {
            BitchatTheme {
                GeohashPickerScreen(
                    targetLat = targetLat,
                    targetLon = targetLon,
                    activityMonitor = activityMonitor,
                    onClose = { finish() },
                    onTeleport = ::join
                )
            }
        }
    }

    /** Where the globe turns to first: the selected place, else the coarsest channel around us. */
    private fun openingCenter(initialGeohash: String?): Pair<Double, Double> {
        var initLat = 20.0
        var initLon = 10.0

        if (!initialGeohash.isNullOrEmpty()) {
            try {
                val (lat, lon) = Geohash.decodeToCenter(initialGeohash)
                initLat = lat
                initLon = lon
            } catch (_: Throwable) {}
        } else {
            // If no initial geohash, try to use the user's coarsest location
            val locationManager = LocationChannelManager.getInstance(applicationContext)
            val channels = locationManager.availableChannels.value
            if (!channels.isNullOrEmpty()) {
                val coarsestChannel = channels.minByOrNull { it.geohash.length }
                if (coarsestChannel != null) {
                    try {
                        val (lat, lon) = Geohash.decodeToCenter(coarsestChannel.geohash)
                        initLat = lat
                        initLon = lon
                    } catch (_: Throwable) {}
                }
            }
        }
        return initLat to initLon
    }

    private fun join(geohash: String) {
        if (geohash.isEmpty()) return
        setResult(Activity.RESULT_OK, Intent().apply { putExtra(EXTRA_RESULT_GEOHASH, geohash) })
        finish()
    }
}
