package com.bitchat.android.features.media.remote

import androidx.annotation.StringRes
import com.bitchat.android.core.chat.R
import java.io.IOException

/** A remote media transfer failed for a [reason] that can be shown to the user. */
internal class RemoteMediaException(
    val reason: Reason,
    cause: Throwable? = null
) : IOException(reason.name, cause) {
    enum class Reason(@param:StringRes val messageRes: Int) {
        TOR_NOT_READY(R.string.remote_media_error_tor),
        SERVER_UNREACHABLE(R.string.remote_media_error_server),
        NO_LONGER_AVAILABLE(R.string.remote_media_error_gone),
        FAILED_SAFETY_CHECK(R.string.remote_media_error_unsafe),
        TOO_LARGE(R.string.remote_media_error_too_large),
        UNSUPPORTED_TYPE(R.string.remote_media_error_type),
        RECIPIENT_UNREACHABLE(R.string.remote_media_error_recipient),
        STORAGE(R.string.remote_media_error_storage)
    }
}
