package com.bitchat.android.hotspot

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pManager.Channel
import android.net.wifi.p2p.WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION
import android.net.wifi.p2p.WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION
import android.net.wifi.p2p.WifiP2pManager.WIFI_P2P_STATE_DISABLED
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.StringRes
import com.bitchat.android.R
import java.net.NetworkInterface

/**
 * Manages Wi-Fi P2P (Wi-Fi Direct) hotspot for offline APK sharing.
 * Based on Briar's implementation.
 */
class HotspotManager(private val context: Context) {

    companion object {
        private const val TAG = "HotspotMgr"

        // Group info polling interval
        private const val GROUP_INFO_POLL_INTERVAL_MILLIS = 1000L

        // Give up if the group never forms within this window after creation succeeded
        private const val GROUP_FORMATION_TIMEOUT_MILLIS = 15_000L
    }

    private val wifiP2pManager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager

    private var channel: Channel? = null

    private val handler = Handler(Looper.getMainLooper())

    private var currentGroup: WifiP2pGroup? = null
    private var callback: HotspotCallback? = null
    private var isStarting = false
    private var hasNotifiedStarted = false // Track if we've notified the callback
    private var isReceiverRegistered = false // Track receiver registration to prevent leaks

    private val credentials = HotspotCredentials()
    private val radioLocks = HotspotRadioLocks(context)
    private val ownership = HotspotGroupOwnership(context, credentials)
    private val teardown = HotspotTeardown(wifiP2pManager, ownership)
    private val groupCreator = HotspotGroupCreator(
        wifiP2pManager = wifiP2pManager,
        handler = handler,
        credentials = credentials,
        ownership = ownership,
        currentChannel = { channel },
        listener = object : HotspotGroupCreator.Listener {
            override fun onGroupCreated() {
                isStarting = false
                // Don't call onHotspotStarted() yet - wait for group info
                startGroupInfoPolling()
            }

            override fun onCreationFailed(@StringRes message: Int) = failStartup(message)

            override fun onExistingGroupConflict(groupName: String) = reportExistingGroupConflict(groupName)
        }
    )

    // Broadcast receiver for Wi-Fi P2P events
    private val broadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> {
                    val state = intent.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, -1)
                    groupCreator.lastP2pState = state
                    Log.d(TAG, "Wi-Fi P2P state changed: $state")

