package com.bitchat.android.model

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class DeliveryStatusTest {
    private val failed = DeliveryStatus.Failed("offline")
    private val delivered = DeliveryStatus.Delivered("bob", Date(0))
    private val read = DeliveryStatus.Read("bob", Date(0))
    private val inOrder = listOf(
        null,
        DeliveryStatus.Sending,
        DeliveryStatus.PartiallyDelivered(1, 2),
        DeliveryStatus.Sent,
        delivered,
        read
    )

    @Test
    fun `status only moves forward`() {
        inOrder.forEachIndexed { current, status ->
            inOrder.forEachIndexed { next, nextStatus ->
                if (nextStatus != null) {
                    val allowed = status.canBecome(nextStatus)
                    if (next >= current) assertTrue(allowed) else assertFalse(allowed)
                }
            }
        }
    }

    @Test
    fun `failure ends unconfirmed sends and can be recovered from`() {
        assertTrue(DeliveryStatus.Sent.canBecome(failed))
        assertTrue(DeliveryStatus.PartiallyDelivered(1, 2).canBecome(failed))
        assertFalse(delivered.canBecome(failed))
        assertFalse(read.canBecome(failed))
        assertTrue(failed.canBecome(DeliveryStatus.Sending))
    }
}
