package com.bitchat.android.navigation

import androidx.navigation3.runtime.NavKey

/**
 * Marker interface for a [NavKey] rendered as a bottom sheet over the destination beneath it.
 * Register its entry with [sheetEntry].
 *
 * Invariant: a [SheetRoute] is always a leaf. Navigating to any destination while a [SheetRoute]
 * is on top replaces the sheet rather than stacking on top of it.
 */
interface SheetRoute : NavKey
