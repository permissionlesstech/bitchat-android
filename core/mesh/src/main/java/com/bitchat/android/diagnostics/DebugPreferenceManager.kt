package com.bitchat.android.diagnostics

import android.content.Context
import android.content.SharedPreferences

/**
 * SharedPreferences-backed persistence for debug settings.
 * Keeps the DebugSettingsManager stateless with regard to Android Context.
 */
object DebugPreferenceManager {
    private const val PREFS_NAME = "bitchat_debug_settings"
    private const val KEY_VERBOSE = "verbose_logging"
    private const val KEY_GATT_SERVER = "gatt_server_enabled"
    private const val KEY_GATT_CLIENT = "gatt_client_enabled"
    private const val KEY_PACKET_RELAY = "packet_relay_enabled"
    private const val KEY_MAX_CONN_OVERALL = "max_connections_overall"
    private const val KEY_MAX_CONN_SERVER = "max_connections_server"
    private const val KEY_MAX_CONN_CLIENT = "max_connections_client"
    private const val KEY_SEEN_PACKET_CAP = "seen_packet_capacity"
    // GCS keys (no migration/back-compat)
    private const val KEY_GCS_MAX_BYTES = "gcs_max_filter_bytes"
    private const val KEY_GCS_FPR = "gcs_filter_fpr_percent"
    // Transport master toggles
    private const val KEY_BLE_ENABLED = "ble_enabled"
    private const val KEY_WIFI_AWARE_ENABLED = "wifi_aware_enabled"
    private const val KEY_WIFI_AWARE_VERBOSE = "wifi_aware_verbose"
    private const val KEY_BLE_LONG_RANGE_MODE = "ble_long_range_mode"
    private const val KEY_BLE_CODED_CODING = "ble_coded_coding"
    private const val KEY_BLE_ADAPTIVE_ENTER_DBM = "ble_adaptive_enter_dbm"
    private const val KEY_BLE_ADAPTIVE_LEAVE_DBM = "ble_adaptive_leave_dbm"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private fun ready(): Boolean = ::prefs.isInitialized

    fun getVerboseLogging(default: Boolean = false): Boolean =
        if (ready()) prefs.getBoolean(KEY_VERBOSE, default) else default

    fun setVerboseLogging(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_VERBOSE, value).apply()
    }

    fun getGattServerEnabled(default: Boolean = true): Boolean =
        if (ready()) prefs.getBoolean(KEY_GATT_SERVER, default) else default

    fun setGattServerEnabled(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_GATT_SERVER, value).apply()
    }

    fun getGattClientEnabled(default: Boolean = true): Boolean =
        if (ready()) prefs.getBoolean(KEY_GATT_CLIENT, default) else default

    fun setGattClientEnabled(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_GATT_CLIENT, value).apply()
    }

    fun getPacketRelayEnabled(default: Boolean = true): Boolean =
        if (ready()) prefs.getBoolean(KEY_PACKET_RELAY, default) else default

    fun setPacketRelayEnabled(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_PACKET_RELAY, value).apply()
    }

    // Optional connection limits (0 or missing => use defaults)
    fun getMaxConnectionsOverall(default: Int = 8): Int =
        if (ready()) prefs.getInt(KEY_MAX_CONN_OVERALL, default) else default

    fun setMaxConnectionsOverall(value: Int) {
        if (ready()) prefs.edit().putInt(KEY_MAX_CONN_OVERALL, value).apply()
    }

    fun getMaxConnectionsServer(default: Int = 8): Int =
        if (ready()) prefs.getInt(KEY_MAX_CONN_SERVER, default) else default

    fun setMaxConnectionsServer(value: Int) {
        if (ready()) prefs.edit().putInt(KEY_MAX_CONN_SERVER, value).apply()
    }

    fun getMaxConnectionsClient(default: Int = 8): Int =
        if (ready()) prefs.getInt(KEY_MAX_CONN_CLIENT, default) else default

    fun setMaxConnectionsClient(value: Int) {
        if (ready()) prefs.edit().putInt(KEY_MAX_CONN_CLIENT, value).apply()
    }

    // Sync/GCS settings
    fun getSeenPacketCapacity(default: Int = 500): Int =
        if (ready()) prefs.getInt(KEY_SEEN_PACKET_CAP, default) else default

    fun setSeenPacketCapacity(value: Int) {
        if (ready()) prefs.edit().putInt(KEY_SEEN_PACKET_CAP, value).apply()
    }

    fun getGcsMaxFilterBytes(default: Int = 400): Int =
        if (ready()) prefs.getInt(KEY_GCS_MAX_BYTES, default) else default

    fun setGcsMaxFilterBytes(value: Int) {
        if (ready()) prefs.edit().putInt(KEY_GCS_MAX_BYTES, value).apply()
    }

    fun getGcsFprPercent(default: Double = 1.0): Double =
        if (ready()) java.lang.Double.longBitsToDouble(prefs.getLong(KEY_GCS_FPR, java.lang.Double.doubleToRawLongBits(default))) else default

    fun setGcsFprPercent(value: Double) {
        if (ready()) prefs.edit().putLong(KEY_GCS_FPR, java.lang.Double.doubleToRawLongBits(value)).apply()
    }

    // Transport toggles
    fun getBleEnabled(default: Boolean = true): Boolean =
        if (ready()) prefs.getBoolean(KEY_BLE_ENABLED, default) else default

    fun setBleEnabled(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_BLE_ENABLED, value).apply()
    }

    fun getWifiAwareEnabled(default: Boolean = false): Boolean =
        if (ready()) prefs.getBoolean(KEY_WIFI_AWARE_ENABLED, default) else default

    fun setWifiAwareEnabled(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_WIFI_AWARE_ENABLED, value).apply()
    }

    fun getWifiAwareVerbose(default: Boolean = false): Boolean =
        if (ready()) prefs.getBoolean(KEY_WIFI_AWARE_VERBOSE, default) else default

    fun setWifiAwareVerbose(value: Boolean) {
        if (ready()) prefs.edit().putBoolean(KEY_WIFI_AWARE_VERBOSE, value).apply()
    }

    fun getBleLongRangeMode(default: String): String =
        if (ready()) prefs.getString(KEY_BLE_LONG_RANGE_MODE, default) ?: default else default

    fun setBleLongRangeMode(value: String) {
        if (ready()) prefs.edit().putString(KEY_BLE_LONG_RANGE_MODE, value).apply()
    }

    fun getBleCodedCoding(default: String): String =
        if (ready()) prefs.getString(KEY_BLE_CODED_CODING, default) ?: default else default

    fun setBleCodedCoding(value: String) {
        if (ready()) prefs.edit().putString(KEY_BLE_CODED_CODING, value).apply()
    }

    fun getBleAdaptiveEnterDbm(default: Int): Int =
        if (ready()) prefs.getInt(KEY_BLE_ADAPTIVE_ENTER_DBM, default) else default

    fun getBleAdaptiveLeaveDbm(default: Int): Int =
        if (ready()) prefs.getInt(KEY_BLE_ADAPTIVE_LEAVE_DBM, default) else default

    fun setBleAdaptiveThresholds(enterDbm: Int, leaveDbm: Int) {
        if (ready()) {
            prefs.edit()
                .putInt(KEY_BLE_ADAPTIVE_ENTER_DBM, enterDbm)
                .putInt(KEY_BLE_ADAPTIVE_LEAVE_DBM, leaveDbm)
                .apply()
        }
    }
}
