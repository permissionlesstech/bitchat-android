package com.bitchat.android.ui

import android.content.Context
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.bitchat.android.di.CurrentSession
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.identity.scope.CurrentIdentity
import com.bitchat.android.identity.scope.IdentityHolder
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicMarker
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.SandboxWipeRunner
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.services.AppStateStore
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.android.scopes.ActivityRetainedScoped
import java.util.Optional
import javax.inject.Inject
import javax.inject.Provider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/**
 * The emergency wipe behind the triple tap. It marks the wipe as pending, stops admission, blanks
 * the screen, ends the session and the identity, wipes the sandbox by location, undoes what the
 * app left outside it, and restarts the process.
 *
 * Every panic ends its process. A process that stayed alive would keep threads that cannot be
 * stopped in the middle of their work, process-wide objects and the old identity's bytes in
 * memory; a dead one keeps none of them. So no identity is built here once the panic has started,
 * and the marker is never cleared here: the next process wipes the sandbox again before anything
 * reads storage ([StartupWipe]), which removes whatever a thread of this process wrote after the
 * wipe here, and only then clears the marker and builds the new identity.
 *
 * The sandbox is still wiped here first, because the restart may never happen: the person may
 * have left the app, the system may refuse the relaunch, the device may be taken.
 *
 * The order of the steps is the contract: the marker is set first, admission stops before storage
 * is wiped, the screen is blank before the slow steps, and the restart is asked for last, whatever
 * the steps before it did. The next process tells the person how the panic ended ([PanicOutcome]).
 *
 * Runs on [PanicRunner], so ending the session or leaving the app cannot stop it, and on the main
 * thread like the cleanups it triggers.
 */
