package com.bitchat.android.services

import com.bitchat.android.util.AppConstants
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OutboxRetryPolicyTest {
    private val queued = QueuedMessage("sample", "peer", "id", enqueuedAtMs = 0, sendAttempts = 1,
        lastAttemptAtMs = 100, lastSentViaNostr = true)

    @Test
    fun switchingBackToMeshUsesTheShorterRetryWindow() {
        val now = queued.lastAttemptAtMs + AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS.first()
        assertFalse(OutboxRetryPolicy.isDueForSend(queued, now - 1, viaNostr = false))
        assertTrue(OutboxRetryPolicy.isDueForSend(queued, now, viaNostr = false))
        assertFalse(OutboxRetryPolicy.isDueForSend(queued, now, viaNostr = true))
    }

    @Test
    fun finalMeshAcknowledgmentWindowExpiresBeforeStoreAndForward() {
        val last = queued.copy(sendAttempts = AppConstants.Router.OUTBOX_MAX_SEND_ATTEMPTS)
        val mesh = last.copy(lastSentViaNostr = false)
        val deadline = mesh.lastAttemptAtMs + AppConstants.Router.OUTBOX_RETRY_BACKOFF_MS.last()
        assertFalse(OutboxRetryPolicy.isExpired(mesh, deadline - 1))
        assertTrue(OutboxRetryPolicy.isExpired(mesh, deadline))
        assertFalse(OutboxRetryPolicy.isExpired(last, deadline))
        assertTrue(OutboxRetryPolicy.isExpired(last, AppConstants.Router.OUTBOX_MESSAGE_TTL_MS + 1))
    }
}
