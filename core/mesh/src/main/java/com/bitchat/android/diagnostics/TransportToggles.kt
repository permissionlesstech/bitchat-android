package com.bitchat.android.diagnostics

/**
 * Port allowing [DebugSettingsManager] in :core:mesh to toggle client-owned transports
 * (BLE mesh, Wi-Fi Aware) without depending on :app types. Defaults to no-op on clients
 * that do not expose debug transport toggles (such as Wear OS).
 */
interface TransportToggles {
    fun setBleEnabled(enabled: Boolean) = Unit
    fun setWifiAwareEnabled(enabled: Boolean) = Unit

    object NoOp : TransportToggles
}
