package com.bitchat.android.panic

/**
 * System-side panic cleanup (OS notifications, shortcuts, clipboard, in-memory debug buffers)
 * executed alongside [SandboxWipe]. Returns `true` only when the cleanup confirmed.
 */
fun interface PanicCleanup {
    fun clear(): Boolean
}
