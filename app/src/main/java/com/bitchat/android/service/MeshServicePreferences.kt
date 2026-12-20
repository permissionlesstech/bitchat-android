package com.bitchat.android.service

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object MeshServicePreferences {
    private const val PREFS_NAME = "bitchat_mesh_service_prefs"
    private const val KEY_AUTO_START = "auto_start_on_boot"
    private const val KEY_BACKGROUND_ENABLED = "background_enabled"
    private const val KEY_LOCAL_MESH_ENABLED = "local_mesh_enabled"

    private lateinit var prefs: SharedPreferences

    private val _localMeshEnabled = MutableStateFlow(true)
    val localMeshEnabled: StateFlow<Boolean> = _localMeshEnabled.asStateFlow()

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        _localMeshEnabled.value = prefs.getBoolean(KEY_LOCAL_MESH_ENABLED, true)
    }

    internal fun ensureInitialized(context: Context) {
        if (!::prefs.isInitialized) {
            runCatching { init(context.applicationContext ?: context) }
        }
    }

    fun isAutoStartEnabled(default: Boolean = true): Boolean {
        if (!::prefs.isInitialized) return default
        return prefs.getBoolean(KEY_AUTO_START, default)
    }

    fun setAutoStartEnabled(enabled: Boolean) {
        if (!::prefs.isInitialized) return
        prefs.edit().putBoolean(KEY_AUTO_START, enabled).apply()
    }

    fun isBackgroundEnabled(default: Boolean = true): Boolean {
        if (!::prefs.isInitialized) return default
        return prefs.getBoolean(KEY_BACKGROUND_ENABLED, default)
    }

    fun setBackgroundEnabled(enabled: Boolean) {
        if (!::prefs.isInitialized) return
        prefs.edit().putBoolean(KEY_BACKGROUND_ENABLED, enabled).apply()
    }

    fun isLocalMeshEnabled(default: Boolean = true): Boolean {
        if (!::prefs.isInitialized) return default
        return prefs.getBoolean(KEY_LOCAL_MESH_ENABLED, default)
    }

    fun setLocalMeshEnabled(enabled: Boolean) {
        _localMeshEnabled.value = enabled
        if (::prefs.isInitialized) {
            prefs.edit().putBoolean(KEY_LOCAL_MESH_ENABLED, enabled).apply()
        }
    }
}
