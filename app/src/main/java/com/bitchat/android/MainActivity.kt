package com.bitchat.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.core.ui.OrientationAwareActivity
import com.bitchat.android.navigation.ActivityVisibility
import com.bitchat.android.navigation.AppDestinations
import com.bitchat.android.navigation.AppNavigation
import com.bitchat.android.navigation.ChatRoute
import com.bitchat.android.navigation.ConversationPages
import com.bitchat.android.navigation.LaunchIntentHandler
import com.bitchat.android.navigation.LaunchIntentPolicy
import com.bitchat.android.navigation.connectTo
import com.bitchat.android.navigation.disconnectFrom
import com.bitchat.android.navigation.rootRouteFor
import com.bitchat.android.onboarding.AccessPromptsViewModel
import com.bitchat.android.onboarding.AppPhase
import com.bitchat.android.onboarding.WipeRecovery
import com.bitchat.android.panic.PanicCleanup
import com.bitchat.android.panic.PanicOutcome
import com.bitchat.android.panic.ProcessRestarter
import com.bitchat.android.panic.StartupWipe
import com.bitchat.android.service.AppShutdownCoordinator
import com.bitchat.android.service.ForegroundServiceStartRetry
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.service.notifications.NotificationFocusState
import com.bitchat.android.ui.chat.ChatViewModel
import com.bitchat.android.ui.notices.NoticesViewModel
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.util.AppConstants
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@AndroidEntryPoint
class MainActivity : OrientationAwareActivity() {

    // All @Inject fields MUST remain dagger.Lazy so Hilt's super.onCreate() injection never
    // opens identity storage, encrypted preferences, or transports before StartupWipe confirms
    // that no incomplete panic wipe requires fail-closed recovery.
    @Inject lateinit var shutdownCoordinator: Lazy<AppShutdownCoordinator>
    @Inject lateinit var processRestarter: Lazy<ProcessRestarter>
    @Inject lateinit var panicCleanups: Lazy<Set<@JvmSuppressWildcards PanicCleanup>>
    @Inject lateinit var sessionProvider: Lazy<MainActivitySession>

    private var session: MainActivitySession? = null
    private var launchIntents: LaunchIntentHandler? = null
    private val visibility = ActivityVisibility()

    // Passed on as they are: each is created by the first screen that needs it.
    private val chatViewModel = viewModels<ChatViewModel>()
    private val accessPrompts = viewModels<AccessPromptsViewModel>()
    private val noticesViewModel = viewModels<NoticesViewModel>()

    private val foregroundServiceStartRetry by lazy {
        ForegroundServiceStartRetry(lifecycle) {
            MeshForegroundService.start(applicationContext)
        }
    }

