package com.bitchat.android.hotspot

import android.content.Context
import android.net.wifi.p2p.WifiP2pGroup
import android.os.Build
import android.util.Log

/**
 * Knows whether the Wi-Fi Direct group on the framework is the one we created. There is one for the
 * whole device, and Cast, Android Auto and Quick Share use it too.
 */
internal class HotspotGroupOwnership(
    private val context: Context,
    private val credentials: HotspotCredentials
) {
    private companion object {
        const val TAG = "HotspotMgr"

        // Records the group we created so a later run can tell our own orphan apart
        // from a group belonging to Cast, Android Auto or Quick Share.
        const val PREFS_NAME = "hotspot"
        const val KEY_OWNED_GROUP = "owned_group_name"
    }

    // Set once our own createGroup command is accepted, and re-checked against every
    // group snapshot afterwards. stopHotspot() only calls removeGroup() when this is
    // true: removal is device-scoped, so issuing it when the group on the framework
    // is not ours could only tear down another app's session (Cast, Android Auto,
    // Quick Share).
    var createdGroup = false

    // Framework-reported name of the group this session hosts, once known. Null while
    // the group is still forming, when a null snapshot carries no information.
    var hostedGroupName: String? = null

    private val prefs by lazy { context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE) }

    /** Network name of the last group this app created, surviving process death. */
    var ownedGroupName: String?
        get() = prefs.getString(KEY_OWNED_GROUP, null)
        set(value) = prefs.edit().putString(KEY_OWNED_GROUP, value).apply()

    /** Name our group has or, from Android 10 on, will have. Null while it is unknown. */
    val expectedGroupName: String?
        get() = hostedGroupName ?: if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        ) {
            credentials.ssid
        } else {
            null
        }

    fun clearOwnedGroupNameIfMatches(removedGroupName: String?) {
        if (HotspotStartupPolicy.shouldClearOwnedGroupName(ownedGroupName, removedGroupName)) {
            ownedGroupName = null
        }
    }

    /**
     * Is this snapshot the group this session created?
     *
     * `isGroupOwner` cannot answer that on its own: it reports that *this device*
     * hosts the group, which is equally true of an autonomous group another app
     * created here. Above Q we chose the network name, so it identifies our group
     * exactly. Below Q the framework names it, and the first snapshot after our own
     * createGroup succeeded is the only evidence available — after that the name is
     * fixed, and a group answering to a different one is not ours.
     */
    fun isOurHostedGroup(group: WifiP2pGroup): Boolean {
        if (!group.isGroupOwner) return false
        val name = group.networkName ?: return false

        hostedGroupName?.let { return name == it }

        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            name == credentials.ssid
        } else {
            true
        }
    }

    /**
     * Keep [createdGroup] honest about what is actually on the framework.
     *
     * Our group can disappear without us — Wi-Fi toggled, another app issuing its own
     * device-scoped removeGroup(), a driver reset — and another app can then create
     * one in its place. Believing the group present is still ours would make stop
     * remove that replacement, the exact disruption consent exists to prevent.
     *
     * Reconciled only once the framework has named our group: before that a null
     * snapshot means the group is still forming, not that it is gone. Losing the flag
     * to a transient null is safe in a way that keeping it is not — the group we
     * created is then left behind, and the next start recognises it by name and
     * removes it silently.
     */
    fun reconcile(group: WifiP2pGroup?) {
        val expectedName = expectedGroupName ?: return

        // A null snapshot is normal before the configured group appears. A non-null
        // group with a different name is positive evidence that ours was replaced.
        if (hostedGroupName == null && group == null) return

        val stillOurs = group != null && isOurHostedGroup(group)
        if (createdGroup && !stillOurs) {
            Log.w(TAG, "Group '$expectedName' is no longer ours; leaving what is present alone")
        }
        createdGroup = stillOurs
    }
}
