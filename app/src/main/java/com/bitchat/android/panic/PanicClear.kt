package com.bitchat.android.panic

import com.bitchat.android.ui.session.ConversationDirectory
import com.bitchat.android.cashu.CashuWallet
import android.app.Application
import android.content.Intent
import android.util.Log
import com.bitchat.android.board.MeshBoardTraffic
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.features.video.LiveVideoManager
import com.bitchat.android.features.voice.LiveVoiceManager
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.sync.GossipMessageArchive
import com.bitchat.android.ui.ChannelManager
import com.bitchat.android.ui.MediaSendingManager
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.notices.NoticeDraft
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.ChatSessionStartup
import com.bitchat.android.ui.session.GeohashSession
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.ui.session.MessageSender
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Fail-closed panic orchestrator.
 *
 * Ordering guarantees:
 * 1. Persist fsynced `PanicMarker` + `savedScreensStale` before any teardown so a kill, power-loss,
 *    or late thread write before process exit is caught by the clean relaunch.
 * 2. Stop admission (location, groups, remote media, Nostr relays, mesh data, bounded 250 ms
 *    conversation DB clear) **before** awaiting [blankFrame] so no late arrival can repaint the
 *    screen during the blanking window.
 * 3. Clear visible screen state and await [blankFrame] so the UI blanks immediately.
 * 4. Stop/dispose transports and run the first [SandboxWipe] pass under
 *    [SecureIdentityStateManager.excludingOtherThreads], plus system-side [PanicCleanup] bindings.
 * 5. Keep `PanicMarker.pending` on disk across the restart so [StartupWipe.finishPendingWipe]
 *    performs a second, thread-free verification wipe in the fresh process before clearing the
 *    marker and recording [PanicOutcome.COMPLETE].
 * 6. Always finish in `finally` by restarting into a fresh process via [ProcessRestarter].
 */
