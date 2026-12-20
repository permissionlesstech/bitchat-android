package com.bitchat.android.testhook

/**
 * Lets a device test see the restart a panic ends in without dying with the process. Debug builds
 * only.
 *
 * While [onRestart] is set it is called in place of the restart, on the panic's thread, and the
 * process lives on with no identity and the panic marker set. The test then looks at what the
 * panic left and stands in for the next process itself. Clear it when the test is done.
 */
object ProcessRestartObserver {
    @Volatile
    var onRestart: ((reopenOnlyIfInFront: Boolean) -> Unit)? = null
}
