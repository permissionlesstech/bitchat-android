package com.bitchat.android.service.notifications

/** The texts of the notifications, in the language the app shows. */
internal class NotificationText(private val resolveString: (Int, Array<out Any>) -> String) {
    operator fun invoke(resId: Int, vararg args: Any): String = resolveString(resId, args)
}
