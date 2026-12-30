package com.bitchat.watch

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.TimeText
import com.bitchat.android.groups.GroupIds
import com.bitchat.watch.mesh.WearMeshService
import com.bitchat.watch.navigation.LocalTimeTextAlpha
import com.bitchat.watch.navigation.ScreenEntrance
import com.bitchat.watch.navigation.WearLaunchRequest
import com.bitchat.watch.navigation.WearLaunchTarget
import com.bitchat.watch.navigation.WearNavHost
import com.bitchat.watch.navigation.WearNavMove
import com.bitchat.watch.navigation.restoreWearLaunchRequest
import com.bitchat.watch.navigation.toSavedStateValues
import com.bitchat.watch.notification.WearNotificationCoordinator
import com.bitchat.watch.service.WearMeshForegroundService
import com.bitchat.watch.ui.chat.WearChatState
import com.bitchat.watch.ui.setup.BluetoothEnableScreen
import com.bitchat.watch.ui.setup.NicknameSetupScreen
import com.bitchat.watch.ui.setup.NotificationPermissionScreen
import com.bitchat.watch.ui.setup.PermissionRequestScreen
import com.bitchat.watch.ui.theme.BitchatWearTheme
import dagger.hilt.android.AndroidEntryPoint

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    private var hasPermissions by mutableStateOf(false)
    private var bluetoothEnabled by mutableStateOf(false)
    private var nicknameChosen by mutableStateOf(false)
    private var notificationsGranted by mutableStateOf(false)
    private var notificationPromptDismissed by mutableStateOf(false)
    private var pendingLaunchRequest by mutableStateOf<WearLaunchRequest?>(null)
    private var nextLaunchRequestID = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        nicknameChosen = getSharedPreferences("bitchat_watch_prefs", Context.MODE_PRIVATE)
            .getBoolean("nickname_chosen", false)
        pendingLaunchRequest = restoreWearLaunchRequest(
            savedInstanceState?.getStringArrayList(KEY_PENDING_LAUNCH_REQUEST)
        )
        nextLaunchRequestID = maxOf(
            savedInstanceState?.getLong(KEY_NEXT_LAUNCH_REQUEST_ID, 0L) ?: 0L,
            pendingLaunchRequest?.id ?: 0L
        )
        val notificationTarget = consumeNotificationTarget(intent)
        if (savedInstanceState == null && notificationTarget != null) {
            requestLaunch(notificationTarget)
        }
        refreshState()
        setContent {
            BitchatWearTheme {
                // One TimeText for the app; chat screens hide it because their header owns the top.
                val timeTextAlpha = remember { mutableFloatStateOf(1f) }
                AppScaffold(
                    timeText = {
                        TimeText(Modifier.graphicsLayer { alpha = timeTextAlpha.floatValue })
                    }
                ) {
                    CompositionLocalProvider(LocalTimeTextAlpha provides timeTextAlpha) {
                        val step = setupStep()
                        if (step != null) {
                            ScreenEntrance(key = step.name, move = WearNavMove.Push) {
                                SetupScreen(step)
                            }
                        } else {
                            WearNavHost(
                                launchRequest = pendingLaunchRequest,
                                onQuit = ::quit,
                                onLaunchRequestHandled = { requestID ->
                                    if (pendingLaunchRequest?.id == requestID) {
                                        pendingLaunchRequest = null
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    /** What is still in the way of the app itself, if anything. */
    private enum class SetupStep { Permissions, Bluetooth, Nickname, Notifications }

    private fun setupStep(): SetupStep? = when {
        !hasPermissions -> SetupStep.Permissions
        !bluetoothEnabled -> SetupStep.Bluetooth
        !nicknameChosen -> SetupStep.Nickname
        !notificationsGranted && !notificationPromptDismissed -> SetupStep.Notifications
        else -> null
    }

    @Composable
    private fun SetupScreen(step: SetupStep) {
        when (step) {
            SetupStep.Permissions -> PermissionRequestScreen(onGranted = { refreshState() })
            SetupStep.Bluetooth -> BluetoothEnableScreen(onEnabled = { refreshState() })
            SetupStep.Nickname -> NicknameSetupScreen(
                initialNickname = WearMeshService.getOrCreate(applicationContext).nickname
            ) { name ->
                WearMeshService.getOrCreate(applicationContext).setNickname(name)
                getSharedPreferences("bitchat_watch_prefs", Context.MODE_PRIVATE)
                    .edit().putBoolean("nickname_chosen", true).apply()
                nicknameChosen = true
            }
            SetupStep.Notifications -> NotificationPermissionScreen(
                onResult = { granted ->
                    notificationPromptDismissed = !granted
                    refreshState()
                },
                onSkip = { notificationPromptDismissed = true }
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putLong(KEY_NEXT_LAUNCH_REQUEST_ID, nextLaunchRequestID)
        pendingLaunchRequest?.let {
            outState.putStringArrayList(
                KEY_PENDING_LAUNCH_REQUEST,
                it.toSavedStateValues()
            )
        }
        super.onSaveInstanceState(outState)
    }

    override fun onResume() {
        super.onResume()
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(applicationContext)
            .setAppForeground(true)
        WearChatState.setAppInForeground(true)
        WearChatState.openDmPeer?.let { peerID ->
            WearChatState.openDm(peerID)
            WearNotificationCoordinator.getInstance(applicationContext).clearConversation(peerID)
        }
        refreshState()
    }

    override fun onPause() {
        com.bitchat.android.features.voice.LiveVoiceManager.getInstance(applicationContext)
            .setAppForeground(false)
        WearChatState.setAppInForeground(false)
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        requestLaunch(consumeNotificationTarget(intent) ?: WearLaunchTarget.Chat)
    }

    private fun refreshState() {
        hasPermissions = requiredPermissions().all {
            ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
        }
        notificationsGranted = notificationPermissionGranted()
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        bluetoothEnabled = adapter?.isEnabled == true
        if (hasPermissions && bluetoothEnabled) {
            startMeshService()
        }
    }

    private fun startMeshService() {
        WearMeshService.getOrCreate(applicationContext)
        WearMeshForegroundService.start(this)
    }

    /**
     * Quit from the in-app menu: stopping the foreground service tears the mesh down (see
     * [WearMeshForegroundService.onDestroy]); the next launch starts it again.
     */
    private fun quit() {
        stopService(Intent(this, WearMeshForegroundService::class.java))
        finishAndRemoveTask()
    }

    private fun consumeNotificationTarget(intent: Intent?): WearLaunchTarget? {
        val peerID = privateMessagePeerFromIntent(intent)
        val opensRadar =
            intent?.getBooleanExtra(WearNotificationCoordinator.EXTRA_OPEN_CREW_RADAR, false) == true
        intent?.removeExtra(WearNotificationCoordinator.EXTRA_OPEN_DM)
        intent?.removeExtra(WearNotificationCoordinator.EXTRA_PEER_ID)
        intent?.removeExtra(WearNotificationCoordinator.EXTRA_OPEN_CREW_RADAR)
        return when {
            peerID == null -> null
            opensRadar && GroupIds.isGroup(peerID) -> WearLaunchTarget.CrewRadar(peerID)
            else -> WearLaunchTarget.Dm(peerID)
        }
    }

    private fun privateMessagePeerFromIntent(intent: Intent?): String? {
        if (intent?.getBooleanExtra(WearNotificationCoordinator.EXTRA_OPEN_DM, false) != true) {
            return null
        }
        return intent.getStringExtra(WearNotificationCoordinator.EXTRA_PEER_ID)
            ?.takeIf { it.isNotBlank() }
    }

    private fun requestLaunch(target: WearLaunchTarget) {
        pendingLaunchRequest = WearLaunchRequest(
            id = ++nextLaunchRequestID,
            target = target
        )
    }

    private fun notificationPermissionGranted(): Boolean {
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
    }

    companion object {
        private const val KEY_NEXT_LAUNCH_REQUEST_ID = "next_launch_request_id"
        private const val KEY_PENDING_LAUNCH_REQUEST = "pending_launch_request"

        fun requiredPermissions(): List<String> = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_SCAN)
                add(Manifest.permission.BLUETOOTH_CONNECT)
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
            }
        }
    }
}