@ActivityRetainedScoped
class PanicClear @Inject constructor(
    @ApplicationContext private val context: Context,
    private val runner: PanicRunner,
    private val identityHolder: IdentityHolder,
    private val sessionHolder: ChatSessionHolder,
    private val blankFrame: BlankFrame,
    private val marker: PanicMarker,
    private val outcome: PanicOutcome,
    private val sandboxWipe: SandboxWipeRunner,
    private val cleanups: Set<@JvmSuppressWildcards PanicCleanup>,
    private val restarter: ProcessRestarter,
    @CurrentSession private val sessionMeshProvider: Provider<ChatSessionMesh>,
    @CurrentSession private val messageManagerProvider: Provider<MessageManager>,
    @CurrentSession private val channelManagerProvider: Provider<ChannelManager>,
    @CurrentSession private val privateChatManagerProvider: Provider<PrivateChatManager>,
    @CurrentSession private val mediaSendingManagerProvider: Provider<MediaSendingManager>,
    @CurrentSession private val geohashSessionProvider: Provider<GeohashSession>,
    @CurrentIdentity private val locationChannelManagerProvider: Provider<LocationChannelManager>,
    @CurrentIdentity private val appStateStoreProvider: Provider<AppStateStore>,
    @CurrentIdentity private val groupRuntimeProvider: Provider<GroupRuntime>,
    private val stageListener: Optional<PanicStageListener>,
) {

    private companion object {
        const val TAG = "PanicClear"
    }

    /**
     * How long a panic waits for the conversation store's writer; the bound of the blank frame. A
     * device test that reopens the app in the middle of a panic lengthens it to hold the panic there.
     */
    @VisibleForTesting
    var conversationWipeMaxWaitMs = 250L

    /** The current identity's store. */
    @get:VisibleForTesting
    val appStateStore: AppStateStore get() = appStateStoreProvider.get()

    @get:VisibleForTesting
    val inProgress: Boolean get() = runner.isRunning

    /** For timing in debug builds only: release binds no listener. */
    private fun reached(stage: String) {
        if (stageListener.isPresent) stageListener.get().reached(stage)
    }

    /** The objects of the identity and session being wiped, read once so every stage acts on them. */
    private inner class Old {
        /** An object that cannot be read is logged here. The stages that need it then fail, the rest run. */
        private fun <T> read(provider: Provider<T>): Lazy<T> = lazy { provider.get() }.also {
            try {
                it.value
            } catch (e: Exception) {
                Log.e(TAG, "Could not read an object to wipe: ${e.javaClass.simpleName}")
            }
        }

        private val sessionMesh by read(sessionMeshProvider)
        val mesh by lazy { sessionMesh.unified }
        val messageManager by read(messageManagerProvider)
        val channelManager by read(channelManagerProvider)
        val privateChatManager by read(privateChatManagerProvider)
        val mediaSendingManager by read(mediaSendingManagerProvider)
        val geohashSession by read(geohashSessionProvider)
        val locationChannelManager by read(locationChannelManagerProvider)
        val appStateStore by read(appStateStoreProvider)
        val groupRuntime by read(groupRuntimeProvider)
    }

    /**
     * Wipes everything and restarts the process. Ignored while one runs, whoever started it. The
     * restart is asked for even when a step before it threw: the marker is then still set, and the
     * next process wipes.
     */
    fun run() {
        runner.runOnce {
            reached("started")
            try {
                wipe()
            } finally {
                reached("restart requested")
                // Someone who left the app during the panic does not get it back in front of them.
                restarter.restart(reopenOnlyIfInFront = true)
            }
        }
    }

    private suspend fun wipe() {
        // 0. Before anything else, so a process death from here on finishes the wipe at the next
        // launch, and so nothing builds an identity in this process again.
        val markerSet = setMarker()
        reached("marker set")
        val old = Old()
        identityHolder.beginEnding()
        reached("old objects read")
        Log.w(TAG, "Panic started")

        /** One stage; if it throws, it is logged and the panic goes on to the wipe and the restart. */
        fun stage(name: String, block: () -> Unit) {
            try {
                block()
            } catch (e: Exception) {
                Log.e(TAG, "Stage failed: $name: ${e.javaClass.simpleName}")
            }
        }

        // 1. Location off, and a pending one-shot media downgrade is dropped.
        stage("location") { old.locationChannelManager.disableLocationServices() }
        stage("media consent") { old.mediaSendingManager.clearPendingPrivateMediaConsent() }
        reached("location off")

        // 2. Stop admission before storage is wiped. Sends first: nothing still mining goes out during
        // the wipe. The store's gate also rejects any transport callback already in flight, and that
        // store's gate is never opened again.
        // Group traffic already in flight is refused before its keys are wiped.
        stage("groups") { old.groupRuntime.suspendForPanic() }
        stage("geohash sends") { old.geohashSession.cancelSendsInFlight() }
        reached("geohash sends cancelled")
        stage("mesh data") { old.mesh.clearAllInternalData() }
        reached("mesh data cleared")
        // On a job of its own, so the wait can be given up. The store erases on its one writer
        // thread and a call into it returns only when that thread answers; a writer that is stuck
        // must not keep the screen from blanking. The sandbox wipe deletes that database anyway.
        val conversationWipe = CoroutineScope(Dispatchers.Unconfined).async {
            old.appStateStore.panicClearPrivateConversations()
        }
        try {
            when (withTimeoutOrNull(conversationWipeMaxWaitMs) { conversationWipe.await() }) {
                true -> Unit
                false -> Log.e(TAG, "The conversation wipe did not confirm")
                null -> {
                    conversationWipe.cancel()
                    Log.e(TAG, "The conversation wipe did not answer in time")
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "The conversation wipe threw: ${e.javaClass.simpleName}")
        }
        reached("admission stopped")

        // 3. Blank the screen at once. The steps that follow are slow, and someone under duress must
        // not see messages during them.
        stage("store") { old.appStateStore.clear() }
        stage("messages") { old.messageManager.clearAllMessages() }
        stage("channels") { old.channelManager.clearAllChannels() }
        stage("private chats") { old.privateChatManager.clearAllPrivateChats() }
        reached("screen state cleared")
        try {
            blankFrame.await()
        } catch (e: Exception) {
            Log.e(TAG, "Could not blank the frame: ${e.javaClass.simpleName}")
        }
        reached("frame blanked")
        // The subscriptions on the process-wide relay manager, so no relay hears from this
        // identity in the time the process has left.
        stage("geohash relays") { old.geohashSession.panicReleaseRelays() }
        reached("relays released")

        // 4. The mesh stops and reports to nobody before its identity ends.
        stage("mesh") {
            old.mesh.delegate = null
            old.mesh.stopServices()
        }
        reached("mesh stopped")
        stage("session") { sessionHolder.end() }
        reached("session ended")

        // 5. End the identity and wipe the sandbox while none exists. Work of the ended identity and
        // session can still be finishing on other threads; it is kept out of the identity's
        // encrypted storage while the wipe runs. What it writes afterwards the next process wipes.
        var wipeRan = false
        try {
            val failedCleanups = SecureIdentityStateManager.excludingOtherThreads {
                reached("storage lock taken")
                identityHolder.end {
                    reached("identity ended")
                    wipeRan = true
                    wipeSandbox()
                    reached("sandbox wiped")
                }
            }
            reached("storage lock released")
            if (failedCleanups.isNotEmpty()) Log.e(TAG, "Teardown cleanups failed: $failedCleanups")
        } catch (e: Exception) {
            Log.e(TAG, "Ending the identity failed: ${e.javaClass.simpleName}")
        }
        // The identity could not be ended under the lock. The data still has to leave the disk.
        if (!wipeRan) wipeSandbox()

        // 6. What the app left outside its sandbox. The next process runs these again, but it may
        // start in the background, where the system lets it reach less, so a failure here is kept
        // for it to report.
        var undone = true
        for (cleanup in cleanups) {
            val confirmed = try {
                cleanup.run()
            } catch (e: Exception) {
                Log.e(TAG, "System-side cleanup threw: ${cleanup.name}: ${e.javaClass.simpleName}")
                false
            }
            if (!confirmed) {
                Log.e(TAG, "System-side cleanup failed: ${cleanup.name}")
                undone = false
            }
        }
        if (!undone) {
            try {
                outcome.markUnconfirmed()
            } catch (e: Exception) {
                Log.e(TAG, "Could not record the failed cleanup: ${e.javaClass.simpleName}")
            }
        }
        reached("system-side cleanups")

        // 7. A marker that could not be written at the start gets one more try: without it the
        // next process neither wipes again nor says how the panic ended.
        if (!markerSet) setMarker()
    }

    /**
     * Writes the panic marker, and the mark that the system may hold screens saved before the wipe,
     * which the next Activity created takes. False when the marker could not be written.
     */
    private fun setMarker(): Boolean {
        val set = try {
            marker.set()
            true
        } catch (e: Exception) {
            Log.e(TAG, "Could not write the panic marker: ${e.javaClass.simpleName}")
            false
        }
        try {
            PanicMarker.savedScreensStale(context).set()
        } catch (e: Exception) {
            Log.e(TAG, "Could not mark the saved screens stale: ${e.javaClass.simpleName}")
        }
        return set
    }

    /**
     * Runs the sandbox wipe. It leaves the marker alone whatever the result: the next process
     * wipes again and is the one that clears it. It must not read the identity: the holder's lock
     * is reentrant, so the read would run in the middle of the wipe.
     */
    private fun wipeSandbox() {
        val result = try {
            sandboxWipe.run()
        } catch (e: Exception) {
            Log.e(TAG, "The sandbox wipe threw: ${e.javaClass.simpleName}")
            return
        }
        if (result.confirmed) {
            Log.w(TAG, "Sandbox wiped")
        } else {
            // Counts only: the paths themselves are what the wipe was meant to remove.
            Log.e(TAG, "Sandbox wipe left ${result.leftovers.size} paths and ${result.aliasesLeft} keys")
        }
    }
}
