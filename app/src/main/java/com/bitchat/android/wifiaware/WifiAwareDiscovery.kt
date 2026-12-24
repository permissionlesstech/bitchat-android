package com.bitchat.android.wifiaware

import android.annotation.SuppressLint
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RequiresApi
import com.bitchat.android.diagnostics.DebugMessage
import com.bitchat.android.diagnostics.DebugSettingsManager

/**
 * Publishes and subscribes to the bitchat service at the same time, and turns what the two
 * sessions report into data path offers and connections.
 */
internal class WifiAwareDiscovery(
    private val myPeerID: String,
    private val state: WifiAwareServiceState,
    private val sessions: WifiAwareSessions,
    private val directory: WifiAwarePeerDirectory,
    private val roles: WifiAwarePeerRoles,
    private val serverDataPath: WifiAwareServerDataPath,
    private val clientDataPath: WifiAwareClientDataPath,
    private val onSessionLost: (generation: Int) -> Unit
) {
    @SuppressLint("MissingPermission")
    fun start(session: WifiAwareSession, generation: Int) {
        // PUBLISH (server role)
        session.publish(
            PublishConfig.Builder()
                .setServiceName(SERVICE_NAME)
                .setServiceSpecificInfo(myPeerID.toByteArray())
                .build(),
            object : DiscoverySessionCallback() {
                override fun onPublishStarted(pub: PublishDiscoverySession) {
                    if (!state.isCurrentSession(generation)) {
                        pub.close()
                        return
                    }
                    sessions.publish = pub
                    Log.d(TAG, "Wi-Fi Aware publish started")
                    try { DebugSettingsManager.getInstance().addDebugMessage(DebugMessage.SystemMessage("Wi-Fi Aware Publish Started")) } catch (_: Exception) {}
                }

                override fun onServiceDiscovered(
                    peerHandle: PeerHandle,
                    serviceSpecificInfo: ByteArray,
                    matchFilter: List<ByteArray>
                ) {
                    if (!state.isCurrentSession(generation)) return
                    val peerId = try { String(serviceSpecificInfo) } catch (_: Exception) { "" }
                    directory.setPeerId(peerHandle, peerId)
                    if (peerId.isNotBlank()) {
                        directory.rememberDiscovered(peerId)
                        directory.setPublishHandle(peerId, peerHandle)
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                            serverDataPath.offerServerPathIfAppropriate(peerId, peerHandle)
                        }
                    }
                }

                @RequiresApi(Build.VERSION_CODES.Q)
                override fun onMessageReceived(
                    peerHandle: PeerHandle,
                    message: ByteArray
                ) {
                    if (!state.isCurrentSession(generation)) return
                    if (message.isEmpty()) return
                    val subscriberId = try { String(message) } catch (_: Exception) { "" }
                    WifiAwareDiscoveryMessages.roleReversalRequester(subscriberId)?.let { requesterId ->
                        roles.handleRoleReversalRequest(peerHandle, requesterId)
                        return
                    }
                    if (subscriberId == myPeerID) return

                    directory.setPeerId(peerHandle, subscriberId)
                    if (subscriberId.isNotBlank()) {
                        directory.rememberDiscovered(subscriberId)
                        directory.setPublishHandle(subscriberId, peerHandle)
                    }
                    serverDataPath.handleSubscriberPing(sessions.publish!!, peerHandle)
                }

                override fun onSessionTerminated() {
                    if (!state.isCurrentSession(generation)) return
                    sessions.publish = null
                    val shouldRestart = state.isActive && WifiAwareController.enabled.value
                    Log.w(TAG, "Wi-Fi Aware publish session terminated (restart=$shouldRestart)")
                    onSessionLost(generation)
                    if (shouldRestart) {
                        WifiAwareController.restartIfStillEnabled(2000)
                    }
                }
            },
            Handler(Looper.getMainLooper())
        )

        // SUBSCRIBE (client role)
        session.subscribe(
            SubscribeConfig.Builder()
                .setServiceName(SERVICE_NAME)
                .setServiceSpecificInfo(myPeerID.toByteArray(Charsets.UTF_8))
                .build(),
            object : DiscoverySessionCallback() {
                override fun onSubscribeStarted(sub: SubscribeDiscoverySession) {
                    if (!state.isCurrentSession(generation)) {
                        sub.close()
                        return
                    }
                    sessions.subscribe = sub
                    Log.d(TAG, "Wi-Fi Aware subscribe started")
                    try { DebugSettingsManager.getInstance().addDebugMessage(DebugMessage.SystemMessage("Wi-Fi Aware Subscribe Started")) } catch (_: Exception) {}
                }

                override fun onServiceDiscovered(
                    peerHandle: PeerHandle,
                    serviceSpecificInfo: ByteArray,
                    matchFilter: List<ByteArray>
                ) {
                    if (!state.isCurrentSession(generation)) return
                    val peerId = try { String(serviceSpecificInfo) } catch (_: Exception) { "" }
                    directory.setPeerId(peerHandle, peerId)
                    // This handle came from the subscribe session, so it is valid for
                    // subscribeSession.sendMessage() (used by maintenance reconnection).
                    if (peerId.isNotBlank()) directory.setSubscribeHandle(peerId, peerHandle)
                    roles.sendSubscribePing(peerId, peerHandle, "discovery")
                    if (peerId.isNotBlank()) directory.rememberDiscovered(peerId)
                }

                @RequiresApi(Build.VERSION_CODES.Q)
                override fun onMessageReceived(
                    peerHandle: PeerHandle,
                    message: ByteArray
                ) {
                    if (!state.isCurrentSession(generation)) return
                    if (message.isEmpty()) return
                    clientDataPath.handleServerReady(peerHandle, message)
                }

                override fun onSessionTerminated() {
                    if (!state.isCurrentSession(generation)) return
                    sessions.subscribe = null
                    val shouldRestart = state.isActive && WifiAwareController.enabled.value
                    Log.w(TAG, "Wi-Fi Aware subscribe session terminated (restart=$shouldRestart)")
                    onSessionLost(generation)
                    if (shouldRestart) {
                        WifiAwareController.restartIfStillEnabled(2000)
                    }
                }
            },
            Handler(Looper.getMainLooper())
        )
    }

    private companion object {
        const val TAG = "WifiAwareDiscovery"
        const val SERVICE_NAME = "bitchat"
    }
}
