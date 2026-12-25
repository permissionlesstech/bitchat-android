package com.bitchat.android.ui

import com.bitchat.android.R
import com.bitchat.android.favorites.FavoriteControlMessage

/** [FavoriteControlMessage.notice] in the user's language. */
fun FavoriteControlMessage.notice(peerName: String, weFavoriteThem: Boolean, strings: AppStrings): String {
    if (!isFavorite) return strings.get(R.string.favorite_removed_notice, peerName)
    val next = if (weFavoriteThem) {
        R.string.notification_favorite_body_mutual
    } else {
        R.string.notification_favorite_body_one_way
    }
    return strings.get(R.string.notification_favorite_title, peerName) + "\n" + strings.get(next)
}
