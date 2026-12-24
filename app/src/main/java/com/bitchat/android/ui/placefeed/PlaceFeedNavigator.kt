package com.bitchat.android.ui.placefeed

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** Which page of the Place Feed sheet is open, and the pages under it. */
@Stable
internal class PlaceFeedNavigator(private val clearError: () -> Unit) {
    private val backStack = mutableStateListOf<PlaceFeedRoute>(PlaceFeedRoute.Feed)

    /** The last move went back, so the page change slides the other way. */
    var navigatingBack by mutableStateOf(false)
        private set

    val currentRoute: PlaceFeedRoute get() = backStack.last()

    val canGoBack: Boolean get() = backStack.size > 1

    fun push(route: PlaceFeedRoute) {
        // What failed on one page is no news on the next.
        clearError()
        navigatingBack = false
        backStack.add(route)
    }

    fun pop() {
        if (backStack.size > 1) {
            clearError()
            navigatingBack = true
            backStack.removeAt(backStack.lastIndex)
        }
    }

    fun popToFeed() {
        navigatingBack = true
        while (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }
}