                    // Wi-Fi Direct going away is terminal for this session: without it
                    // the group cannot form, and any group already up is now dead.
                    if (state == WIFI_P2P_STATE_DISABLED && (isStarting || hasNotifiedStarted)) {
                        Log.w(TAG, "Wi-Fi P2P was disabled; aborting hotspot")
                        failStartup(R.string.hotspot_error_unavailable)
                    }
                }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    Log.d(TAG, "Wi-Fi P2P connection changed")
                    requestGroupInfo()
                }
            }
        }
    }

    /**
     * Start the Wi-Fi P2P hotspot.
     *
     * @param confirmedReplacementName name of the foreign Wi-Fi Direct group the
     *   user has confirmed may be disconnected, as previously reported through
     *   [HotspotCallback.onExistingGroupConflict]. When null (or when the group
     *   present no longer matches), a foreign group is reported instead of touched.
     */
    fun startHotspot(callback: HotspotCallback, confirmedReplacementName: String? = null) {
        if (isStarting) {
            Log.w(TAG, "Hotspot already starting")
            return
        }

        if (wifiP2pManager == null) {
            Log.e(TAG, "Wi-Fi P2P not available on this device")
            callback.onError(R.string.hotspot_error_unsupported)
            return
        }

        val missingPermissions = HotspotPermissions.missingFrom(context)
        if (missingPermissions.isNotEmpty()) {
            Log.w(TAG, "Cannot start hotspot; missing required permissions: $missingPermissions")
            callback.onError(R.string.hotspot_error_permission)
            return
        }

        this.callback = callback
        groupCreator.confirmedReplacementName = confirmedReplacementName
        isStarting = true

        Log.d(TAG, "Starting Wi-Fi P2P hotspot")

        // Register broadcast receiver (only if not already registered)
        if (!isReceiverRegistered) {
            val intentFilter = IntentFilter().apply {
                addAction(WIFI_P2P_STATE_CHANGED_ACTION)
                addAction(WIFI_P2P_CONNECTION_CHANGED_ACTION)
            }
            context.registerReceiver(broadcastReceiver, intentFilter)
            isReceiverRegistered = true
            Log.d(TAG, "Broadcast receiver registered")
        }

        // Acquire locks
        radioLocks.acquire()

        // Load or generate credentials
        credentials.generateIfMissing()

        // Start P2P framework (retries reuse this one channel)
        startWifiP2pFramework()
    }

    /**
     * Stop the hotspot.
     *
     * @param onTeardownComplete invoked once the framework has acknowledged the
     *   removal of our group (or immediately when this session created none). Lets
     *   the caller hold the Wi-Fi Aware radio back until the P2P group is gone.
     */
    fun stopHotspot(onTeardownComplete: (() -> Unit)? = null) {
        Log.d(TAG, "Stopping hotspot")

        onTeardownComplete?.let(teardown::onComplete)
        if (teardown.isInProgress) {
            Log.d(TAG, "Teardown already in progress; chaining completion")
            return
        }

        isStarting = false
        hasNotifiedStarted = false

        // Stop group info polling
        handler.removeCallbacksAndMessages(null)

        // Detach the channel first so any in-flight listener sees the hotspot as stopped,
        // then remove the group and close the channel once the framework has replied.
        val staleChannel = channel
        channel = null

        val hadOwnGroup = ownership.createdGroup
        val expectedGroupName = ownership.expectedGroupName
        ownership.createdGroup = false
        ownership.hostedGroupName = null

        var teardownAction: (() -> Unit)? = null
        if (staleChannel != null && hadOwnGroup) {
            teardown.begin()
            teardownAction = {
                teardown.removeOwnGroupIfStillPresent(staleChannel, expectedGroupName)
            }
        } else if (staleChannel != null) {
            // This session created nothing, so there is nothing of ours to remove.
            // removeGroup() here is exactly the bug this change fixes: device-scoped
            // removal would disconnect whatever group another app has running.
            teardown.closeChannel(staleChannel)
        }

        // Release locks
        radioLocks.release()

        // Unregister receiver (only if registered)
        if (isReceiverRegistered) {
            try {
                context.unregisterReceiver(broadcastReceiver)
                isReceiverRegistered = false
                Log.d(TAG, "Broadcast receiver unregistered")
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Receiver was not registered", e)
                isReceiverRegistered = false
            }
        }

        currentGroup = null
        callback = null

        if (teardownAction != null) {
            teardownAction.invoke()
        } else {
            teardown.finish()
        }
    }

    /**
     * Get current connection information.
     */
    fun getConnectionInfo(): ConnectionInfo? {
        val group = currentGroup ?: return null
        val ipAddress = getAccessPointAddress()

        return ConnectionInfo(
            ssid = group.networkName ?: credentials.ssid ?: "",
            password = group.passphrase ?: credentials.password ?: "",
            ipAddress = ipAddress ?: "192.168.49.1", // Fallback to standard P2P IP
            connectedPeers = group.clientList?.size ?: 0
        )
    }

    /**
     * Initialise the P2P framework once. Every retry reuses this channel — calling
     * initialize() per attempt registers a fresh binder with WifiP2pService that is
     * never reclaimed until the process dies.
     */
    private fun startWifiP2pFramework() {
        Log.d(TAG, "Initialising P2P channel")

        val newChannel = wifiP2pManager?.initialize(context, Looper.getMainLooper(), null)

        if (newChannel == null) {
            // The service is unobtainable; retrying will not change that.
            Log.e(TAG, "Failed to initialize P2P channel")
            failStartup(R.string.hotspot_error_unsupported)
            return
        }

        channel = newChannel
        groupCreator.createGroupWhenP2pAvailable()
    }

    /**
     * Terminal startup failure: release all resources (locks, receiver, handler
     * callbacks) before notifying the callback, so a failed attempt doesn't leak
     * and block subsequent attempts.
     */
    private fun failStartup(@StringRes message: Int) {
        val cb = callback
        stopHotspot()
        cb?.onError(message)
    }

    /**
     * A group belonging to another app is up. Stop cleanly — with [HotspotGroupOwnership.createdGroup]
     * false the stop path leaves that group untouched — and let the UI ask whether
     * starting the hotspot may disconnect it.
     */
    private fun reportExistingGroupConflict(groupName: String) {
        val cb = callback
        stopHotspot()
        cb?.onExistingGroupConflict(groupName)
    }

    /**
     * Start polling for group info to track connected clients.
     */
    private fun startGroupInfoPolling() {
        requestGroupInfo()

        // Keep polling even while the group info is still null — the first
        // requestGroupInfo() after createGroup() can legitimately return null
        // while the group is forming. Give up only after a timeout.
        var elapsedMillis = 0L
        handler.postDelayed(object : Runnable {
            override fun run() {
                if (channel == null) return

                elapsedMillis += GROUP_INFO_POLL_INTERVAL_MILLIS
                if (currentGroup == null && !hasNotifiedStarted &&
                    elapsedMillis >= GROUP_FORMATION_TIMEOUT_MILLIS
                ) {
                    Log.e(TAG, "Group never formed within ${GROUP_FORMATION_TIMEOUT_MILLIS}ms")
                    failStartup(R.string.hotspot_error_failed)
                    return
                }

                requestGroupInfo()
                handler.postDelayed(this, GROUP_INFO_POLL_INTERVAL_MILLIS)
            }
        }, GROUP_INFO_POLL_INTERVAL_MILLIS)
    }

    /**
     * Request current group information.
     */
    @SuppressLint("MissingPermission")
    private fun requestGroupInfo() {
        val ch = channel ?: return

        try {
            wifiP2pManager?.requestGroupInfo(ch) { group ->
                // A reply arriving after the hotspot stopped must not revive any
                // state the stop just cleared.
                if (channel !== ch) return@requestGroupInfo

                ownership.reconcile(group)

                if (group == null) {
                    Log.w(TAG, "requestGroupInfo returned null group")
                    return@requestGroupInfo
                }

                if (!ownership.isOurHostedGroup(group)) {
                    // Someone else's group is on the radio. Reading anything from it
                    // — its name, its credentials, its client count — would report
                    // another app's session as our hotspot, and recording its name
                    // would let the next start remove it without asking.
                    Log.w(
                        TAG,
                        "Observed group '${group.networkName}' is not the one we created"
                    )
                    return@requestGroupInfo
                }

                currentGroup = group

                // Update saved credentials if using system-generated ones
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                    credentials.ssid = group.networkName
                    credentials.password = group.passphrase
                }

                // Authoritative name straight from the framework, for the group we
                // just confirmed is ours.
                group.networkName?.let {
                    ownership.hostedGroupName = it
                    ownership.ownedGroupName = it
                }

                // Notify callback on FIRST successful group info retrieval
                if (!hasNotifiedStarted) {
                    hasNotifiedStarted = true
                    Log.d(TAG, "Group info received, notifying callback")
                    callback?.onHotspotStarted()
                } else {
                    // Subsequent updates
                    callback?.onConnectionInfoUpdated(getConnectionInfo())
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Wi-Fi permission was revoked while reading group info", e)
            failStartup(R.string.hotspot_error_permission)
        }
    }

    /**
     * Get the IP address of the P2P access point.
     * Looks for network interface starting with "p2p".
     */
    private fun getAccessPointAddress(): String? {
        try {
            val interfaces = NetworkInterface.getNetworkInterfaces()
            while (interfaces.hasMoreElements()) {
                val iface = interfaces.nextElement()
                if (iface.name.startsWith("p2p")) {
                    val addresses = iface.interfaceAddresses
                    for (addr in addresses) {
                        val address = addr.address
                        // IPv4 only (4 bytes)
                        if (address.address.size == 4) {
                            return address.hostAddress
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error getting access point address", e)
        }
        return null
    }

    /**
     * Connection information for the hotspot.
     */
    data class ConnectionInfo(
        val ssid: String,
        val password: String,
        val ipAddress: String,
        val connectedPeers: Int
    )

    /**
     * Callback interface for hotspot events.
     */
    interface HotspotCallback {
        fun onHotspotStarted()
        fun onConnectionInfoUpdated(info: ConnectionInfo?)

        /**
         * A Wi-Fi Direct group belonging to another app is active and the caller has
         * not confirmed replacing it. Ask the user, then retry with this name as
         * `confirmedReplacementName` if they accept. Nothing was disturbed.
         */
        fun onExistingGroupConflict(groupName: String)

        fun onError(@StringRes message: Int)
    }
}
