package com.bitchat.android

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.bitchat.android.geohash.ChannelID
import com.bitchat.android.geohash.GeohashChannel
import com.bitchat.android.geohash.GeohashChannelLevel
import com.bitchat.android.onboarding.AppPhase
import com.bitchat.android.onboarding.AppStartupGate
import com.bitchat.android.onboarding.OnboardingRouteContent
import com.bitchat.android.onboarding.ReadinessSource
import com.bitchat.android.service.AppShutdownCoordinator
import com.bitchat.android.service.ForegroundServiceStartRetry
import com.bitchat.android.service.MeshForegroundService
import com.bitchat.android.services.VerificationService
import com.bitchat.android.ui.ChatScreen
import com.bitchat.android.ui.ChatViewModel
import com.bitchat.android.ui.NotificationManager
import com.bitchat.android.ui.OrientationAwareActivity
import com.bitchat.android.ui.session.ChatMeshDelegate
import com.bitchat.android.ui.session.MeshAccess
import com.bitchat.android.ui.theme.BitchatTheme
import com.bitchat.android.util.AppConstants
import com.bitchat.android.wifiaware.WifiAwareController
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : OrientationAwareActivity() {

    @Inject lateinit var shutdownCoordinator: AppShutdownCoordinator
    @Inject lateinit var chatMeshDelegate: ChatMeshDelegate
    @Inject lateinit var meshAccess: MeshAccess
    @Inject lateinit var startupGate: AppStartupGate
    @Inject lateinit var readiness: ReadinessSource

    private val chatViewModel: ChatViewModel by viewModels()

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
        lifecycle.addObserver(foregroundServiceStartRetry)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setRecentsScreenshotEnabled(false)
        }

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

        if (intent.getBooleanExtra("ACTION_QUIT_APP", false)) {
            Log.d(TAG, "Quit request received in onCreate, finishing activity")
            finish()
            return
        }

        if (shutdownCoordinator.reopenAfterShutdown()) {
            finish()
            return
        }

        enableEdgeToEdge()

        foregroundServiceStartRetry.requestStart()
        startupGate.setForegroundServiceRequester(foregroundServiceStartRetry::requestStart)
        startupGate.startIfNeeded()

        setContent {
            BitchatTheme {
                val phase by startupGate.phase.collectAsState()

                LaunchedEffect(phase) {
                    if (phase == AppPhase.READY && startupGate.takeInitCompleted()) {
                        handleNotificationIntent(intent)
                        handleVerificationIntent(intent)
                    }
                }

                Scaffold(
                    modifier = Modifier.fillMaxSize(),
                    containerColor = MaterialTheme.colorScheme.background
                ) { innerPadding ->
                    when (phase) {
                        AppPhase.ONBOARDING,
                        AppPhase.INIT_FAILED -> {
                            OnboardingRouteContent(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            )
                        }
                        AppPhase.CHECKING,
                        AppPhase.INITIALIZING,
                        AppPhase.READY -> {
                            BackHandler(enabled = true) {
                                if (!chatViewModel.handleBackPressed()) {
                                    moveTaskToBack(true)
                                }
                            }
                            ChatScreen(viewModel = chatViewModel)
                        }
                    }
                }
            }
        }

        // Observe Bluetooth / Location broadcasts while UI is started so disabling a radio
        // during chat transitions cleanly back to onboarding.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                readiness.observeSystemEvents().collect(startupGate::onSystemEvent)
            }
        }

        // Keep the unified mesh delegate attached when Wi-Fi Aware starts after the UI.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WifiAwareController.running.collect { running ->
                    if (running && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                        meshAccess.unified.delegate = chatMeshDelegate
                    }
                }
            }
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

        if (shutdownCoordinator.reopenAfterShutdown()) {
            finish()
            return
        }

        if (startupGate.phase.value == AppPhase.READY) {
            handleNotificationIntent(intent)
            handleVerificationIntent(intent)
        }
    }

    override fun onResume() {
        super.onResume()
        startupGate.onResumed()
        if (startupGate.phase.value == AppPhase.READY) {
            try {
                meshAccess.unified.delegate = chatMeshDelegate
            } catch (_: Exception) { }
        }
    }

    override fun onPause() {
        super.onPause()
        if (startupGate.phase.value == AppPhase.READY) {
            try {
                meshAccess.unified.delegate = null
            } catch (_: Exception) { }
        }
    }

    override fun onDestroy() {
        startupGate.setForegroundServiceRequester(null)
        try {
            unregisterReceiver(forceFinishReceiver)
        } catch (_: Exception) { }
        super.onDestroy()
    }

    private fun handleNotificationIntent(intent: Intent) {
        val shouldOpenPrivateChat = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_PRIVATE_CHAT,
            false
        )
        val shouldOpenGeohashChat = intent.getBooleanExtra(
            NotificationManager.EXTRA_OPEN_GEOHASH_CHAT,
            false
        )

        when {
            shouldOpenPrivateChat -> {
                val peerID = intent.getStringExtra(NotificationManager.EXTRA_PEER_ID)
                if (peerID != null) {
                    chatViewModel.showMeshPeerList()
                    chatViewModel.showPrivateChatSheet(peerID)
                    chatViewModel.clearNotificationsForSender(peerID)
                }
            }
            shouldOpenGeohashChat -> {
                val geohash = intent.getStringExtra(NotificationManager.EXTRA_GEOHASH)
                if (geohash != null) {
                    val level = when (geohash.length) {
                        7 -> GeohashChannelLevel.BLOCK
                        6 -> GeohashChannelLevel.NEIGHBORHOOD
                        5 -> GeohashChannelLevel.CITY
                        4 -> GeohashChannelLevel.PROVINCE
                        2 -> GeohashChannelLevel.REGION
                        else -> GeohashChannelLevel.CITY
                    }
                    val channelId = ChannelID.Location(GeohashChannel(level, geohash))
                    chatViewModel.selectLocationChannel(channelId)
                    chatViewModel.setCurrentGeohash(geohash)
                    chatViewModel.clearNotificationsForGeohash(geohash)
                }
            }
        }
    }

    private fun handleVerificationIntent(intent: Intent) {
        val uri = intent.data ?: return
        if (uri.scheme != "bitchat" || uri.host != "verify") return

        chatViewModel.showVerificationSheet()
        val qr = VerificationService.verifyScannedQR(uri.toString())
        if (qr != null) {
            chatViewModel.beginQRVerification(qr)
        }
    }

    companion object {
        private const val TAG = "MainActivity"
    }
}
