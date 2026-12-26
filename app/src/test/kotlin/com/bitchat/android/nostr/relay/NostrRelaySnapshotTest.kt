package com.bitchat.android.nostr.relay

import com.bitchat.android.nostr.protocol.NostrFilter
import com.bitchat.android.nostr.protocol.NostrKind
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import okhttp3.WebSocket
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.kotlin.mock
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class NostrRelaySnapshotTest {
    @Test
    fun `subscription tolerates last relay disconnecting between size and iteration`() {
        val errors = mutableListOf<Throwable>()
        val scope = CoroutineScope(Dispatchers.Unconfined + SupervisorJob() +
            CoroutineExceptionHandler { _, error -> errors.add(error) })
        val manager = NostrRelayManager(webSocketFactory = { mock() }, scope = scope)
        val connections = object : ConcurrentHashMap<String, WebSocket>() {
            override val size: Int
                get() {
                    val previous = super.size
                    // The real concurrent key view delegates size() to its backing map.
                    // Disconnect exactly after observing the last connection.
                    clear()
                    return previous
                }
        }
        RelaySockets::class.java.getDeclaredField("connections").apply {
            isAccessible = true
            set(manager.relaySession().sockets, connections)
        }
        connections["wss://relay.example"] = mock()
        try {
            manager.subscribe(NostrFilter(kinds = listOf(NostrKind.TEXT_NOTE)),
                id = "synthetic-subscription", handler = {})
            assertTrue("Subscription coroutine failed: $errors", errors.isEmpty())
        } finally {
            scope.cancel()
            connections.clear()
        }
    }
}
