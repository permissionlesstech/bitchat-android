package com.bitchat.android.hotspot

import android.annotation.SuppressLint
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pManager.ActionListener
import android.net.wifi.p2p.WifiP2pManager.Channel
import android.os.Build
import android.util.Log

/** Takes our group down when the hotspot stops, and tells those who wait when it is gone. */
internal class HotspotTeardown(
    private val wifiP2pManager: WifiP2pManager?,
    private val ownership: HotspotGroupOwnership
) {
    private companion object {
        const val TAG = "HotspotMgr"
    }

    // stopHotspot() can be reached again while its group query/removal is still in
    // flight. Later callers wait for that same teardown instead of releasing the
    // Wi-Fi Aware lease early.
    var isInProgress = false
        private set
    private val callbacks = mutableListOf<() -> Unit>()

    fun onComplete(callback: () -> Unit) {
        callbacks.add(callback)
    }

    fun begin() {
        isInProgress = true
    }

    /**
     * Re-check the device-scoped group immediately before removing it. The last poll
     * is only a snapshot: our group may have disappeared and another app may have
     * claimed Wi-Fi Direct before stop was requested.
     */
    @SuppressLint("MissingPermission")
    fun removeOwnGroupIfStillPresent(ch: Channel, expectedGroupName: String?) {
        val manager = wifiP2pManager ?: run {
            closeChannel(ch)
            finish()
            return
        }

        try {
            manager.requestGroupInfo(ch) { group ->
                val stillOurs = HotspotStartupPolicy.isExpectedHostedGroup(
                    existingGroupName = group?.networkName,
                    isGroupOwner = group?.isGroupOwner == true,
                    expectedGroupName = expectedGroupName
                )
                if (!stillOurs) {
                    Log.i(
                        TAG,
                        "Current group '${group?.networkName}' is not ours " +
                            "('$expectedGroupName'); leaving it alone"
                    )
                    closeChannel(ch)
                    finish()
                    return@requestGroupInfo
                }

                try {
                    manager.removeGroup(ch, object : ActionListener {
                        override fun onSuccess() {
                            Log.d(TAG, "Group removed successfully")
                            ownership.clearOwnedGroupNameIfMatches(expectedGroupName)
                            closeChannel(ch)
                            finish()
                        }

                        override fun onFailure(reason: Int) {
                            Log.w(TAG, "Failed to remove group: $reason")
                            closeChannel(ch)
                            finish()
                        }
                    })
                } catch (e: SecurityException) {
                    Log.e(TAG, "Wi-Fi permission was revoked while removing the group", e)
                    closeChannel(ch)
                    finish()
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Wi-Fi permission was revoked while confirming group ownership", e)
            closeChannel(ch)
            finish()
        }
    }

    fun finish() {
        isInProgress = false
        val completed = callbacks.toList()
        callbacks.clear()
        completed.forEach { it.invoke() }
    }

    /**
     * Release the channel's binder registration with WifiP2pService. Without this the
     * registration survives until the process dies, and every start/stop cycle adds
     * another stale client to the framework's list.
     */
    fun closeChannel(channelToClose: Channel) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O_MR1) return

        try {
            channelToClose.close()
            Log.d(TAG, "P2P channel closed")
        } catch (e: Exception) {
            Log.w(TAG, "Error closing P2P channel", e)
        }
    }
}
