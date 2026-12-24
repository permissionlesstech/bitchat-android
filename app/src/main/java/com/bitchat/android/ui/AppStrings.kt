package com.bitchat.android.ui

import androidx.annotation.StringRes

/** The app's texts in the user's language, for code that writes into a chat without a Context. */
fun interface AppStrings {
    fun get(@StringRes id: Int, vararg arguments: Any): String
}
