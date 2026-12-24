package com.bitchat.android.service.notifications

import android.content.Context
import com.bitchat.android.R
import com.bitchat.android.conversations.NotificationTextUtils
import com.bitchat.android.language.AppStrings
import com.bitchat.android.language.appStrings

/** [NotificationTextUtils.Labels] in the user's language, in the words a quote uses. */
fun messagePreviewLabels(strings: AppStrings) = NotificationTextUtils.Labels(
    photo = strings.get(R.string.reply_preview_photo),
    voice = strings.get(R.string.reply_preview_voice),
    video = strings.get(R.string.reply_preview_video),
    file = strings.get(R.string.reply_preview_file),
    reaction = { emoji -> strings.get(R.string.reaction_preview, emoji) }
)

fun Context.messagePreviewLabels() = messagePreviewLabels(appStrings())
