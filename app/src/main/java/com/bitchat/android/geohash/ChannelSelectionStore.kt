package com.bitchat.android.geohash

import android.util.Log
import com.bitchat.android.geohash.LocationChannelManager.LocationSelectionSource
import com.bitchat.android.services.DataManager
import com.google.gson.Gson
import com.google.gson.JsonSyntaxException

/** What was selected when the app last ran. [channel] is null if it no longer makes sense. */
internal data class SavedChannelSelection(
    val channel: ChannelID?,
    val source: LocationSelectionSource?
)

/** Saves which channel is selected and where that choice came from. */
internal class ChannelSelectionStore(private val dataManager: DataManager) {
    private val gson = Gson()

    fun save(
        channel: ChannelID,
        source: LocationSelectionSource?
    ) {
        try {
            val channelData = when (channel) {
                is ChannelID.Mesh -> gson.toJson(PersistedChannel(mesh = true))
                is ChannelID.Location -> gson.toJson(
                    PersistedChannel(
                        mesh = false,
                        level = channel.channel.level.name,
                        geohash = channel.channel.geohash,
                        source = source?.name
                    )
                )
            }
            dataManager.saveLastGeohashChannel(channelData)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to save channel selection")
        }
    }

    /** Returns null if nothing is stored or it cannot be read. */
    fun load(): SavedChannelSelection? {
        return try {
            val channelData = dataManager.loadLastGeohashChannel()
            if (channelData.isNullOrBlank()) return null
            val persisted = gson.fromJson(channelData, PersistedChannel::class.java)
            SavedChannelSelection(persisted?.toChannel(), persisted?.selectionSource())
        } catch (e: JsonSyntaxException) {
            Log.e(TAG, "Failed to parse persisted channel data")
            null
        } catch (e: Exception) {
            Log.e(TAG, "Failed to load persisted channel")
            null
        }
    }

    data class PersistedChannel(
        val mesh: Boolean,
        val level: String? = null,
        val geohash: String? = null,
        val source: String? = null
    ) {
        fun toChannel(): ChannelID? {
            return if (mesh) {
                ChannelID.Mesh
            } else {
                val levelName = level ?: return null
                val gh = geohash ?: return null
                ChannelID.Location.fromPersisted(levelName, gh)
            }
        }

        fun selectionSource(): LocationSelectionSource? {
            if (mesh) return null
            return source?.let {
                runCatching { LocationSelectionSource.valueOf(it) }.getOrNull()
            } ?: LocationSelectionSource.NEARBY
        }
    }

    private companion object {
        const val TAG = "LocationChannelManager"
    }
}
