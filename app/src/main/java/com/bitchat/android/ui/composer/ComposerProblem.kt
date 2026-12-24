package com.bitchat.android.ui.composer

import androidx.annotation.StringRes
import com.bitchat.android.R

/** Why nothing came of a tap in the composer, said above it. */
enum class ComposerProblem(@StringRes val text: Int, val isFixedInSettings: Boolean = false) {
    PhotoUnreadable(R.string.composer_photo_unreadable),
    VideoUnreadable(R.string.video_prepare_failed),
    FileUnreadable(R.string.composer_file_unreadable),
    /** Takes the limit in megabytes. */
    FileTooLarge(R.string.composer_file_too_large),
    MicrophoneBlocked(R.string.composer_microphone_blocked, isFixedInSettings = true),
    RecordingFailed(R.string.composer_recording_failed)
}