    private val forceFinishReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action == AppConstants.UI.ACTION_FORCE_FINISH) {
                Log.i(TAG, "Received force finish broadcast, closing UI")
                finishAffinity()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }
        registerForceFinishReceiver()

        if (intent.getBooleanExtra("ACTION_QUIT_APP", false)) {
            Log.d(TAG, "Quit request received in onCreate, finishing activity")
            finish()
            return
        }

        // Nothing injected may be resolved before this: see the fields above.
        if (StartupWipe.isIncompleteOnLaunch) {
            showWipeRecovery()
            return
        }

        if (shutdownCoordinator.get().reopenAfterShutdown()) {
            // Keep a minimal foreground Activity window alive while AppShutdownCoordinator finishes
            // flushing conversations and launches ProcessRestartActivity so Android 10+ BAL does
            // not block the restart; ProcessRestartActivity terminates this PID immediately.
            showEmptyWindow()
            return
        }

        startSession(savedInstanceState)
    }

    private fun registerForceFinishReceiver() {
        val filter = IntentFilter(AppConstants.UI.ACTION_FORCE_FINISH)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(
                forceFinishReceiver,
                filter,
                AppConstants.UI.PERMISSION_FORCE_FINISH,
                null,
                Context.RECEIVER_NOT_EXPORTED
            )
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(
                forceFinishReceiver,
                filter,
                AppConstants.UI.PERMISSION_FORCE_FINISH,
                null
            )
        }
    }

    private fun showWipeRecovery() {
        enableEdgeToEdge()
        setContent {
            BitchatTheme {
                WipeRecovery(onRetryWipe = ::retryWipe)
            }
        }
    }

    private fun retryWipe() {
        lifecycleScope.launch(Dispatchers.IO) {
            val result = StartupWipe.finishPendingWipe(applicationContext)
            if (result.markerClear) {
                val cleanupsConfirmed = StartupWipe.replayCleanups(panicCleanups.get())
                if (!cleanupsConfirmed) {
                    PanicOutcome.record(applicationContext, PanicOutcome.INCOMPLETE)
                }
            }
            processRestarter.get().restart(reopenOnlyIfInFront = false)
        }
    }

    private fun showEmptyWindow() {
        enableEdgeToEdge()
        setContent {
            BitchatTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {}
            }
        }
    }

    /** Opens the session, whose keys and transports only a launch that got this far may touch. */
    private fun startSession(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        lifecycle.addObserver(foregroundServiceStartRetry)

        val activeSession = sessionProvider.get()
        session = activeSession

        val staleSavedScreens = StartupWipe.takeStaleSavedScreens(this)
        val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        activeSession.launchIntentState.onCreateIntent(
            intent = intent,
            hasSavedInstanceState = savedInstanceState != null,
            launchedFromHistory = launchedFromHistory,
            staleSavedScreens = staleSavedScreens
        )

        foregroundServiceStartRetry.requestStart()
        activeSession.startupGate.setForegroundServiceRequester(foregroundServiceStartRetry::requestStart)
        activeSession.startupGate.startIfNeeded()

        restoreBackStack(activeSession, if (staleSavedScreens) null else savedInstanceState)
        activeSession.privateChatSession.connectTo(activeSession.navigator, ::runOnUiThread)
        showApp(activeSession)
        followRadios(activeSession)
        attachToWifiAwareMesh(activeSession)
    }

    private fun restoreBackStack(session: MainActivitySession, savedInstanceState: Bundle?) {
        val navigator = session.navigator
        val initialRoot = rootRouteFor(session.startupGate.phase.value, session.welcomeHistory.isDue.value)
        if (navigator.backStack.isEmpty()) {
            val savedStack = savedInstanceState?.getStringArrayList(KEY_NAV_BACK_STACK)
            if (!navigator.restore(savedStack)) {
                navigator.initializeIfEmpty(initialRoot)
            }
        }
        if (navigator.root != initialRoot) {
            navigator.switchRoot(initialRoot)
        }
    }

    private fun showApp(session: MainActivitySession) {
        val pages = ConversationPages(session.navigator, chatViewModel) { isChangingConfigurations }
        val launchIntents = LaunchIntentHandler(
            state = session.launchIntentState,
            navigator = session.navigator,
            pages = pages,
            notificationManager = session.notificationManager,
            chatViewModel = chatViewModel
        )
        this.launchIntents = launchIntents
        val destinations = AppDestinations(session, pages, chatViewModel, accessPrompts, noticesViewModel)
        setContent {
            BitchatTheme {
                AppNavigation(
                    session = session,
                    chatViewModel = chatViewModel.value,
                    destinations = destinations,
                    launchIntents = launchIntents,
                    visibility = visibility,
                    onExit = { moveTaskToBack(true) }
                )
            }
        }
    }

    private fun followRadios(session: MainActivitySession) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                session.readiness.radioChanges().collect { session.startupGate.onRadiosChanged() }
            }
        }
    }

    /** Wi-Fi Aware joins the mesh after it starts, which can be while the app is open. */
    private fun attachToWifiAwareMesh(session: MainActivitySession) {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WifiAwareController.running.collect { running ->
                    if (running && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        session.meshAccess.unified.delegate = session.chatMeshDelegate
                    }
                }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val navigator = session?.navigator ?: return
        if (navigator.backStack.isNotEmpty()) {
            outState.putStringArrayList(KEY_NAV_BACK_STACK, navigator.snapshot())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        if (intent.getBooleanExtra("ACTION_QUIT_APP", false)) {
            Log.d(TAG, "Quit request received, finishing activity")
            finish()
            return
        }

        if (StartupWipe.isIncompleteOnLaunch) return

        if (shutdownCoordinator.get().reopenAfterShutdown()) {
            // Keep the existing foreground Activity window alive so Android 10+ BAL allows
            // AppShutdownCoordinator to launch ProcessRestartActivity once flush completes.
            return
        }

        val activeSession = session ?: return
        val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (launchedFromHistory) return
        activeSession.launchIntentState.onNewIntent(intent, launchedFromHistory = false)
        // Otherwise it stays pending until the root effect can deliver it.
        // The root must have switched to chat too: right after the welcome it follows a frame later.
        val canDeliver = LaunchIntentPolicy.canDeliver(
            activeSession.startupGate.phase.value,
            activeSession.welcomeHistory.isDue.value
        ) && activeSession.navigator.root == ChatRoute
        if (canDeliver) {
            launchIntents?.deliverPending()
        }
    }

    override fun onStart() {
        super.onStart()
        if (StartupWipe.isIncompleteOnLaunch) return
        visibility.onStart()
        NotificationFocusState.onActivityStarted(visibility.owner)
        val activeSession = session ?: return
        activeSession.notificationManager.setAppBackgroundState(false)
    }

    override fun onStop() {
        if (!StartupWipe.isIncompleteOnLaunch) {
            visibility.onStop()
            NotificationFocusState.onActivityStopped(visibility.owner)
            session?.let { activeSession ->
                activeSession.notificationManager.setAppBackgroundState(true)
                activeSession.privateChatSession.clearVisibleConversation(visibility.owner)
            }
        }
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        if (StartupWipe.isIncompleteOnLaunch) return
        val activeSession = session ?: return
        activeSession.startupGate.onResumed()
        if (activeSession.startupGate.phase.value == AppPhase.READY) {
            try {
                activeSession.meshAccess.unified.delegate = activeSession.chatMeshDelegate
            } catch (_: Exception) { }
        }
    }

    override fun onPause() {
        super.onPause()
        if (StartupWipe.isIncompleteOnLaunch) return
        val activeSession = session ?: return
        activeSession.startupGate.onPaused()
        try {
            activeSession.meshAccess.unified.delegate = null
        } catch (_: Exception) { }
    }

    override fun onDestroy() {
        NotificationFocusState.onActivityStopped(visibility.owner)
        session?.let { activeSession ->
            activeSession.privateChatSession.clearVisibleConversation(visibility.owner)
            activeSession.notificationManager.setPlaceFeedVisible(false)
            activeSession.privateChatSession.disconnectFrom(activeSession.navigator)
            activeSession.startupGate.setForegroundServiceRequester(null)
        }
        session = null
        launchIntents = null
        try {
            unregisterReceiver(forceFinishReceiver)
        } catch (_: Exception) { }
        super.onDestroy()
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_NAV_BACK_STACK = "nav_back_stack"
    }
}
