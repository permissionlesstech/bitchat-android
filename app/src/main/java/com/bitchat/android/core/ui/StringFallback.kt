package com.bitchat.android.core.ui

import android.content.Context
import android.content.res.Resources

internal fun getStringOrFallback(
    context: Context,
    resId: Int,
    fallback: String,
    vararg formatArgs: Any,
): String = try {
    if (formatArgs.isEmpty()) {
        context.getString(resId)
    } else {
        context.getString(resId, *formatArgs)
    }
} catch (_: Resources.NotFoundException) {
    fallback
}
