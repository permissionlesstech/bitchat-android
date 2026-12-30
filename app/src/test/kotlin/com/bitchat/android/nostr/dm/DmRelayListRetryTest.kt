package com.bitchat.android.nostr.dm

import android.content.Context
import android.os.Build
import com.bitchat.android.nostr.protocol.NostrIdentity
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.P], manifest = Config.NONE)
class DmRelayListRetryTest {

    @Test
    fun `an unconfirmed relay list is published again with backoff until a relay accepts it`() {
        val testScope = TestScope(StandardTestDispatcher())
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences(
            "dm-relay-list-retry-${UUID.randomUUID()}",
            Context.MODE_PRIVATE
        )
        val publisher = DmRelayListPublisher(prefs)
        val identity = NostrIdentity.generate()
        val answers = ArrayDeque(listOf(false, false, true))
        var sends = 0
        lateinit var retry: DmRelayListRetry
        fun publish() = publisher.publishIfChanged(
            identity = identity,
            relays = listOf("wss://relay-one.example.org"),
            send = { _, onAccepted ->
                sends++
                onAccepted(answers.removeFirst())
            },
            isStillCurrent = { true },
            onAttemptFinished = retry::onResult
        )
        retry = DmRelayListRetry(testScope, attempt = ::publish, initialDelayMs = 30_000L, maxDelayMs = 60_000L)

        // The first relay rejects or times out; nothing else would trigger another attempt.
        publish()
        assertEquals(1, sends)
        testScope.advanceTimeBy(29_999)
        testScope.runCurrent()
        assertEquals(1, sends)
        testScope.advanceTimeBy(2)
        testScope.runCurrent()
        assertEquals(2, sends)

        // The wait doubles after another failure (the retry ran at 30 s, so the next is due at 90 s).
        testScope.advanceTimeBy(59_998)
        testScope.runCurrent()
        assertEquals(2, sends)
        testScope.advanceTimeBy(2)
        testScope.runCurrent()
        assertEquals(3, sends)

        // Accepted: stored, and no more attempts.
        assertNotNull(prefs.getString(DmRelayListPublisher.DIGEST_KEY, null))
        testScope.advanceTimeBy(10 * 60_000L)
        testScope.runCurrent()
        assertEquals(3, sends)
    }

    @Test
    fun `cancel drops a pending retry`() {
        val testScope = TestScope(StandardTestDispatcher())
        var attempts = 0
        val retry = DmRelayListRetry(testScope, attempt = { attempts++ }, initialDelayMs = 1_000L)

        retry.onResult(false)
        retry.cancel()
        testScope.advanceTimeBy(5_000)
        testScope.runCurrent()

        assertEquals(0, attempts)
    }
}
