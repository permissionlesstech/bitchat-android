package com.bitchat.android.chat

import android.content.Context
import android.content.res.Resources
import com.bitchat.android.R

/** What a person is called when nobody told us their name. */
internal fun unknownPersonLabel(context: Context): String = try {
    context.getString(R.string.unknown)
} catch (_: Resources.NotFoundException) {
    "Unknown"
}
