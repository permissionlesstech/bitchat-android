package com.bitchat.android.navigation

import androidx.navigation3.runtime.NavKey

/**
 * Navigation operations exposed to screens and ViewModels without leaking Compose snapshot-list
 * mutation details.
 */
interface Navigator {
    fun goTo(route: NavKey)
    fun goBack(): Boolean
    fun remove(route: NavKey): Boolean
    fun popTo(route: NavKey): Boolean
    fun reset(root: NavKey)
    fun replaceTop(route: NavKey)

    /** Puts [new] where [old] is, if that is still on top. What finishes late must not replace another page. */
    fun replaceIfTop(old: NavKey, new: NavKey)
}
