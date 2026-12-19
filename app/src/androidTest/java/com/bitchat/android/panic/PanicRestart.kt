package com.bitchat.android.panic

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.bitchat.android.AppPhase
import com.bitchat.android.MainActivity
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.testhook.MeshTestAccess
import com.bitchat.android.testhook.ProcessRestartObserver
import java.io.File
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Takes the place of the restart a panic ends in. A device test dies with its process, so it
 * cannot follow a real one. Here the restart is counted and the test reads what the panic left
 * at that moment; that is the first half of what a panic does, and all a test asserts about it.
 *
 * The process the panic ran in is then of no use: it has no identity and may build none. So
 * that the next test finds a working app, the restart request also ends as a real one would:
 * every Activity is finished, and the app's own start-up runs, the same calls in the same
 * order as `Application.onCreate` makes in the next process (the wipe again, the marker cleared
 * once it confirms, the cleanups again with the outcome recorded, the identity's two start-up
 * halves). It runs inside the request, on the panic's thread, because nothing else runs on the
 * main thread between a real request and the end of the process either.
 *
 * What a launch after a panic shows is the second half: a test opens a new Activity with
 * [openTheAppAgain], as the system does in the next process.
 */
class PanicRestart(context: Context = InstrumentationRegistry.getInstrumentation().targetContext) {
    private val context = context.applicationContext
    private val graph = MeshTestAccess.of(this.context)
    private val count = AtomicInteger()
    private val finished = Semaphore(0)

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

    /** What the last request asked of the relaunch. */
    @Volatile
    var reopenOnlyIfInFront: Boolean? = null
        private set

    /** What the start-up that followed found: whether a marker was pending, and whether its wipe confirmed. */
    @Volatile
    var nextLaunch: StartupWipe.Outcome? = null
        private set

    /** Runs at the restart request, on the panic's thread, before anything else here. */
    @Volatile
    var atRestart: () -> Unit = {}

    /** Runs after the Activities were finished and before the start-up, as if between two processes. */
    @Volatile
    var betweenProcesses: () -> Unit = {}

    fun install() {
        ProcessRestartObserver.onRestart = { onlyIfInFront ->
            count.incrementAndGet()
            reopenOnlyIfInFront = onlyIfInFront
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
                finishEveryActivity()
                try {
                    betweenProcesses()
                } finally {
                    startUpAsTheNextProcessDoes()
                    finished.release()
                }
            }
        }
    }

    fun uninstall() {
        ProcessRestartObserver.onRestart = null
        reopened.forEach { it.close() }
        reopened.clear()
    }

    private val reopened = ArrayList<ActivityScenario<MainActivity>>()

    /** Waits for the restart request, then opens the app again; [uninstall] closes it. */
    fun awaitAndOpenTheAppAgain(): ActivityScenario<MainActivity> {
        await()
        return openTheAppAgain().also { reopened += it }
    }

    /** Waits until one more restart request has been handled to its end. */
    fun await(timeoutMs: Long = 30_000) {
        check(finished.tryAcquire(timeoutMs, TimeUnit.MILLISECONDS)) { "The panic asked for no restart" }
    }

    private fun finishEveryActivity() {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        Stage.values().filter { it != Stage.DESTROYED }
            .flatMap { monitor.getActivitiesInStage(it) }
            .forEach { it.finish() }
    }

    /**
     * The app's start-up, as `Application.onCreate` runs it. The marker is the graph's, which
     * the panic set, since this process goes on with it.
     */
    private fun startUpAsTheNextProcessDoes() {
        val launch = StartupWipe.finishPendingWipe(context, marker = graph.panicMarker())
        StartupWipe.replayCleanups(graph.panicCleanups(), launch, PanicOutcome(context))
        nextLaunch = launch
        if (launch.markerClear) {
            val startup = graph.appIdentityStartup()
            startup.restoreIdentityState()
            startup.startIdentityServices()
        }
    }

    companion object {
        /** Opens the app as the launcher does and waits for the chat. */
        fun openTheAppAgain(): ActivityScenario<MainActivity> =
            ActivityScenario.launch(MainActivity::class.java).also { scenario ->
                await("the chat") {
                    var ready = false
                    scenario.onActivity {
                        ready = it.startupGate.phase.value == AppPhase.READY && it.navigator.backStack.lastOrNull() == ChatRoute
                    }
                    ready
                }
            }

        /** The Activity on screen now: the one a test rule launched, or one opened again since. */
        fun resumedActivity(): MainActivity {
            var found: MainActivity? = null
            val read = Runnable {
                found = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().firstOrNull()
            }
            if (Looper.myLooper() == Looper.getMainLooper()) read.run()
            else InstrumentationRegistry.getInstrumentation().runOnMainSync(read)
            return checkNotNull(found) { "No resumed MainActivity" }
        }

        fun await(what: String, timeoutMs: Long = 15_000, condition: () -> Boolean) {
            val deadline = SystemClock.uptimeMillis() + timeoutMs
            while (!condition()) {
                check(SystemClock.uptimeMillis() < deadline) { "Timed out waiting for: $what" }
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                SystemClock.sleep(20)
            }
        }
    }
}
