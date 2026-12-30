package com.bitchat.android.nostr.placefeed

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Which author keys are ours: the public identity and our per-cell personas. */
internal class PlaceFeedOwnKeys {

    private val _placePubkey = MutableStateFlow<String?>(null)
    val placePubkey: StateFlow<String?> = _placePubkey.asStateFlow()

    private val _publicPubkey = MutableStateFlow<String?>(null)
    val publicPubkey: StateFlow<String?> = _publicPubkey.asStateFlow()

    /**
     * Our per-cell persona pubkeys (lowercase hex -> cell) for the open place and its 8
     * neighbors. Content is signed with the persona of the cell it belongs to, so a reply or
     * reaction to a neighbor-cell post stays recognizably ours from either cell.
     */
    private val _cellPubkeys = MutableStateFlow<Map<String, String>>(emptyMap())
    val cellPubkeys: StateFlow<Map<String, String>> = _cellPubkeys.asStateFlow()

    fun isOwn(pubkeyHex: String): Boolean {
        val lower = pubkeyHex.lowercase()
        val placeOwn = _placePubkey.value
        if (placeOwn != null && lower == placeOwn) return true
        val publicOwn = _publicPubkey.value
        if (publicOwn != null && lower == publicOwn) return true
        return lower in _cellPubkeys.value
    }

    /** Every key of ours, in lowercase hex. */
    fun all(): Set<String> = buildSet {
        _placePubkey.value?.lowercase()?.let(::add)
        _publicPubkey.value?.lowercase()?.let(::add)
        _cellPubkeys.value.keys.forEach { add(it.lowercase()) }
    }

    /** Records our persona for [cell]; it is the displayed persona only for the center cell. */
    fun rememberCell(pubkeyHex: String, cell: String, centerGeohash: String) {
        val lower = pubkeyHex.lowercase()
        if (_cellPubkeys.value[lower] != cell) {
            _cellPubkeys.value = _cellPubkeys.value + (lower to cell)
        }
        if (cell == centerGeohash) _placePubkey.value = lower
    }

    fun rememberPublic(pubkeyHex: String) {
        _publicPubkey.value = pubkeyHex.lowercase()
    }

    /** Takes over the keys resolved for the place at [centerGeohash]; [byPubkey] has its center first. */
    fun setResolved(byPubkey: Map<String, String>, publicPubkeyHex: String?, centerGeohash: String) {
        _placePubkey.value = byPubkey.entries.firstOrNull()?.takeIf { it.value == centerGeohash }?.key
        _cellPubkeys.value = byPubkey
        _publicPubkey.value = publicPubkeyHex
    }

    /** Forgets the personas of the place being left; the public key is the same everywhere. */
    fun clearPersonas() {
        _placePubkey.value = null
        _cellPubkeys.value = emptyMap()
    }

    fun clear() {
        _placePubkey.value = null
        _publicPubkey.value = null
        _cellPubkeys.value = emptyMap()
    }
}
