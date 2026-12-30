package com.bitchat.android.net

import android.util.Log

/** Keeps [ArtiTorManager.TorStatus.circuits] in step with how connects through Tor end. */
internal class TorCircuitMonitor(
    private val status: TorStatusPublisher,
    private val clock: () -> Long
) {
    /** Also the lock that keeps it and the published circuits in step. */
    private val circuitHealth = TorCircuitHealthPolicy()

    fun onStarted(destination: String) {
        synchronized(circuitHealth) { circuitHealth.onStarted(destination) }
    }

    /**
     * Returns true when Arti should be restarted. An established outage survives an automatic
     * restart: Arti's startup lines only show that the SOCKS port is open, so an exit has to answer
     * first.
     */
    fun onOutcome(reported: TorConnectOutcome): Boolean {
        // Without a network every attempt fails, whatever state Tor is in.
        val outcome = if (
            reported == TorConnectOutcome.EXIT_ANSWERED || status.current.networkAvailable
        ) reported else TorConnectOutcome.INCONCLUSIVE
        return synchronized(circuitHealth) {
            val wasFailing = circuitHealth.failing
            val due = circuitHealth.onOutcome(outcome, clock())
            publishCircuitHealthLocked()
            if (circuitHealth.failing != wasFailing) {
                Log.i(TAG, if (wasFailing) "Tor exits answer again" else "No Tor exit answers")
            }
            due
        }
    }

    fun onNetworkLost() {
        synchronized(circuitHealth) {
            circuitHealth.onNetworkLost()
            publishCircuitHealthLocked()
        }
    }

    fun onProxyStopped() {
        synchronized(circuitHealth) {
            circuitHealth.onProxyStopped()
            publishCircuitHealthLocked()
        }
    }

    fun reset() {
        synchronized(circuitHealth) {
            circuitHealth.reset()
            publishCircuitHealthLocked()
        }
    }

    private fun publishCircuitHealthLocked() {
        status.update { it.copy(circuits = circuitHealth.circuits) }
    }

    private companion object {
        const val TAG = "ArtiTorManager"
    }
}
