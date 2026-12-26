package com.bitchat.android.services

import android.content.Context
import com.bitchat.android.favorites.FavoritesPersistenceService
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Gives injected classes the process-wide [FavoritesPersistenceService]. The service itself is not
 * injected, because creating it opens the identity storage.
 */
@Singleton
class FavoritesAccess @Inject constructor(@ApplicationContext private val context: Context) {
    /** Throws if nothing has initialized the service yet. */
    val current: FavoritesPersistenceService
        get() = FavoritesPersistenceService.shared

    /** Creates the service unless there is one. */
    fun initialize() = FavoritesPersistenceService.initialize(context)
}
