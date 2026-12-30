package com.bitchat.android.panic

/**
 * Terminates the current app process and optionally relaunches the app in a fresh process.
 *
 * Used by both emergency panic wipes and reopen-during-shutdown so the restarted app always
 * starts with clean process memory, clean singletons, and clean transport state.
 */
fun interface ProcessRestarter {
    /**
     * Ends the current process.
     *
     * @param reopenOnlyIfInFront when true, relaunches the app only if this process currently
     *   holds the top foreground Activity (so leaving with Home/Recents during a panic never
     *   pulls the app back to the front). When false, always relaunches.
     */
    fun restart(reopenOnlyIfInFront: Boolean)
}
