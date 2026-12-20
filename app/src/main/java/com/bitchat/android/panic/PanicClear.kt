package com.bitchat.android.panic

import android.app.Application
import android.util.Log
import com.bitchat.android.bridge.BridgeRuntime
import com.bitchat.android.features.media.remote.RemoteMediaService
import com.bitchat.android.geohash.LocationChannelManager
import com.bitchat.android.groups.GroupRuntime
import com.bitchat.android.identity.SecureIdentityStateManager
import com.bitchat.android.service.MeshServiceHolder
import com.bitchat.android.services.AppStateStore
import com.bitchat.android.services.MessageRouter
import com.bitchat.android.spam.SpamFilter
import com.bitchat.android.sync.GossipMessageArchive
import com.bitchat.android.ui.ChannelManager
import com.bitchat.android.ui.MediaSendingManager
import com.bitchat.android.ui.MessageManager
import com.bitchat.android.ui.PrivateChatManager
import com.bitchat.android.ui.session.ChatSessionScope
import com.bitchat.android.ui.session.ChatSessionStartup
import com.bitchat.android.ui.session.GeohashSession
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.ui.session.MessageSender
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import dagger.hilt.android.scopes.ActivityRetainedScoped
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject

/**
 * Fail-closed panic orchestrator.
 *
 * Ordering guarantees:
 * 1. Persist `PanicMarker` + `savedScreensStale` before any teardown so a kill/power-loss resumes
 *    wiping cleanly on next startup.
 * 2. Stop admission (location, groups, remote media, Nostr relays, mesh data, bounded 250 ms
 *    conversation DB clear) **before** awaiting [blankFrame] so no late arrival can repaint the
 *    screen during the blanking window.
 * 3. Clear visible screen state and await [blankFrame] so the UI blanks immediately.
 * 4. Stop/dispose transports and run [SandboxWipe] under
 *    [SecureIdentityStateManager.excludingOtherThreads].
 * 5. Run all system-side [PanicCleanup] bindings, record [PanicOutcome], and clear `PanicMarker`
 *    only when [SandboxWipe] confirmed zero leftovers.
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
    private val stopTransports: suspend () -> Unit,
    private val runSandboxWipe: () -> WipeResult,
    private val cleanups: Set<PanicCleanup>,
    private val clearPendingMarker: () -> Boolean,
    private val recordOutcome: (PanicOutcome) -> Unit,
    private val restarter: ProcessRestarter,
    private val ioDispatcher: CoroutineDispatcher
) {
    companion object {
        private const val TAG = "PanicClear"
        internal const val CONVERSATION_CLEAR_TIMEOUT_MS = 250L
    }

    private val inProgress = AtomicBoolean(false)

    @Inject
    constructor(
        application: Application,
        locationChannelManager: Lazy<LocationChannelManager>,
        groupRuntime: GroupRuntime,
        bridgeRuntime: BridgeRuntime,
        mediaSendingManager: MediaSendingManager,
        remoteMediaService: RemoteMediaService,
        geohashSession: GeohashSession,
        meshAccess: MeshAccess,
        messageManager: MessageManager,
        channelManager: ChannelManager,
        privateChatManager: PrivateChatManager,
        messageSender: MessageSender,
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
            runCatching { bridgeRuntime.wipe() }
            runCatching { mediaSendingManager.clearPendingPrivateMediaConsent() }
            runCatching { remoteMediaService.cancelAll() }
        },
        releaseRelays = {
            runCatching { geohashSession.panicReleaseRelays() }
        },
        stopAdmissionAndClearMemory = {
            chatSessionStartup.resetIdentityCache()
            runCatching { meshAccess.unified.clearAllInternalData() }
            // Bounded wait: a wedged SQLite worker cannot stall panic; SandboxWipe deletes the DB file.
            withTimeoutOrNull(CONVERSATION_CLEAR_TIMEOUT_MS) {
                runCatching { AppStateStore.panicClearPrivateConversations() }
            }
        },
        clearVisibleState = {
            AppStateStore.clear()
            messageManager.clearAllMessages()
            channelManager.clearAllChannels()
            privateChatManager.clearAllPrivateChats()
            messageSender.clearAllReplies()
        },
        blankFrame = {
            // Yield one main-thread turn so Compose commits the cleared screen before disk teardown.
            kotlinx.coroutines.yield()
        },
        stopTransports = {
            // Cancel retained session coroutines (ConversationDirectory, PrivateChatSession, etc.)
            // before clearing MeshServiceHolder so no late collector can recreate BluetoothMeshService
            // or EncryptedSharedPreferences in the dying process during/after SandboxWipe.
            runCatching { sessionScope.clear() }
            runCatching { meshAccess.unified.stopServices() }
            runCatching { MeshServiceHolder.clear() }
            runCatching { MeshServiceHolder.awaitArchiveIdle() }
            runCatching { GossipMessageArchive.wipeDefault(application) }
            runCatching { WifiAwareController.stop() }
            runCatching { SpamFilter.shared.reset() }
            runCatching { MessageRouter.panicClear(application) }
            runCatching { groupRuntime.wipe() }
        },
        runSandboxWipe = {
            SecureIdentityStateManager.excludingOtherThreads {
                SandboxWipe.wipe(application)
            }
        },
        cleanups = cleanups,
        clearPendingMarker = { PanicMarker.clearPending(application) },
        recordOutcome = { outcome -> PanicOutcome.record(application, outcome) },
        restarter = restarter,
        ioDispatcher = Dispatchers.IO
    )

    suspend fun execute() {
        if (!inProgress.compareAndSet(false, true)) return
        Log.w(TAG, "🚨 PANIC MODE ACTIVATED - Fail-closed sandbox wipe starting")
        try {
            // Step 0: Durable markers first so an interrupted wipe resumes on next launch.
            markPending()
            markSavedScreensStale()

            // Step 1: Disable location & cancel in-flight sends/group traffic.
            disableLocationAndConsent()

            // Step 2: Release relays and stop admission BEFORE the blank frame.
            releaseRelays()
            stopAdmissionAndClearMemory()

            // Step 3: Clear visible screen state and let the UI paint blank.
            clearVisibleState()
            blankFrame()

            // Step 4-6: Stop transports, wipe sandbox under exclusive lock, run OS cleanups.
            val wipeConfirmed = withContext(ioDispatcher) {
                stopTransports()
                val wipeResult = runCatching { runSandboxWipe() }.getOrElse { e ->
                    Log.e(TAG, "SandboxWipe threw: ${e.javaClass.simpleName}")
                    WipeResult(confirmed = false, keystoreCleared = false)
                }
                val cleanupsConfirmed = StartupWipe.replayCleanups(cleanups)
                val markerCleared = if (wipeResult.confirmed) clearPendingMarker() else false
                val allConfirmed = wipeResult.confirmed && cleanupsConfirmed && markerCleared
                recordOutcome(if (allConfirmed) PanicOutcome.COMPLETE else PanicOutcome.INCOMPLETE)
                allConfirmed
            }

            if (!wipeConfirmed) {
                Log.e(TAG, "🚨 PANIC WIPE INCOMPLETE - recorded incomplete outcome")
            }
        } finally {
            // Always terminate/restart into a fresh process so zero in-memory state survives.
            restarter.restart(reopenOnlyIfInFront = true)
        }
    }
}
