package com.bitchat.watch.mesh

import com.bitchat.android.crypto.PeerIdRotation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

private const val PERIOD_MS = PeerIdRotation.ROTATION_PERIOD_SECONDS * 1_000L
private const val MIN_RECHECK_MS = 1_000L

internal suspend fun runPresenceRefreshLoop(
    nowMs: () -> Long = System::currentTimeMillis,
    reoffer: () -> Unit
) {
    var lastEpoch = nowMs().coerceAtLeast(0) / PERIOD_MS
    while (currentCoroutineContext().isActive) {
        val now = nowMs().coerceAtLeast(0)
        val epoch = now / PERIOD_MS
        if (epoch > lastEpoch) {
            // Doze can skip hours. Offer only the current epoch and realign after the work.
            lastEpoch = epoch
            reoffer()
            continue
        }
        // A monotonic delay can finish before wall time reaches the boundary.
        delay((PERIOD_MS - now % PERIOD_MS).coerceAtLeast(MIN_RECHECK_MS))
    }
}
