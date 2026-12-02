package com.bitchat.android.panic

/**
 * Ends this process, and may open the app again in a new one. Every panic ends here, with the
 * panic marker still set, so the next launch wipes the sandbox again before anything reads
 * storage. A quit uses it when the app was opened while the quit was tearing the process down.
 * It does not return in the app.
 */
fun interface ProcessRestarter {
    /**
     * With [reopenOnlyIfInFront] the app is opened again only if it is in front of the person at
     * this moment: someone who left it during a panic does not get it back in front of them. The
     * process ends either way.
     */
    fun restart(reopenOnlyIfInFront: Boolean)
}
