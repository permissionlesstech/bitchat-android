package com.bitchat.android.navigation

import androidx.navigation3.runtime.NavKey

/**
 * A route shown as a bottom sheet over the screen beneath it. Register its destination with
 * [sheetEntry].
 *
 * The navigator reads this to keep a sheet a leaf: see [Navigator.goTo].
 */
interface SheetRoute : NavKey
