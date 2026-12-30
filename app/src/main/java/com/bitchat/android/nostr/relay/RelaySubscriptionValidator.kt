package com.bitchat.android.nostr.relay

import android.util.Log
import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionConsistencyReport
import com.bitchat.android.nostr.relay.NostrRelayManager.SubscriptionInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Checks from time to time that every connected relay has its subscriptions, and repairs them. */
internal class RelaySubscriptionValidator(
    private val activeSubscriptions: Map<String, SubscriptionInfo>,
    private val scope: CoroutineScope,
    private val state: RelaySessionState,
    private val appEnvironment: RelayAppEnvironment,
    private val sockets: RelaySockets,
    private val subscriptions: RelaySubscriptions
) {
    private companion object {
        const val TAG = "NostrRelayManager"
    }

    private var subscriptionValidationJob: Job? = null

    fun validateSubscriptionConsistency(): SubscriptionConsistencyReport {
        val expectedSubs = activeSubscriptions.keys
        val actualSubsByRelay = sockets.subscriptions.toMap()
        val inconsistencies = mutableListOf<String>()

        sockets.connections.keys.forEach { relayUrl ->
            val actualSubs = actualSubsByRelay[relayUrl] ?: emptySet()
            val expectedForRelay = expectedSubs.filter { subId ->
                val subInfo = activeSubscriptions[subId]
                subInfo?.targetRelayUrls == null || subInfo.targetRelayUrls.contains(relayUrl)
            }.toSet()

            val missing = expectedForRelay - actualSubs
            val extra = actualSubs - expectedForRelay

            if (missing.isNotEmpty()) {
                inconsistencies.add("Relay $relayUrl missing subscriptions: $missing")
            }
            if (extra.isNotEmpty()) {
                inconsistencies.add("Relay $relayUrl has extra subscriptions: $extra")
            }
        }

        return SubscriptionConsistencyReport(
            isConsistent = inconsistencies.isEmpty(),
            inconsistencies = inconsistencies,
            totalActiveSubscriptions = activeSubscriptions.size,
            connectedRelayCount = sockets.connections.size
        )
    }

    /**
     * Start periodic subscription validation to ensure robustness
     */
    fun startSubscriptionValidation() {
        stopSubscriptionValidation() // Stop any existing validation

        subscriptionValidationJob = scope.launch {
            val manager = appEnvironment.powerManager
            if (manager == null) {
                runSubscriptionValidationLoop(
                    com.bitchat.android.util.AppConstants.Nostr
                        .SUBSCRIPTION_VALIDATION_INTERVAL_MS
                )
                return@launch
            }

            manager.profile
                .map { it.nostr.subscriptionValidationMs }
                .distinctUntilChanged()
                .collectLatest(::runSubscriptionValidationLoop)
        }
    }

    private suspend fun runSubscriptionValidationLoop(intervalMs: Long) {
        while (currentCoroutineContext().isActive && state.desiredConnected.get()) {
            delay(intervalMs)
            if (!state.desiredConnected.get()) break
            validateAndRepairSubscriptions()
        }
    }

    private fun validateAndRepairSubscriptions() {
        try {
            if (activeSubscriptions.isEmpty() || sockets.connections.isEmpty()) return
            val report = validateSubscriptionConsistency()
            if (report.isConsistent || report.connectedRelayCount == 0) return

            Log.w(TAG, "Nostr subscription inconsistencies detected")
            sockets.connections.forEach { (relayUrl, webSocket) ->
                val currentSubs = sockets.subscriptions[relayUrl] ?: emptySet()
                val expectedSubs = activeSubscriptions.keys.filter { subId ->
                    val subInfo = activeSubscriptions[subId]
                    subInfo?.targetRelayUrls == null ||
                        subInfo.targetRelayUrls.contains(relayUrl)
                }.toSet()

                if ((expectedSubs - currentSubs).isNotEmpty()) {
                    Log.i(TAG, "Auto-repairing missing subscriptions")
                    subscriptions.restoreSubscriptionsForRelay(relayUrl, webSocket)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error during subscription validation: ${e.message}")
        }
    }

    /**
     * Stop periodic subscription validation
     */
    fun stopSubscriptionValidation() {
        subscriptionValidationJob?.cancel()
        subscriptionValidationJob = null
    }
}