@ActivityRetainedScoped
class PanicClear internal constructor(
    private val markPending: () -> Boolean,
    private val markSavedScreensStale: () -> Unit,
    private val disableLocationAndConsent: suspend () -> Unit,
    private val releaseRelays: () -> Unit,
    private val stopAdmissionAndClearMemory: suspend () -> Unit,
    private val clearVisibleState: () -> Unit,
    private val blankFrame: suspend () -> Unit,
    private val clearSessionScope: () -> Unit = {},
    private val stopTransports: suspend () -> Unit,
    private val runSandboxWipe: () -> WipeResult,
    private val cleanups: Set<PanicCleanup>,
    private val recordOutcome: (PanicOutcome) -> Unit,
    private val restarter: ProcessRestarter,
    private val ioDispatcher: CoroutineDispatcher,
    panicScopeFactory: () -> CoroutineScope = {
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }
) {
    companion object {
        private const val TAG = "PanicClear"
        internal const val CONVERSATION_CLEAR_TIMEOUT_MS = 250L
        internal const val CASHU_SCRUB_TIMEOUT_MS = 2_000L
    }

    private val inProgress = AtomicBoolean(false)
    private val panicScope: CoroutineScope by lazy(panicScopeFactory)

    @Inject
    constructor(
        application: Application,
        locationChannelManager: Lazy<LocationChannelManager>,
        groupRuntime: GroupRuntime,
        bridgeRuntime: BridgeRuntime,
        mediaSendingManager: MediaSendingManager,
        remoteMediaService: RemoteMediaService,
        liveVoiceManager: LiveVoiceManager,
        liveVideoManager: LiveVideoManager,
        geohashSession: GeohashSession,
        meshAccess: MeshAccess,
        messageManager: MessageManager,
        channelManager: ChannelManager,
        privateChatManager: PrivateChatManager,
        messageSender: MessageSender,
        conversationDirectory: ConversationDirectory,
        chatSessionStartup: ChatSessionStartup,
        sessionScope: ChatSessionScope,
        cleanups: Set<@JvmSuppressWildcards PanicCleanup>,
        restarter: ProcessRestarter
    ) : this(
        markPending = { PanicMarker.markPending(application) },
        markSavedScreensStale = { PanicMarker.markSavedScreensStale(application) },
        disableLocationAndConsent = {
            runCatching { locationChannelManager.get().disableLocationServices() }
            runCatching { groupRuntime.suspendForPanic() }
            runCatching { bridgeRuntime.suspendForPanic() }
            runCatching { mediaSendingManager.clearPendingPrivateMediaConsent() }
            runCatching { remoteMediaService.cancelAll() }
            runCatching { liveVoiceManager.reset() }
            runCatching { liveVideoManager.reset() }
        },
        releaseRelays = {
            runCatching { geohashSession.panicReleaseRelays() }
        },
        stopAdmissionAndClearMemory = {
            chatSessionStartup.resetIdentityCache()
            runCatching { meshAccess.unified.clearAllInternalData() }
            runCatching { MeshServiceHolder.clearForPanic() }
            runCatching { MeshBoardTraffic.store?.wipe() }
            // Bounded wait: a wedged archive or SQLite worker cannot stall panic; SandboxWipe deletes the files.
            withTimeoutOrNull(CONVERSATION_CLEAR_TIMEOUT_MS) {
                runCatching { MeshServiceHolder.awaitArchiveIdle() }
            }
            withTimeoutOrNull(CONVERSATION_CLEAR_TIMEOUT_MS) {
                runCatching { AppStateStore.panicClearPrivateConversations() }
            }
        },
        clearVisibleState = {
            AppStateStore.clear()
            messageManager.clearAllMessages()
            channelManager.clearAllChannels()
            privateChatManager.clearAllPrivateChats()
            messageSender.clearForPanic()
            conversationDirectory.clearDeletionNotice()
            NoticeDraft.current.clear()
        },
        blankFrame = {
            // Yield one main-thread turn so Compose commits the cleared screen before disk teardown.
            kotlinx.coroutines.yield()
        },
        clearSessionScope = {
            // Cancel retained session coroutines and ProcessLifecycleOwner observers on the main
            // thread before clearing MeshServiceHolder so no late collector can recreate
            // BluetoothMeshService or EncryptedSharedPreferences during/after SandboxWipe.
            runCatching { sessionScope.clear() }
        },
        stopTransports = {
            // Stop START_STICKY MeshForegroundService so AMS does not resurrect the process after
            // a backgrounded panic wipe.
            runCatching {
                application.stopService(Intent(application, MeshForegroundService::class.java))
            }
            runCatching { meshAccess.unified.clearAllInternalData() }
            runCatching { MeshServiceHolder.clearForPanic() }
            runCatching { MeshBoardTraffic.store?.wipe() }
            runCatching { MeshServiceHolder.awaitArchiveIdle() }
            runCatching { GossipMessageArchive.wipeDefault(application) }
            runCatching { WifiAwareController.stopForPanic() }
            runCatching { SpamFilter.shared.reset() }
            runCatching { MessageRouter.panicClear(application) }
            runCatching { groupRuntime.wipe() }
            runCatching { bridgeRuntime.wipe() }
            // The ecash outlives the panic; the traces of its use do not. Bounded: a wallet busy with
            // its mint cannot stall the wipe, and the marker makes the scrub run before its next use.
            CashuWallet.markScrub(application)
            withTimeoutOrNull(CASHU_SCRUB_TIMEOUT_MS) { runCatching { CashuWallet.scrub(application) } }
        },
        runSandboxWipe = {
            SecureIdentityStateManager.excludingOtherThreads {
                SandboxWipe.wipe(application)
            }
        },
        cleanups = cleanups,
        recordOutcome = { outcome -> PanicOutcome.record(application, outcome) },
        restarter = restarter,
        ioDispatcher = Dispatchers.IO
    )

    /**
     * Launches the panic wipe on a dedicated scope decoupled from Activity/ViewModel teardown so
     * cancelling a UI scope cannot abort an in-flight wipe.
     */
    fun launch(): Job = panicScope.launch {
        execute()
    }

    suspend fun execute() {
        if (!inProgress.compareAndSet(false, true)) return
        Log.w(TAG, "🚨 PANIC MODE ACTIVATED - Fail-closed sandbox wipe starting")
        withContext(NonCancellable) {
            try {
                // Step 0: Durable fsynced markers first so an interrupted wipe or any write before
                // process exit is caught and wiped cleanly on relaunch.
                var pendingMarked = markPending()
                markSavedScreensStale()

                // Step 1: Disable location & cancel in-flight sends/group/voice traffic.
                disableLocationAndConsent()

                // Step 2: Release relays and stop admission BEFORE the blank frame.
                releaseRelays()
                stopAdmissionAndClearMemory()

                // Step 3: Clear visible screen state and let the UI paint blank.
                clearVisibleState()
                blankFrame()

                // Step 3b: Cancel retained session scope on the main thread (ProcessLifecycleOwner
                // observer removal requires main-thread confinement).
                clearSessionScope()

                // Step 4-5: Stop transports, run Pass 1 sandbox wipe under exclusive lock, and run
                // OS cleanups. Leave PanicMarker.pending intact so StartupWipe performs Pass 2 in
                // the clean restarted process with zero live app threads before confirming COMPLETE.
                val firstPassConfirmed = withContext(ioDispatcher) {
                    stopTransports()
                    val wipeResult = runCatching { runSandboxWipe() }.getOrElse { e ->
                        Log.e(TAG, "SandboxWipe threw: ${e.javaClass.simpleName}")
                        WipeResult(confirmed = false, keystoreCleared = false)
                    }
                    // If disk was full before wipe, retry persisting panic_pending now that space
                    // has been freed so StartupWipe still runs Pass 2 on relaunch.
                    if (!pendingMarked) {
                        pendingMarked = markPending()
                    }
                    val cleanupsConfirmed = StartupWipe.replayCleanups(cleanups)
                    val ok = pendingMarked && wipeResult.confirmed && cleanupsConfirmed
                    if (!ok) {
                        recordOutcome(PanicOutcome.INCOMPLETE)
                    }
                    ok
                }

                if (!firstPassConfirmed) {
                    Log.e(TAG, "🚨 PANIC WIPE PASS 1 INCOMPLETE - deferring confirmation to StartupWipe")
                }
            } finally {
                // Always terminate/restart into a fresh process so zero in-memory state survives
                // and StartupWipe runs Pass 2 with zero competing threads.
                restarter.restart(reopenOnlyIfInFront = true)
            }
        }
    }
}
