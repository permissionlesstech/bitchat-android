package com.bitchat.android.nostr.placefeed

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Local settings store for Place Feed preferences.
 *
 * All Place Feed settings are edited inside the Place Feed sheet and cleared on panic wipe.
 */
object PlaceFeedPreferences {
    private const val PREFS_NAME = "place_feed_preferences"
    private const val KEY_DEFAULT_SORT = "default_sort"
    private const val KEY_DEFAULT_FILTER = "default_filter"
    private const val KEY_INCLUDE_NEIGHBORS = "include_neighbors"
    private const val KEY_IDENTITY_MODE = "identity_mode"
    private const val KEY_DEFAULT_EXPIRY = "default_expiry"
    private const val KEY_AUTO_LOAD_MEDIA = "auto_load_media"

    private val _defaultSort = MutableStateFlow(PlaceFeedSort.LATEST)
    val defaultSort: StateFlow<PlaceFeedSort> = _defaultSort.asStateFlow()

    private val _defaultFilter = MutableStateFlow(PlaceFeedFilter.ALL)
    val defaultFilter: StateFlow<PlaceFeedFilter> = _defaultFilter.asStateFlow()

    private val _includeNeighborCells = MutableStateFlow(true)
    val includeNeighborCells: StateFlow<Boolean> = _includeNeighborCells.asStateFlow()

    private val _postingIdentityMode = MutableStateFlow(PostingIdentityMode.PLACE_PERSONA)
    val postingIdentityMode: StateFlow<PostingIdentityMode> = _postingIdentityMode.asStateFlow()

    private val _defaultExpiry = MutableStateFlow(PostExpiry.PERMANENT)
    val defaultExpiry: StateFlow<PostExpiry> = _defaultExpiry.asStateFlow()

    /** Privacy-first default: require explicit tap before fetching remote Blossom images over Tor. */
    private val _autoLoadMedia = MutableStateFlow(false)
    val autoLoadMedia: StateFlow<Boolean> = _autoLoadMedia.asStateFlow()

    @Volatile
    private var prefs: SharedPreferences? = null

    fun init(context: Context) {
        val sp = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        prefs = sp
        _defaultSort.value = PlaceFeedSort.fromStorageKey(sp.getString(KEY_DEFAULT_SORT, null))
        _defaultFilter.value = PlaceFeedFilter.fromStorageKey(sp.getString(KEY_DEFAULT_FILTER, null))
        _includeNeighborCells.value = sp.getBoolean(KEY_INCLUDE_NEIGHBORS, true)
        _postingIdentityMode.value = PostingIdentityMode.fromStorageKey(sp.getString(KEY_IDENTITY_MODE, null))
        _defaultExpiry.value = PostExpiry.fromStorageKey(sp.getString(KEY_DEFAULT_EXPIRY, null))
        _autoLoadMedia.value = sp.getBoolean(KEY_AUTO_LOAD_MEDIA, false)
    }

    fun setDefaultSort(sort: PlaceFeedSort) {
        _defaultSort.value = sort
        prefs?.edit()?.putString(KEY_DEFAULT_SORT, sort.storageKey)?.apply()
    }

    fun setDefaultFilter(filter: PlaceFeedFilter) {
        _defaultFilter.value = filter
        prefs?.edit()?.putString(KEY_DEFAULT_FILTER, filter.storageKey)?.apply()
    }

    fun setIncludeNeighborCells(include: Boolean) {
        _includeNeighborCells.value = include
        prefs?.edit()?.putBoolean(KEY_INCLUDE_NEIGHBORS, include)?.apply()
    }

    fun setPostingIdentityMode(mode: PostingIdentityMode) {
        _postingIdentityMode.value = mode
        prefs?.edit()?.putString(KEY_IDENTITY_MODE, mode.storageKey)?.apply()
    }

    fun setDefaultExpiry(expiry: PostExpiry) {
        _defaultExpiry.value = expiry
        prefs?.edit()?.putString(KEY_DEFAULT_EXPIRY, expiry.storageKey)?.apply()
    }

    fun setAutoLoadMedia(autoLoad: Boolean) {
        _autoLoadMedia.value = autoLoad
        prefs?.edit()?.putBoolean(KEY_AUTO_LOAD_MEDIA, autoLoad)?.apply()
    }

    /** Panic-wipe hook: restores safe defaults and clears persisted preferences. */
    fun clearAll() {
        _defaultSort.value = PlaceFeedSort.LATEST
        _defaultFilter.value = PlaceFeedFilter.ALL
        _includeNeighborCells.value = true
        _postingIdentityMode.value = PostingIdentityMode.PLACE_PERSONA
        _defaultExpiry.value = PostExpiry.PERMANENT
        _autoLoadMedia.value = false
        prefs?.edit()?.clear()?.apply()
    }
}
