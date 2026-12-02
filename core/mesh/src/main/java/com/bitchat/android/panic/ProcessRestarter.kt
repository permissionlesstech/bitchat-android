package com.bitchat.android.panic

/**
 * Ends this process and, while the app is on screen, starts it again in a new one. Every panic
 * ends here, with the panic marker still set, so the next launch wipes the sandbox again before
 * anything reads storage. A quit uses it when the app was opened while the quit was tearing the
 * process down. It does not return in the app.
 */
fun interface ProcessRestarter {
    fun restart()
}
