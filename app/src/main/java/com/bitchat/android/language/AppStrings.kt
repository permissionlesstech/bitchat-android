package com.bitchat.android.language

import android.content.Context
import androidx.annotation.StringRes

/** The app's texts in the user's language, for code that writes into a chat without a Context. */
fun interface AppStrings {
    fun get(@StringRes id: Int, vararg arguments: Any): String
}

/** The texts of this context, which follow the language chosen in the app. */
fun Context.appStrings() = AppStrings { id, arguments -> getString(id, *arguments) }
