package com.bitchat.android.bridge

import android.content.Context
import com.bitchat.android.services.DataManager

/** The blocked Nostr senders, read again whenever the saved list changes. */
internal class BridgeBlockList(private val appContext: Context) {
    private val dataManager: DataManager by lazy {
        DataManager(appContext).apply { loadGeohashBlockedUsers() }
    }
    @Volatile
    private var loadedBlockListGeneration: Long = -1L

    fun isNostrSenderBlocked(pubkeyHex: String): Boolean {
        val currentGeneration = DataManager.blockListGeneration()
        if (loadedBlockListGeneration != currentGeneration) {
            dataManager.loadGeohashBlockedUsers()
            loadedBlockListGeneration = currentGeneration
        }
        val normalized = pubkeyHex.trim()
        if (normalized.isEmpty()) return false
        return dataManager.isGeohashUserBlocked(normalized) ||
            dataManager.isGeohashUserBlocked(normalized.lowercase())
    }

    /** Has the list read again on next use. */
    fun invalidate() {
        loadedBlockListGeneration = -1L
    }
}
