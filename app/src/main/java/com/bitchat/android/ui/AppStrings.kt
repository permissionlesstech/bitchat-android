package com.bitchat.android.ui

import android.content.Context
import android.os.Build
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat

/** The app's texts in the user's language, for code that writes into a chat without a Context. */
fun interface AppStrings {
    fun get(@StringRes id: Int, vararg arguments: Any): String
}

/** Up to Android 12 only activities know the language chosen in the app; this follows it anywhere. */
fun Context.appStrings() = AppStrings { id, arguments ->
    val context = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        this
    } else {
        ContextCompat.getContextForLanguage(this)
    }
    context.getString(id, *arguments)
}
