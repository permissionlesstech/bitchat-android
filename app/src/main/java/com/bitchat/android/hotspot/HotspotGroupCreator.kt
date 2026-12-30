package com.bitchat.android.hotspot

import android.annotation.SuppressLint
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.WifiP2pManager.ActionListener
import android.net.wifi.p2p.WifiP2pManager.BUSY
import android.net.wifi.p2p.WifiP2pManager.Channel
import android.net.wifi.p2p.WifiP2pManager.ERROR
import android.net.wifi.p2p.WifiP2pManager.P2P_UNSUPPORTED
import android.os.Build
import android.os.Handler
import android.util.Log
import androidx.annotation.StringRes
import com.bitchat.android.R

/**
 * Creates our Wi-Fi Direct group: clears one that an earlier run left behind, and tries again while
 * the framework is busy. Whatever arrives after [currentChannel] has changed is ignored.
 */
internal class HotspotGroupCreator(
    private val wifiP2pManager: WifiP2pManager?,
    private val handler: Handler,
    private val credentials: HotspotCredentials,
    private val ownership: HotspotGroupOwnership,
    private val currentChannel: () -> Channel?,
    private val listener: Listener
) {
    interface Listener {
        fun onGroupCreated()
        fun onCreationFailed(@StringRes message: Int)

        /** A group belonging to another app is up, and the user has not agreed to disconnect it. */
        fun onExistingGroupConflict(groupName: String)
    }

    private companion object {
        const val TAG = "HotspotMgr"
    }

    // Name of the foreign group the user explicitly agreed to disconnect, or null.
    // Consent is per-group: a group with a different name asks again.
    var confirmedReplacementName: String? = null

    // Last Wi-Fi P2P state seen on the broadcast, or null before the first one arrives
    var lastP2pState: Int? = null

    /**
     * Ask the framework for the current P2P state before the first attempt.
     *
     * When P2P is disabled the state machine answers every createGroup with BUSY —
     * the same code a genuinely transient collision returns — so without this check
     * a permanent failure is indistinguishable from a retryable one.
     */
    @SuppressLint("MissingPermission")
    fun createGroupWhenP2pAvailable() {
        val ch = currentChannel() ?: return

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            clearStaleGroupThenCreate(ch, attempt = 1)
            return
        }

        try {
            wifiP2pManager?.requestP2pState(ch) { state ->
                if (currentChannel() !== ch) return@requestP2pState
                lastP2pState = state
                clearStaleGroupThenCreate(ch, attempt = 1)
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Wi-Fi permission was revoked while reading P2P state", e)
            listener.onCreationFailed(R.string.hotspot_error_permission)
        }
    }

    /**
     * A P2P group survives the process that created it, so a previous session killed
     * while hosting leaves an orphan behind. The framework then rejects createGroup
     * with BUSY for as long as that group exists, which no retry can clear.
     */
    @SuppressLint("MissingPermission")
    private fun clearStaleGroupThenCreate(ch: Channel, attempt: Int) {
        try {
            wifiP2pManager?.requestGroupInfo(ch) { existingGroup ->
                if (currentChannel() !== ch) return@requestGroupInfo

                val action = HotspotStartupPolicy.startAction(
                    p2pState = lastP2pState,
                    existingGroupName = existingGroup?.networkName,
                    ownedGroupName = ownership.ownedGroupName,
                    confirmedGroupName = confirmedReplacementName
                )

                when (action) {
                    is HotspotStartupPolicy.StartAction.Fail -> {
                        Log.w(TAG, "Not attempting group creation: ${action.message}")
                        listener.onCreationFailed(action.message)
                    }
                    HotspotStartupPolicy.StartAction.ConfirmReplaceExisting -> {
                        val name = existingGroup?.networkName
                        if (name == null) {
                            // Unreachable while the policy requires a name, but there
                            // is nothing safe to bind consent to without one.
                            listener.onCreationFailed(R.string.hotspot_error_busy)
                        } else {
                            Log.i(TAG, "Existing group '$name' is not ours; asking the user")
                            listener.onExistingGroupConflict(name)
                        }
                    }
                    HotspotStartupPolicy.StartAction.Create ->
                        createGroup(attempt, oldGroupCleared = true)
                    HotspotStartupPolicy.StartAction.RemoveStaleGroupThenCreate -> {
                        Log.w(TAG, "Removing stale group '${existingGroup?.networkName}' before creating")
                        removeStaleGroup(ch, attempt)
                    }
                }
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Wi-Fi permission was revoked while reading group info", e)
            listener.onCreationFailed(R.string.hotspot_error_permission)
        }
    }

    private fun removeStaleGroup(ch: Channel, attempt: Int) {
        try {
            wifiP2pManager?.removeGroup(ch, object : ActionListener {
                override fun onSuccess() {
                    if (currentChannel() !== ch) return
                    Log.d(TAG, "Stale group removed")
                    createGroup(attempt, oldGroupCleared = true)
                }
                override fun onFailure(reason: Int) {
                    if (currentChannel() !== ch) return
                    // Creation may still succeed, and a BUSY reply here backs off as usual.
                    Log.w(TAG, "Failed to remove stale group: $reason; attempting creation anyway")
                    createGroup(attempt, oldGroupCleared = false)
                }
            })
        } catch (e: SecurityException) {
            Log.e(TAG, "Wi-Fi permission was revoked while removing the existing group", e)
            listener.onCreationFailed(R.string.hotspot_error_permission)
        }
    }

    /**
     * Create Wi-Fi P2P group.
     *
     * @param oldGroupCleared false when a previous group may still exist (its removal
     *   just failed). The ownership marker keeps the OLD group's name in that case:
     *   overwriting it early would make a BUSY retry classify our own stale group as
     *   foreign and raise a spurious consent dialog. On success the group-info poll
     *   records the authoritative name anyway.
     */
    @SuppressLint("MissingPermission")
    private fun createGroup(attempt: Int, oldGroupCleared: Boolean) {
        val ch = currentChannel() ?: return

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                // Record before the call: if the process dies between creation and the
                // first group info, the next run still knows this orphan is ours.
                if (oldGroupCleared) {
                    ownership.ownedGroupName = credentials.ssid
                }

                // Android 10+: Custom SSID and password
                val config = WifiP2pConfig.Builder()
                    .setNetworkName(credentials.ssid!!)
                    .setPassphrase(credentials.password!!)
                    .setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ) // Force 2.4GHz for compatibility
                    .build()

                wifiP2pManager?.createGroup(ch, config, groupActionListener(attempt, ch))
            } else {
                // Android 9 and below: System-generated SSID/password
                wifiP2pManager?.createGroup(ch, groupActionListener(attempt, ch))
            }
        } catch (e: SecurityException) {
            Log.e(TAG, "Wi-Fi permission was revoked while creating the group", e)
            listener.onCreationFailed(R.string.hotspot_error_permission)
        }
    }

    private fun groupActionListener(attempt: Int, requestChannel: Channel) = object : ActionListener {
        override fun onSuccess() {
            if (currentChannel() !== requestChannel) {
                // Ours by construction: this listener only observes our own createGroup.
                Log.w(TAG, "Removing group created after hotspot was stopped")
                try {
                    wifiP2pManager?.removeGroup(requestChannel, null)
                } catch (e: SecurityException) {
                    // The orphan stays; the next start recognises it via ownedGroupName.
                    Log.e(TAG, "Could not remove the late group; permission was revoked", e)
                }
                return
            }
            Log.d(TAG, "P2P group created successfully")
            ownership.createdGroup = true
            listener.onGroupCreated()
        }

        override fun onFailure(reason: Int) {
            if (currentChannel() != null) {
                handleGroupCreationFailure(reason, attempt)
            }
        }
    }

    /**
     * Handle group creation failure, backing off only for genuinely transient causes.
     */
    private fun handleGroupCreationFailure(reason: Int, attempt: Int) {
        val reasonStr = when (reason) {
            ERROR -> "ERROR"
            P2P_UNSUPPORTED -> "P2P_UNSUPPORTED"
            BUSY -> "BUSY"
            else -> "UNKNOWN($reason)"
        }

        Log.w(
            TAG,
            "Failed to create group: $reasonStr " +
                "(attempt $attempt/${HotspotStartupPolicy.MAX_ATTEMPTS}, p2pState=$lastP2pState)"
        )

        when (val decision = HotspotStartupPolicy.decide(reason, attempt, lastP2pState)) {
            is HotspotStartupPolicy.Decision.Retry -> {
                Log.d(TAG, "Retrying group creation in ${decision.delayMillis}ms")
                handler.postDelayed({
                    // Re-check for a stale group each round: BUSY is also how the
                    // framework reports "a group already exists".
                    currentChannel()?.let { clearStaleGroupThenCreate(it, attempt + 1) }
                }, decision.delayMillis)
            }
            is HotspotStartupPolicy.Decision.Fail -> listener.onCreationFailed(decision.message)
        }
    }
}
