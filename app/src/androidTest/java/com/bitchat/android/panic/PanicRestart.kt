package com.bitchat.android.panic

import android.content.Context
import androidx.test.platform.app.InstrumentationRegistry
import com.bitchat.android.testhook.MeshTestAccess
import com.bitchat.android.testhook.ProcessRestartObserver
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

/**
 * Takes the place of the restart a panic ends in. A device test dies with its process, so it
 * cannot follow a real one: here the restart is counted, the test looks at what the panic left at
 * that moment, and then this process does what the next one does at launch, so the tests that
 * follow find a working app.
 *
 * Everything runs inside the restart request, on the panic's thread: between a real request and
 * the end of the process nothing else runs on the main thread either.
 */
class PanicRestart(context: Context = InstrumentationRegistry.getInstrumentation().targetContext) {
    private val context = context.applicationContext
    private val graph = MeshTestAccess.of(this.context)
    private val count = AtomicInteger()

    /** What the panic left when it asked for the restart. */
    data class Left(
        val markerPending: Boolean,
        val markerOnDisk: Boolean,
        val identityEnding: Boolean,
        val anIdentityCouldBeBuilt: Boolean,
    )

    /** How many restarts were asked for. */
    val requests: Int get() = count.get()

    @Volatile
    var left: Left? = null
        private set

    /** What the launch that followed found: whether a marker was pending, and whether its wipe confirmed. */
    @Volatile
    var nextLaunch: StartupWipe.Outcome? = null
        private set

    /** Runs at the restart request, before anything stands in for the next process. */
    @Volatile
    var atRestart: () -> Unit = {}

    fun install() {
        ProcessRestartObserver.onRestart = {
            count.incrementAndGet()
            val holder = graph.identityHolder()
            left = Left(
                markerPending = graph.panicMarker().pending,
                markerOnDisk = File(context.noBackupFilesDir, PanicMarker.NAME).exists(),
                identityEnding = holder.ending.value,
                anIdentityCouldBeBuilt = runCatching { holder.current }.isSuccess,
            )
            try {
                atRestart()
            } finally {
                standInForTheNextProcess()
            }
        }
    }

    fun uninstall() {
        ProcessRestartObserver.onRestart = null
    }

    /**
     * What `Application.onCreate` does in the process after a panic: the wipe again, the marker
     * cleared once it confirms, the cleanups again with the outcome recorded, and the new
     * identity's start-up. The marker is the graph's, which the panic set, since this process
     * goes on with it.
     */
    private fun standInForTheNextProcess() {
        val launch = StartupWipe.finishPendingWipe(context, marker = graph.panicMarker())
        StartupWipe.replayCleanups(graph.panicCleanups(), launch, PanicOutcome(context))
        nextLaunch = launch
        if (launch.markerClear) graph.identityStartup().onIdentityStarted()
    }
}
